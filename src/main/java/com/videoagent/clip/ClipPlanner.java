package com.videoagent.clip;

/** The LLM step of clipping, behind an interface so tests can use a fake. */
public interface ClipPlanner {

    /** prompt = transcript + claims + off-topic + goal; feedback = problems with the last plan, or null. */
    ClipDraft plan(String prompt, String feedback);

    boolean isConfigured();
}
