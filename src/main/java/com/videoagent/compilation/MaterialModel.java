package com.videoagent.compilation;

/** The model calls of a compilation, behind an interface so tests can use a fake. */
public interface MaterialModel {

    /** Lets the model search with the tools until it has enough; returns its closing note. */
    String search(String prompt, MaterialTools tools);

    ScoreDraft score(String prompt);

    boolean isConfigured();
}
