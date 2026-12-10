package com.videoagent;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings under the "app" prefix in application.yml. */
@ConfigurationProperties(prefix = "app")
public record AppProperties(String storageDir, String ffmpegPath, String ffprobePath, Asr asr, Analysis analysis,
                            Link link, Agent agent, Clip clip) {

    /** hotwords: comma separated terms the speaker uses (e.g. "Redis, Canal, binlog"), added to the prompt. */
    public record Asr(String baseUrl, String apiKey, String model, String language, String prompt, String hotwords) {
        public boolean configured() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    public record Analysis(int maxTranscriptChars, int maxEvidenceSpan) {
    }

    /** M3 link import. allowPrivateHosts is only for tests / local demos (it turns off the SSRF check). */
    public record Link(boolean allowPrivateHosts, long maxBytes) {
    }

    /** M3 agent mode: which vision model reads the frames, and hard limits on tool calls per run. */
    public record Agent(String visionModel, int maxFrameCalls, int framesPerCall, int maxContextCalls) {
    }

    /**
     * M4 clipping. allowedOverPercent: how far over the target the plan may be before we ask the model
     * to cut more (one revision). snapWindowMs: how far a cut may move to land in a pause.
     */
    public record Clip(int allowedOverPercent, long snapWindowMs, String silenceNoise, double silenceMinSeconds) {
    }
}
