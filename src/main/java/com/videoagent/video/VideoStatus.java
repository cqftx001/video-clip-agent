package com.videoagent.video;

public enum VideoStatus {
    /** File saved, waiting for the background job. */
    UPLOADED,
    /** Background job is probing / transcribing. */
    PROCESSING,
    /** Transcript is saved and the page can be used. */
    READY,
    /** Something failed; see errorMessage. Can be retried. */
    FAILED
}
