package com.videoagent.analysis;

import com.videoagent.jobs.Jobs;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.analysis.AnalysisDto.OffTopicDto;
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
public class AnalysisService {

    static final String MODE_BASELINE = "transcript-only";
    static final String MODE_AGENT = "agent";
    private static final Logger log = LoggerFactory.getLogger(AnalysisService.class);

    private final VideoAnalysisRepository analysisRepository;
    private final ClaimRepository claimRepository;
    private final VideoAssetRepository videoRepository;
    private final TranscriptAnalyzer analyzer;
    private final AnalysisProcessor processor;
    private final ObjectMapper mapper;
    private final FrameObservationRepository observationRepository;

    public AnalysisService(VideoAnalysisRepository analysisRepository, ClaimRepository claimRepository,
                           VideoAssetRepository videoRepository, TranscriptAnalyzer analyzer,
                           AnalysisProcessor processor, ObjectMapper mapper,
                           FrameObservationRepository observationRepository) {
        this.observationRepository = observationRepository;
        this.analysisRepository = analysisRepository;
        this.claimRepository = claimRepository;
        this.videoRepository = videoRepository;
        this.analyzer = analyzer;
        this.processor = processor;
        this.mapper = mapper;
    }

    /** Starts a new analysis run in the background. Fails fast on things the user can fix. */
    public VideoAnalysis start(Long videoId, String mode) {
        String m = mode == null || mode.isBlank() ? MODE_BASELINE : mode;
        if (!m.equals(MODE_BASELINE) && !m.equals(MODE_AGENT)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode must be transcript-only or agent");
        }
        VideoAsset video = videoRepository.findById(videoId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "video not found"));
        if (video.getStatus() != VideoStatus.READY) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "transcript is not ready yet");
        }
        if (!analyzer.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "LLM is not configured: set LLM_API_KEY (and LLM_BASE_URL / LLM_MODEL if not OpenAI)");
        }
        if (analysisRepository.existsByVideoIdAndStatus(videoId, AnalysisStatus.RUNNING)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "an analysis is already running for this video");
        }
        VideoAnalysis analysis = analysisRepository.save(new VideoAnalysis(videoId, m, analyzer.name()));
        Jobs.submit(() -> processor.run(analysis.getId()), reason -> markFailed(analysis, reason));
        return analysis;
    }

    /** The newest run for a video (running, done or failed). */
    public AnalysisDto latest(Long videoId) {
        VideoAnalysis a = analysisRepository.findFirstByVideoIdOrderByIdDesc(videoId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no analysis yet"));
        return toDto(a);
    }

    /** All runs of a video, newest first: used to switch between / compare baseline and agent runs. */
    public List<AnalysisDto.RunSummary> runs(Long videoId) {
        return analysisRepository.findByVideoIdOrderByIdDesc(videoId).stream().map(AnalysisDto.RunSummary::of).toList();
    }

    public AnalysisDto one(Long videoId, Long analysisId) {
        return toDto(find(videoId, analysisId));
    }

    VideoAnalysis find(Long videoId, Long analysisId) {
        return analysisRepository.findById(analysisId)
                .filter(a -> a.getVideoId().equals(videoId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "analysis not found"));
    }

    AnalysisDto toDto(VideoAnalysis a) {
        List<OffTopicDto> offTopic = List.of();
        if (a.getOffTopicJson() != null) {
            try {
                offTopic = mapper.readValue(a.getOffTopicJson(), new TypeReference<>() { });
            } catch (Exception e) {
                log.warn("bad off-topic json in analysis {}", a.getId(), e);
            }
        }
        List<AnalysisDto.ToolCallDto> toolCalls = List.of();
        if (a.getToolLogJson() != null) {
            try {
                toolCalls = mapper.readValue(a.getToolLogJson(), new TypeReference<>() { });
            } catch (Exception e) {
                log.warn("bad tool log json in analysis {}", a.getId(), e);
            }
        }
        return AnalysisDto.of(a, claimRepository.findByAnalysisIdOrderBySeq(a.getId()), offTopic,
                observationRepository.findByAnalysisIdOrderById(a.getId()), toolCalls);
    }

    /** Same idea as M1: runs cut off by a restart are started again. */
    @EventListener(ApplicationReadyEvent.class)
    public void resumeInterruptedRuns() {
        for (VideoAnalysis a : analysisRepository.findByStatus(AnalysisStatus.RUNNING)) {
            log.info("resuming analysis {} after {} attempts", a.getId(), a.getAttempts());
            Jobs.resume(a.getAttempts(), () -> processor.run(a.getId()), m -> markFailed(a, m));
        }
    }

    private void markFailed(VideoAnalysis analysis, String message) {
        analysis.markFailed(message);
        analysisRepository.save(analysis);
    }
}
