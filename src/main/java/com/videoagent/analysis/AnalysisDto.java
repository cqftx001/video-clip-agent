package com.videoagent.analysis;

import java.time.Instant;
import java.util.List;

/** What the page gets: the analysis plus its claims, every citation already resolved to milliseconds. */
public record AnalysisDto(Long id, Long videoId, AnalysisStatus status, String mode, String model,
                          String oneLiner, String summary, List<ClaimDto> claims, List<AudienceDto> audiences,
                          int citationsTotal, int citationsValid, int claimsDropped, String rejectedCitations,
                          String errorMessage, long llmMillis, Instant createdAt, Instant finishedAt) {

    public record EvidenceDto(String from, String to, long startMs, long endMs, String note) {
        static EvidenceDto from(EvidenceRange e) {
            return new EvidenceDto(e.getFromKey(), e.getToKey(), e.getStartMs(), e.getEndMs(), e.getNote());
        }

        static EvidenceDto from(CitationValidator.Evidence e) {
            return new EvidenceDto(e.fromKey(), e.toKey(), e.startMs(), e.endMs(), e.note());
        }
    }

    public record ClaimDto(int seq, String text, String qualifier, List<EvidenceDto> evidence) {
        static ClaimDto from(Claim c) {
            return new ClaimDto(c.getSeq(), c.getText(), c.getQualifier(),
                    c.getEvidence().stream().map(EvidenceDto::from).toList());
        }
    }

    public record AudienceDto(String who, String reason, List<EvidenceDto> evidence) {
    }

    static AnalysisDto of(VideoAnalysis a, List<Claim> claims, List<AudienceDto> audiences) {
        return new AnalysisDto(a.getId(), a.getVideoId(), a.getStatus(), a.getMode(), a.getModel(),
                a.getOneLiner(), a.getSummary(), claims.stream().map(ClaimDto::from).toList(), audiences,
                a.getCitationsTotal(), a.getCitationsValid(), a.getClaimsDropped(), a.getRejectedCitations(),
                a.getErrorMessage(), a.getLlmMillis(), a.getCreatedAt(), a.getFinishedAt());
    }
}
