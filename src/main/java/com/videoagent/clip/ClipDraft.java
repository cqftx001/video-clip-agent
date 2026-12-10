package com.videoagent.clip;

import java.util.List;

/**
 * What the LLM returns for a clip: which original segments to keep, in order.
 * Like the analysis, it only writes segment IDs; the program turns them into times.
 */
public record ClipDraft(List<PieceDraft> pieces) {

    /** Keep segments from..to (one continuous run of whole sentences) and why, e.g. "核心结论". */
    public record PieceDraft(String from, String to, String reason) {
    }
}
