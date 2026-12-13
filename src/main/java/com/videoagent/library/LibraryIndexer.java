package com.videoagent.library;

import com.videoagent.jobs.JobPools;
import com.videoagent.jobs.Jobs;
import com.videoagent.transcript.TranscriptSegment;
import com.videoagent.transcript.TranscriptSegmentRepository;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Background job: transcript → topics (model) → checked chunks (code) → vectors → library_chunk. */
@Component
public class LibraryIndexer {

    private static final Logger log = LoggerFactory.getLogger(LibraryIndexer.class);
    /** About 25 minutes of speech per model call. */
    private static final int MAX_PROMPT_CHARS = 8000;
    /** text-embedding-v4 accepts at most 10 texts per request. */
    private static final int EMBEDDING_BATCH = 10;

    private final LibraryIndexRepository indexes;
    private final VideoAssetRepository videos;
    private final TranscriptSegmentRepository segments;
    private final TranscriptSplitter splitter;
    private final EmbeddingModel embeddings;
    private final ChunkStore store;
    private final TransactionTemplate tx;
    private final Jobs jobs;

    public LibraryIndexer(LibraryIndexRepository indexes, VideoAssetRepository videos, TranscriptSegmentRepository segments,
                          TranscriptSplitter splitter, EmbeddingModel embeddings, ChunkStore store,
                          TransactionTemplate tx, Jobs jobs) {
        this.indexes = indexes;
        this.videos = videos;
        this.segments = segments;
        this.splitter = splitter;
        this.embeddings = embeddings;
        this.store = store;
        this.tx = tx;
        this.jobs = jobs;
    }

    @Async(JobPools.MODEL)
    public void run(Long videoId) {
        LibraryIndex index = indexes.findById(videoId).orElse(null);
        if (index == null) return;
        long t0 = System.currentTimeMillis();
        try {
            index.countAttempt();
            indexes.save(index);
            VideoAsset video = videos.findById(videoId).orElseThrow();
            List<TranscriptSegment> transcript = segments.findByVideoIdOrderBySeq(videoId);

            List<SplitDraft.Part> parts = new ArrayList<>();
            for (String prompt : ChunkBuilder.prompts(video.getTitle(), transcript, MAX_PROMPT_CHARS)) {
                SplitDraft draft = splitter.split(prompt);
                if (draft != null && draft.parts() != null) parts.addAll(draft.parts());
            }
            if (parts.isEmpty()) throw new IllegalStateException("The model returned no topics.");
            ChunkBuilder.Result result = ChunkBuilder.build(parts, transcript);

            List<String> texts = result.chunks().stream().filter(Chunk::searchable).map(Chunk::searchText).toList();
            List<float[]> vectors = new ArrayList<>();
            for (int i = 0; i < texts.size(); i += EMBEDDING_BATCH) {
                vectors.addAll(embeddings.embed(texts.subList(i, Math.min(texts.size(), i + EMBEDDING_BATCH))));
            }

            index.markDone(String.join("; ", result.problems()));
            tx.executeWithoutResult(status -> {
                store.replace(videoId, result.chunks(), vectors);
                indexes.save(index);
            });
            log.info("video {} in library: {} chunks, {} searchable, {} problems, {} ms", videoId, result.chunks().size(),
                    texts.size(), result.problems().size(), System.currentTimeMillis() - t0);
        } catch (Exception e) {
            if (jobs.stopping()) {
                log.info("indexing video {} interrupted by shutdown, resumes at the next start", videoId);
                return;
            }
            log.error("indexing video {} failed", videoId, e);
            index.markFailed(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            indexes.save(index);
        }
    }
}
