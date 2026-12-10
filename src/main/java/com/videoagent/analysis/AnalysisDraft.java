package com.videoagent.analysis;

import java.util.List;

/**
 * What the LLM returns (Spring AI turns its JSON into these records).
 * The model only writes segment IDs like "S0012", never timestamps:
 * CitationValidator checks every ID and turns it into a time range.
 */
public record AnalysisDraft(String oneLiner, String summary, List<ClaimDraft> claims, List<OffTopicDraft> offTopic) {

    /**
     * One core claim, with the condition it only holds under (may be empty) and its evidence.
     * visual (M3 agent mode only): IDs of frame observations ("V1") the agent made with lookAtFrames.
     */
    public record ClaimDraft(String claim, String qualifier, List<EvidenceDraft> evidence, List<String> visual) {

        /** Baseline-style claim without visual evidence. */
        public ClaimDraft(String claim, String qualifier, List<EvidenceDraft> evidence) {
            this(claim, qualifier, evidence, List.of());
        }
    }

    /** A contiguous run of segments from..to (to may be empty = one segment) plus a short label, e.g. "实验前提". */
    public record EvidenceDraft(String from, String to, String note) {
    }

    /**
     * A part of the video that is not core content (intro music, ad, lyrics, small talk …):
     * segments from..to, a kind such as "片头" / "广告", and why. The summary should not rely on it,
     * and M4 clipping can cut it.
     */
    public record OffTopicDraft(String from, String to, String kind, String reason) {
    }
}
