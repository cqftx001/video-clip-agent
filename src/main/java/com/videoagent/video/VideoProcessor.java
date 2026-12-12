package com.videoagent.video;

import org.springframework.transaction.support.TransactionTemplate;
import com.videoagent.jobs.Jobs;
import com.videoagent.jobs.JobPools;
import com.videoagent.media.MediaTools;
import com.videoagent.transcript.RawSegment;
import com.videoagent.transcript.SegmentCleaner;
import com.videoagent.transcript.SentenceSplitter;
import com.videoagent.transcript.SpeechToText;
import com.videoagent.transcript.SrtParser;
import com.videoagent.transcript.TranscriptService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * The background job. Runs on the bounded media pool, so the upload request returns at once
 * and the page polls GET /api/videos/{id} for the status. No message queue: one machine is enough for
 * a local demo, and the status column in the DB is the single source of truth.
 */
@Component
public class VideoProcessor {

    private static final Logger log = LoggerFactory.getLogger(VideoProcessor.class);

    private final VideoAssetRepository videoRepository;
    private final TranscriptService transcriptService;
    private final MediaTools mediaTools;
    private final SpeechToText speechToText;
    private final LinkDownloader linkDownloader;
    private final TransactionTemplate tx;
    private final Jobs jobs;

    public VideoProcessor(VideoAssetRepository videoRepository, TranscriptService transcriptService,
                          MediaTools mediaTools, SpeechToText speechToText, LinkDownloader linkDownloader, TransactionTemplate tx, Jobs jobs) {
        this.videoRepository = videoRepository;
        this.transcriptService = transcriptService;
        this.mediaTools = mediaTools;
        this.speechToText = speechToText;
        this.linkDownloader = linkDownloader;
        this.tx = tx;
        this.jobs = jobs;
    }

    @Async(JobPools.MEDIA)
    public void process(Long videoId) {
        VideoAsset video = videoRepository.findById(videoId).orElse(null);
        if (video == null) return;
        long t0 = System.currentTimeMillis();
        try {
            video.setStatus(VideoStatus.PROCESSING);
            video.setAttempts(video.getAttempts() + 1);
            video.setErrorMessage(null);
            videoRepository.save(video);

            Path videoFile = Path.of(video.getFilePath());
            if (video.isFromLink()) {
                // M3: link import. Download once; a retry after a later failure reuses the file.
                if (!Files.exists(videoFile)) linkDownloader.download(video.getSource(), videoFile);
                if (video.getSubtitleUrl() != null && !Files.exists(Path.of(video.getSubtitlePath()))) {
                    linkDownloader.download(video.getSubtitleUrl(), Path.of(video.getSubtitlePath()));
                }
            }
            Long duration = mediaTools.probeDurationMs(videoFile);
            if (duration == null && video.isFromLink()) {
                // An HTML page instead of a video file is the usual mistake with links.
                throw new IllegalStateException("The link did not return a playable video file "
                        + "(use a direct link to the .mp4 itself, not a web page).");
            }
            video.setDurationMs(duration);

            List<RawSegment> raw;
            String source;
            if (video.getSubtitlePath() != null) {
                // 1) The user gave a subtitle file: trust it, no ASR cost.
                raw = SrtParser.parse(Files.readString(Path.of(video.getSubtitlePath()), StandardCharsets.UTF_8));
                source = "srt";
            } else if (speechToText.isConfigured()) {
                // 2) No subtitles: extract audio and send it to cloud ASR.
                Path mp3 = videoFile.resolveSibling(videoId + "-audio.mp3");
                mediaTools.extractAudio(videoFile, mp3);
                raw = speechToText.transcribe(mp3, video.getLanguage());
                source = speechToText.name();
            } else {
                throw new IllegalStateException("No subtitle file and ASR is not configured (set ASR_API_KEY).");
            }

            if (!source.equals("srt")) {
                // ASR windows end mid-word; re-cut into whole sentences (subtitle files are kept as cut).
                // Raw output goes in as is: a lone "。" segment still has to close the sentence before it.
                raw = SentenceSplitter.resegment(SegmentCleaner.dropKnownHallucinations(raw));
            }
            List<RawSegment> cleaned = SegmentCleaner.clean(raw, duration);
            if (cleaned.isEmpty()) {
                throw new IllegalStateException("Transcript is empty after cleaning (" + raw.size() + " raw segments).");
            }
            video.setTranscriptSource(source);
            video.setStatus(VideoStatus.READY);
            // One transaction: a crash can never leave a finished transcript on a video that is not READY,
            // so a resumed job never pays for a transcription that had already succeeded.
            int count = tx.execute(status -> {
                int rows = transcriptService.replaceSegments(videoId, cleaned);
                videoRepository.save(video);
                return rows;
            });
            log.info("video {} ready: {} segments from {} in {} ms", videoId, count, source,
                    System.currentTimeMillis() - t0);
        } catch (Exception e) {
            if (jobs.stopping()) {
                log.info("video {} interrupted by shutdown, resumes at the next start", videoId);
                return;
            }
            log.error("video {} failed", videoId, e);
            video.setStatus(VideoStatus.FAILED);
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            video.setErrorMessage(msg.length() > 1000 ? msg.substring(0, 1000) : msg);
            videoRepository.save(video);
        }
    }
}
