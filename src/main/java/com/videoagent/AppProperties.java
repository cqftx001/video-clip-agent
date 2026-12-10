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
     * M4 clipping. A cut may move this far outside / inside its piece to land in a pause.
     * vadCommand + vadModel: if both are set and exist, pauses come from the VAD (works under background
     * music); otherwise from ffmpeg silencedetect (silenceNoise / silenceMinSeconds).
     */
    public record Clip(long snapOutwardMs, long snapInwardMs, String silenceNoise, double silenceMinSeconds,
                       String vadCommand, String vadModel) {
    }
}
