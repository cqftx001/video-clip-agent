package com.videoagent;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings under the "app" prefix in application.yml. */
@ConfigurationProperties(prefix = "app")
public record AppProperties(String storageDir, String ffmpegPath, String ffprobePath, Asr asr, Analysis analysis) {

    public record Asr(String baseUrl, String apiKey, String model, String language, String prompt) {
        public boolean configured() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    public record Analysis(int maxTranscriptChars, int maxEvidenceSpan) {
    }
}
