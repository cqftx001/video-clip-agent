package com.videoagent.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.AppProperties;
import com.videoagent.analysis.AnalysisDto.AudienceDto;
import com.videoagent.analysis.AnalysisDto.EvidenceDto;
import com.videoagent.transcript.TranscriptSegment;
import com.videoagent.transcript.TranscriptSegmentRepository;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Background analysis job, same pattern as M1's VideoProcessor: @Async thread + status column in the DB.
 * Steps: load transcript → one LLM call → check citations in code → save claims + summary.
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

    public AnalysisProcessor(VideoAnalysisRepository analysisRepository, ClaimRepository claimRepository,
                             VideoAssetRepository videoRepository, TranscriptSegmentRepository segmentRepository,
                             TranscriptAnalyzer analyzer, AppProperties props, ObjectMapper mapper,
                             TransactionTemplate tx) {
        this.analysisRepository = analysisRepository;
        this.claimRepository = claimRepository;
        this.videoRepository = videoRepository;
        this.segmentRepository = segmentRepository;
        this.analyzer = analyzer;
        this.settings = props.analysis();
        this.mapper = mapper;
        this.tx = tx;
    }

    @Async
    public void run(Long analysisId) {
        VideoAnalysis analysis = analysisRepository.findById(analysisId).orElse(null);
        if (analysis == null) return;
        try {
            VideoAsset video = videoRepository.findById(analysis.getVideoId()).orElseThrow();
            List<TranscriptSegment> segments = segmentRepository.findByVideoIdOrderBySeq(video.getId());

            int chars = segments.stream().mapToInt(s -> s.getText().length()).sum();
            if (chars > settings.maxTranscriptChars()) {
                throw new IllegalStateException("Transcript has " + chars + " characters, more than the single-prompt limit of "
                        + settings.maxTranscriptChars() + ". Long videos need chunking (not built yet).");
            }

            long t0 = System.currentTimeMillis();
            AnalysisDraft draft = analyzer.analyze(video.getTitle(), segments);
            long llmMillis = System.currentTimeMillis() - t0;
            if (draft == null) throw new IllegalStateException("The model returned no result.");

            CitationValidator.Result result =
                    new CitationValidator(segments, video.getDurationMs(), settings.maxEvidenceSpan()).validate(draft);
            if (result.claims().isEmpty()) {
                throw new IllegalStateException("No claim had a valid citation (" + result.citationsTotal()
                        + " citations, all rejected): " + String.join("; ", result.rejected()));
            }
            save(analysis, result, llmMillis);
            log.info("analysis {} of video {} done: {} claims, citations {}/{} valid, {} ms in LLM",
                    analysisId, video.getId(), result.claims().size(), result.citationsValid(),
                    result.citationsTotal(), llmMillis);
        } catch (Exception e) {
            log.error("analysis {} failed", analysisId, e);
            analysis.markFailed(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            analysisRepository.save(analysis);
        }
    }

    /** Claims and the DONE status are written in one transaction: the page never sees half a result. */
    private void save(VideoAnalysis analysis, CitationValidator.Result result, long llmMillis) throws Exception {
        List<AudienceDto> audiences = result.audiences().stream()
                .map(a -> new AudienceDto(a.who(), a.reason(), a.evidence().stream().map(EvidenceDto::from).toList()))
                .toList();
        String audienceJson = mapper.writeValueAsString(audiences);

        tx.executeWithoutResult(status -> {
            List<Claim> claims = new ArrayList<>();
            int seq = 1;
            for (CitationValidator.ValidClaim c : result.claims()) {
                claims.add(new Claim(analysis.getId(), analysis.getVideoId(), seq++, c.text(), c.qualifier(),
                        c.evidence().stream().map(EvidenceRange::from).toList()));
            }
            claimRepository.saveAll(claims);
            analysis.markDone(result.oneLiner(), result.summary(), audienceJson,
                    result.citationsTotal(), result.citationsValid(), result.droppedClaims(),
                    String.join("; ", result.rejected()), llmMillis);
            analysisRepository.save(analysis);
        });
    }
}
