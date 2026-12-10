package com.videoagent.clip;

import java.util.List;

/**
 * What the LLM returns for a clip: a score for each transcript line (whole-sentence unit) worth keeping.
 * The model judges importance; the program does the arithmetic (which lines fit the target).
 */
public record ClipDraft(List<Pick> picks) {

    /**
     * unit = the line label as shown, e.g. "S0005-S0007" or "S0008".
     * score = 3 must keep (core conclusion), 2 important (key reason / example), 1 nice to have.
     * Lines not listed count as 0 and are never kept.
     */
    public record Pick(String unit, int score, String reason) {
    }
}
