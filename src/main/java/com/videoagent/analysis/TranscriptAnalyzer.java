package com.videoagent.analysis;

import com.videoagent.transcript.TranscriptSegment;
import java.util.List;

/** The LLM step behind an interface, so tests can use a fake and the provider can be swapped. */
public interface TranscriptAnalyzer {

    AnalysisDraft analyze(String title, List<TranscriptSegment> segments);

    boolean isConfigured();

    /** Stored with each analysis, e.g. "openai:gpt-4o-mini", so results can be compared later. */
    String name();
}
