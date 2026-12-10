package com.videoagent.analysis;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/** What the page gets: the analysis plus its claims, every citation already resolved to milliseconds. */
public record AnalysisDto(Long id, Long videoId, AnalysisStatus status, String mode, String model,
                          String oneLiner, String summary, List<ClaimDto> claims, List<OffTopicDto> offTopic,
                          int citationsTotal, int citationsValid, int claimsDropped, String rejectedCitations,
                          String errorMessage, long llmMillis, int toolCallCount, int frameCount,
                          List<ObservationDto> observations, List<ToolCallDto> toolCalls,
                          Instant createdAt, Instant finishedAt) {

    /** visualKey is null for transcript evidence, "V1" when the evidence is a frame observation. */
    public record EvidenceDto(String from, String to, long startMs, long endMs, String note, String visualKey) {
        static EvidenceDto from(EvidenceRange e) {
            return new EvidenceDto(e.getFromKey(), e.getToKey(), e.getStartMs(), e.getEndMs(), e.getNote(), e.getVisualKey());
        }

        static EvidenceDto from(CitationValidator.Evidence e) {
            return new EvidenceDto(e.fromKey(), e.toKey(), e.startMs(), e.endMs(), e.note(), e.visualKey());
        }
    }

    public record ClaimDto(int seq, String text, String qualifier, List<EvidenceDto> evidence) {
        static ClaimDto from(Claim c) {
            return new ClaimDto(c.getSeq(), c.getText(), c.getQualifier(),
                    c.getEvidence().stream().map(EvidenceDto::from).toList());
        }
    }

    /** A non-core part of the video (kind e.g. "片头", "广告"), already resolved to milliseconds. */
    public record OffTopicDto(String from, String to, long startMs, long endMs, String kind, String reason) {
    }

    /** One frame observation with the URLs of its frame images. */
    public record ObservationDto(String key, String from, String to, long startMs, long endMs,
                                 List<Long> frameTimesMs, List<String> frameUrls, String question, String answer,
                                 boolean ok) {
        static ObservationDto from(FrameObservation o, Long videoId) {
            List<Long> times = o.getFrameTimesMs() == null || o.getFrameTimesMs().isBlank() ? List.of()
                    : Arrays.stream(o.getFrameTimesMs().split(",")).map(Long::valueOf).toList();
            List<String> urls = new java.util.ArrayList<>();
            for (int i = 1; i <= times.size(); i++) {
                urls.add("/api/videos/" + videoId + "/analyses/" + o.getAnalysisId() + "/frames/" + o.getObsKey() + "/" + i);
            }
            return new ObservationDto(o.getObsKey(), o.getFromKey(), o.getToKey(), o.getStartMs(), o.getEndMs(),
                    times, urls, o.getQuestion(), o.getAnswer(), o.isOk());
        }
    }

    public record ToolCallDto(String tool, String args, String result, long millis) {
    }

    /** One row of the run list (no claims), for switching between baseline and agent runs. */
    public record RunSummary(Long id, AnalysisStatus status, String mode, String model, int citationsTotal,
                             int citationsValid, int toolCallCount, int frameCount, long llmMillis, Instant createdAt) {
        static RunSummary of(VideoAnalysis a) {
            return new RunSummary(a.getId(), a.getStatus(), a.getMode(), a.getModel(), a.getCitationsTotal(),
                    a.getCitationsValid(), a.getToolCallCount(), a.getFrameCount(), a.getLlmMillis(), a.getCreatedAt());
        }
    }

    static AnalysisDto of(VideoAnalysis a, List<Claim> claims, List<OffTopicDto> offTopic,
                          List<FrameObservation> observations, List<ToolCallDto> toolCalls) {
        return new AnalysisDto(a.getId(), a.getVideoId(), a.getStatus(), a.getMode(), a.getModel(),
                a.getOneLiner(), a.getSummary(), claims.stream().map(ClaimDto::from).toList(), offTopic,
                a.getCitationsTotal(), a.getCitationsValid(), a.getClaimsDropped(), a.getRejectedCitations(),
                a.getErrorMessage(), a.getLlmMillis(), a.getToolCallCount(), a.getFrameCount(),
                observations.stream().map(o -> ObservationDto.from(o, a.getVideoId())).toList(), toolCalls,
                a.getCreatedAt(), a.getFinishedAt());
    }
}
