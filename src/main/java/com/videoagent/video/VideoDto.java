package com.videoagent.video;

import java.time.Instant;

public record VideoDto(Long id, String title, String source, Long durationMs, VideoStatus status,
                       String transcriptSource, String language, String errorMessage, Instant createdAt) {

    public static VideoDto from(VideoAsset v) {
        return new VideoDto(v.getId(), v.getTitle(), v.getSource(), v.getDurationMs(), v.getStatus(),
                v.getTranscriptSource(), v.getLanguage() == null ? "zh" : v.getLanguage(), v.getErrorMessage(), v.getCreatedAt());
    }
}
