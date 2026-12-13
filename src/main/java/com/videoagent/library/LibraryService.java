package com.videoagent.library;

import com.videoagent.analysis.AnalysisStatus;
import com.videoagent.jobs.Jobs;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import com.videoagent.video.VideoStatus;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LibraryService {

    private static final Logger log = LoggerFactory.getLogger(LibraryService.class);

    private final LibraryIndexRepository indexes;
    private final VideoAssetRepository videos;
    private final TranscriptSplitter splitter;
    private final LibraryIndexer indexer;

    public LibraryService(LibraryIndexRepository indexes, VideoAssetRepository videos, TranscriptSplitter splitter,
                          LibraryIndexer indexer) {
        this.indexes = indexes;
        this.videos = videos;
        this.splitter = splitter;
        this.indexer = indexer;
    }

    /** Adds a video, or builds its chunks again. The old chunks stay searchable until the new ones are ready. */
    public LibraryIndex add(Long videoId) {
        VideoAsset video = videos.findById(videoId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "video not found"));
        if (video.getStatus() != VideoStatus.READY) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "transcript is not ready yet");
        }
        if (!splitter.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "LLM is not configured: set LLM_API_KEY");
        }
        rejectIfRunning(videoId);
        LibraryIndex index = indexes.save(new LibraryIndex(videoId));
        Jobs.submit(() -> indexer.run(videoId), m -> markFailed(index, m));
        return index;
    }

    /** The chunks go with it (on delete cascade); the video and its transcript stay. */
    public void remove(Long videoId) {
        rejectIfRunning(videoId);
        indexes.deleteById(videoId);
    }

    private void rejectIfRunning(Long videoId) {
        if (indexes.findById(videoId).filter(i -> i.getStatus() == AnalysisStatus.RUNNING).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "this video is being added right now");
        }
    }

    public List<LibraryIndex> list() {
        return indexes.findAllByOrderByVideoIdDesc();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void resumeInterruptedJobs() {
        for (LibraryIndex i : indexes.findByStatus(AnalysisStatus.RUNNING)) {
            log.info("resuming library index of video {} after {} attempts", i.getVideoId(), i.getAttempts());
            Jobs.resume(i.getAttempts(), () -> indexer.run(i.getVideoId()), m -> markFailed(i, m));
        }
    }

    private void markFailed(LibraryIndex index, String message) {
        index.markFailed(message);
        indexes.save(index);
    }
}
