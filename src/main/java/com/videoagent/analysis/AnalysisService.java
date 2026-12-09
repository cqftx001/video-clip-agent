package com.videoagent.analysis;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.analysis.AnalysisDto.AudienceDto;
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
    private static final Logger log = LoggerFactory.getLogger(AnalysisService.class);

    private final VideoAnalysisRepository analysisRepository;
    private final ClaimRepository claimRepository;
    private final VideoAssetRepository videoRepository;
    private final TranscriptAnalyzer analyzer;
    private final AnalysisProcessor processor;
    private final ObjectMapper mapper;

    public AnalysisService(VideoAnalysisRepository analysisRepository, ClaimRepository claimRepository,
                           VideoAssetRepository videoRepository, TranscriptAnalyzer analyzer,
                           AnalysisProcessor processor, ObjectMapper mapper) {
        this.analysisRepository = analysisRepository;
        this.claimRepository = claimRepository;
        this.videoRepository = videoRepository;
        this.analyzer = analyzer;
        this.processor = processor;
        this.mapper = mapper;
    }

    /** Starts a new analysis run in the background. Fails fast on things the user can fix. */
    public VideoAnalysis start(Long videoId) {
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
        VideoAnalysis analysis = analysisRepository.save(new VideoAnalysis(videoId, MODE_BASELINE, analyzer.name()));
        processor.run(analysis.getId());
        return analysis;
    }

    /** The newest run for a video (running, done or failed). */
    public AnalysisDto latest(Long videoId) {
        VideoAnalysis a = analysisRepository.findFirstByVideoIdOrderByIdDesc(videoId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no analysis yet"));
        return toDto(a);
    }

    AnalysisDto toDto(VideoAnalysis a) {
        List<AudienceDto> audiences = List.of();
        if (a.getAudienceJson() != null) {
            try {
                audiences = mapper.readValue(a.getAudienceJson(), new TypeReference<>() { });
            } catch (Exception e) {
                log.warn("bad audience json in analysis {}", a.getId(), e);
            }
        }
        return AnalysisDto.of(a, claimRepository.findByAnalysisIdOrderBySeq(a.getId()), audiences);
    }

    /** Same idea as M1: a restart kills in-memory jobs, so mark them FAILED instead of RUNNING forever. */
    @EventListener(ApplicationReadyEvent.class)
    public void markInterruptedRuns() {
        List<VideoAnalysis> stuck = analysisRepository.findByStatus(AnalysisStatus.RUNNING);
        for (VideoAnalysis a : stuck) {
            a.markFailed("Interrupted by a server restart, please run again.");
            analysisRepository.save(a);
        }
        if (!stuck.isEmpty()) log.info("marked {} interrupted analyses as FAILED", stuck.size());
    }
}
