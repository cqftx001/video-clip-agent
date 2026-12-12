package com.videoagent.video;

import org.hibernate.annotations.ColumnDefault;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "video_asset")
public class VideoAsset {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Original file name shown in the UI. */
    @Column(nullable = false)
    private String title;

    /** Where the video came from: "upload", or the https URL it was imported from (M3). */
    @Column(nullable = false, length = 2000)
    private String source;

    /** M3: an .srt link given together with a video link; downloaded with the video. */
    @Column(length = 2000)
    private String subtitleUrl;

    /** Spoken language chosen at upload: "zh", "en" or "auto"; null = the configured default (zh). */
    @Column(length = 8)
    private String language;

    /** Path of the stored video file on local disk. */
    @Column(nullable = false)
    private String filePath;

    /** Path of an uploaded .srt file, null if the user did not give one. */
    private String subtitlePath;

    private String contentType;

    /** Null until ffprobe has run (or if ffprobe is not installed). */
    private Long durationMs;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private VideoStatus status;

    /** "srt" or "asr:<model>", so we know how the transcript was produced. */
    private String transcriptSource;

    /** How often the job has been started; a restart resumes it until Jobs.MAX_ATTEMPTS. */
    @ColumnDefault("0")
    @Column(nullable = false)
    private int attempts;

    @Column(length = 1000)
    private String errorMessage;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public String getLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }
    public String getSubtitleUrl() { return subtitleUrl; }
    public void setSubtitleUrl(String subtitleUrl) { this.subtitleUrl = subtitleUrl; }
    public boolean isFromLink() { return source != null && source.startsWith("http"); }
    public String getFilePath() { return filePath; }
    public void setFilePath(String filePath) { this.filePath = filePath; }
    public String getSubtitlePath() { return subtitlePath; }
    public void setSubtitlePath(String subtitlePath) { this.subtitlePath = subtitlePath; }
    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }
    public Long getDurationMs() { return durationMs; }
    public void setDurationMs(Long durationMs) { this.durationMs = durationMs; }
    public VideoStatus getStatus() { return status; }
    public void setStatus(VideoStatus status) { this.status = status; }
    public String getTranscriptSource() { return transcriptSource; }
    public void setTranscriptSource(String transcriptSource) { this.transcriptSource = transcriptSource; }
    public int getAttempts() { return attempts; }
    public void setAttempts(int attempts) { this.attempts = attempts; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
