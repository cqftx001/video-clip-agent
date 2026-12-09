package com.videoagent.analysis;

import com.videoagent.transcript.TranscriptSegment;
import java.util.List;

/** The LLM step behind an interface, so tests can use a fake and the provider can be swapped. */
public interface TranscriptAnalyzer {

    /** M2 baseline: one call, transcript only, no tools. */
    AnalysisDraft analyze(String title, List<TranscriptSegment> segments);

    /** M3 agent: same output, but the model may call the tools (context lookup, look at frames) first. */
    AnalysisDraft analyzeWithTools(String title, List<TranscriptSegment> segments, VideoTools tools);

    boolean isConfigured();

    /** Stored with each analysis, e.g. "openai:gpt-4o-mini", so results can be compared later. */
    String name();
}
