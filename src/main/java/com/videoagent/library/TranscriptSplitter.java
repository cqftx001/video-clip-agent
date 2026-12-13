package com.videoagent.library;

/** Splits a numbered transcript into topics. Behind an interface so tests can fake the model. */
public interface TranscriptSplitter {

    SplitDraft split(String prompt);

    boolean isConfigured();
}
