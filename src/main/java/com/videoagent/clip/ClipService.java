package com.videoagent.clip;

import com.videoagent.jobs.Jobs;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.AppProperties;
import com.videoagent.analysis.AnalysisStatus;
import com.videoagent.clip.ClipDto.PieceDto;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import com.videoagent.video.VideoStatus;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ClipService {

    private static final Logger log = LoggerFactory.getLogger(ClipService.class);

    private final ClipJobRepository jobRepository;
    private final VideoAssetRepository videoRepository;
    private final ClipPlanner planner;
    private final ClipProcessor processor;
    private final ObjectMapper mapper;
    private final Path clipsRoot;

    public ClipService(ClipJobRepository jobRepository, VideoAssetRepository videoRepository, ClipPlanner planner,
                       ClipProcessor processor, ObjectMapper mapper, AppProperties props) {
        this.jobRepository = jobRepository;
        this.videoRepository = videoRepository;
        this.planner = planner;
        this.processor = processor;
        this.mapper = mapper;
        this.clipsRoot = ClipProcessor.clipsRoot(props);
    }

    public ClipJob start(Long videoId, int targetSeconds, String goal) {
        VideoAsset video = videoRepository.findById(videoId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "video not found"));
        if (video.getStatus() != VideoStatus.READY) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "transcript is not ready yet");
        }
        if (targetSeconds < 5) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "targetSeconds must be at least 5");
        }
        if (video.getDurationMs() != null && targetSeconds * 1000L >= video.getDurationMs()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "target must be shorter than the video ("
                    + video.getDurationMs() / 1000 + " s)");
        }
        if (!planner.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "LLM is not configured: set LLM_API_KEY");
        }
        if (jobRepository.existsByVideoIdAndStatus(videoId, AnalysisStatus.RUNNING)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "a clip is already being made for this video");
        }
        ClipJob job = jobRepository.save(new ClipJob(videoId, targetSeconds * 1000L, goal));
        Jobs.submit(() -> processor.run(job.getId()), m -> markFailed(job, m));
        return job;
    }

    public List<ClipDto> list(Long videoId) {
        return jobRepository.findByVideoIdOrderByIdDesc(videoId).stream().map(this::toDto).toList();
    }

    public ClipJob find(Long videoId, Long clipId) {
        return jobRepository.findById(clipId).filter(j -> j.getVideoId().equals(videoId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "clip not found"));
    }

    /** Output files are named by the job ID from the DB, never by anything in the URL. */
    public Path file(ClipJob job, String extension) {
        if (job.getStatus() != AnalysisStatus.DONE) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "clip is not ready");
        }
        return clipsRoot.resolve(job.getId() + "." + extension);
    }

    public ClipDto toDto(ClipJob j) {
        List<PieceDto> pieces = List.of();
        if (j.getPiecesJson() != null) {
            try {
                pieces = mapper.readValue(j.getPiecesJson(), new TypeReference<>() { });
            } catch (Exception e) {
                log.warn("bad pieces json in clip {}", j.getId(), e);
            }
        }
        String base = "/api/videos/" + j.getVideoId() + "/clips/" + j.getId();
        boolean done = j.getStatus() == AnalysisStatus.DONE;
        return new ClipDto(j.getId(), j.getVideoId(), j.getAnalysisId(), j.getStatus(), j.getGoal(), j.getTargetMs(),
                j.getTotalMs(), pieces, j.getWarning(), j.getErrorMessage(), j.getLlmMillis(),
                j.getRenderMillis(), done ? base + "/video" : null, done ? base + "/subtitles.vtt" : null,
                done ? base + "/subtitles.srt" : null, j.getCreatedAt(), j.getFinishedAt());
    }

    @EventListener(ApplicationReadyEvent.class)
    public void resumeInterruptedJobs() {
        for (ClipJob j : jobRepository.findByStatus(AnalysisStatus.RUNNING)) {
            log.info("resuming clip {} after {} attempts", j.getId(), j.getAttempts());
            Jobs.resume(j.getAttempts(), () -> processor.run(j.getId()), m -> markFailed(j, m));
        }
    }

    private void markFailed(ClipJob job, String message) {
        job.markFailed(message);
        jobRepository.save(job);
    }
}
