package com.videoagent.analysis;

import com.videoagent.jobs.Jobs;
import com.videoagent.jobs.JobPools;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.AppProperties;
import com.videoagent.analysis.AnalysisDto.OffTopicDto;
import com.videoagent.analysis.AnalysisDto.EvidenceDto;
import com.videoagent.transcript.TranscriptSegment;
import com.videoagent.transcript.TranscriptSegmentRepository;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import com.videoagent.media.MediaTools;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Background analysis job, same pattern as M1's VideoProcessor: @Async thread + status column in the DB.
 * Steps: load transcript → LLM (baseline: one call; agent: may call tools first) → check citations in code
 * → save claims + summary (+ frame observations and the tool log in agent mode).
 */
@Component
public class AnalysisProcessor {

    private static final Logger log = LoggerFactory.getLogger(AnalysisProcessor.class);

    private final VideoAnalysisRepository analysisRepository;
    private final ClaimRepository claimRepository;
    private final VideoAssetRepository videoRepository;
    private final TranscriptSegmentRepository segmentRepository;
    private final TranscriptAnalyzer analyzer;
    private final AppProperties.Analysis settings;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;
    private final FrameObservationRepository observationRepository;
    private final MediaTools mediaTools;
    private final VisionClient vision;
    private final Jobs jobs;
    private final AppProperties.Agent agentSettings;
    private final Path framesRoot;

    public AnalysisProcessor(VideoAnalysisRepository analysisRepository, ClaimRepository claimRepository,
                             VideoAssetRepository videoRepository, TranscriptSegmentRepository segmentRepository,
                             TranscriptAnalyzer analyzer, AppProperties props, ObjectMapper mapper,
                             TransactionTemplate tx, FrameObservationRepository observationRepository,
                             MediaTools mediaTools, VisionClient vision, Jobs jobs) {
        this.analysisRepository = analysisRepository;
        this.claimRepository = claimRepository;
        this.videoRepository = videoRepository;
        this.segmentRepository = segmentRepository;
        this.analyzer = analyzer;
        this.settings = props.analysis();
        this.mapper = mapper;
        this.tx = tx;
        this.observationRepository = observationRepository;
        this.mediaTools = mediaTools;
        this.vision = vision;
        this.jobs = jobs;
        this.agentSettings = props.agent();
        this.framesRoot = framesRoot(props);
    }

    /** Frames of analysis 7 go to {storage}/frames/7/V1_1.jpg … */
    static Path framesRoot(AppProperties props) {
        return Path.of(props.storageDir()).toAbsolutePath().resolve("frames");
    }

    @Async(JobPools.MODEL)
    public void run(Long analysisId) {
        VideoAnalysis analysis = analysisRepository.findById(analysisId).orElse(null);
        if (analysis == null) return;
        VideoTools tools = null;
        try {
            analysis.countAttempt();
            analysisRepository.save(analysis);
            VideoAsset video = videoRepository.findById(analysis.getVideoId()).orElseThrow();
            List<TranscriptSegment> segments = segmentRepository.findByVideoIdOrderBySeq(video.getId());

            int chars = segments.stream().mapToInt(s -> s.getText().length()).sum();
            if (chars > settings.maxTranscriptChars()) {
                throw new IllegalStateException("Transcript has " + chars + " characters, more than the single-prompt limit of "
                        + settings.maxTranscriptChars() + ". Long videos need chunking (not built yet).");
            }

            long t0 = System.currentTimeMillis();
            AnalysisDraft draft;
            if (AnalysisService.MODE_AGENT.equals(analysis.getMode())) {
                tools = new VideoTools(segments, Path.of(video.getFilePath()), framesRoot.resolve(String.valueOf(analysisId)),
                        mediaTools, vision, agentSettings, settings.maxEvidenceSpan());
                draft = analyzer.analyzeWithTools(video.getTitle(), segments, tools);
            } else {
                draft = analyzer.analyze(video.getTitle(), segments);
            }
            long llmMillis = System.currentTimeMillis() - t0;
            if (draft == null) throw new IllegalStateException("The model returned no result.");

            CitationValidator.Result result = new CitationValidator(segments, video.getDurationMs(),
                    settings.maxEvidenceSpan(), tools == null ? null : tools.observations()).validate(draft);
            if (result.claims().isEmpty()) {
                throw new IllegalStateException("No claim had a valid citation (" + result.citationsTotal()
                        + " citations, all rejected): " + String.join("; ", result.rejected()));
            }
            save(analysis, result, llmMillis, tools);
            log.info("analysis {} ({}) of video {} done: {} claims, citations {}/{} valid, {} tool calls, {} ms",
                    analysisId, analysis.getMode(), video.getId(), result.claims().size(), result.citationsValid(),
                    result.citationsTotal(), tools == null ? 0 : tools.calls().size(), llmMillis);
        } catch (Exception e) {
            if (jobs.stopping()) {
                log.info("analysis {} interrupted by shutdown, resumes at the next start", analysisId);
                return;
            }
            log.error("analysis {} failed", analysisId, e);
            analysis.markFailed(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            // Keep the tool log of a failed agent run too: that is exactly the run you want to replay.
            if (tools != null) saveTools(analysis, tools);
            analysisRepository.save(analysis);
        }
    }

    private void saveTools(VideoAnalysis analysis, VideoTools tools) {
        try {
            analysis.recordTools(tools.calls().size(), tools.framesExtracted(), mapper.writeValueAsString(tools.calls()));
        } catch (Exception e) {
            log.warn("could not serialize tool log of analysis {}", analysis.getId(), e);
        }
        for (VideoTools.Observation o : tools.observationList()) {
            observationRepository.save(new FrameObservation(analysis.getId(), o));
        }
    }

    /** Claims and the DONE status are written in one transaction: the page never sees half a result. */
    private void save(VideoAnalysis analysis, CitationValidator.Result result, long llmMillis, VideoTools tools)
            throws Exception {
        List<OffTopicDto> offTopic = result.offTopic().stream()
                .map(o -> new OffTopicDto(o.range().fromKey(), o.range().toKey(), o.range().startMs(), o.range().endMs(),
                        o.kind(), o.reason()))
                .toList();
        String offTopicJson = mapper.writeValueAsString(offTopic);

        tx.executeWithoutResult(status -> {
            List<Claim> claims = new ArrayList<>();
            int seq = 1;
            for (CitationValidator.ValidClaim c : result.claims()) {
                claims.add(new Claim(analysis.getId(), analysis.getVideoId(), seq++, c.text(), c.qualifier(),
                        c.evidence().stream().map(EvidenceRange::from).toList()));
            }
            claimRepository.saveAll(claims);
            if (tools != null) saveTools(analysis, tools);
            analysis.markDone(result.oneLiner(), result.summary(), offTopicJson,
                    result.citationsTotal(), result.citationsValid(), result.droppedClaims(),
                    String.join("; ", result.rejected()), llmMillis);
            analysisRepository.save(analysis);
        });
    }
}
