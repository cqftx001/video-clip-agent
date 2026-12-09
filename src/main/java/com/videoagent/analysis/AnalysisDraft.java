package com.videoagent.analysis;

import java.util.List;

/**
 * What the LLM returns (Spring AI turns its JSON into these records).
 * The model only writes segment IDs like "S0012", never timestamps:
 * CitationValidator checks every ID and turns it into a time range.
 */
public record AnalysisDraft(String oneLiner, String summary, List<ClaimDraft> claims, List<AudienceDraft> audiences) {

    /** One core claim, with the condition it only holds under (may be empty) and its evidence. */
    public record ClaimDraft(String claim, String qualifier, List<EvidenceDraft> evidence) {
    }

    /** A contiguous run of segments from..to (to may be empty = one segment) plus a short label, e.g. "实验前提". */
    public record EvidenceDraft(String from, String to, String note) {
    }

    /** Who should watch, why (their need / what they gain), and where in the video that is shown. */
    public record AudienceDraft(String who, String reason, List<String> evidence) {
    }
}
