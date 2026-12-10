package com.videoagent.clip;

/** The LLM step of clipping, behind an interface so tests can use a fake. */
public interface ClipPlanner {

    /** prompt = transcript lines + claims + off-topic + goal; returns a score per line worth keeping. */
    ClipDraft plan(String prompt);

    boolean isConfigured();
}
