package com.videoagent.analysis;

import org.hibernate.annotations.ColumnDefault;
import jakarta.persistence.*;
import java.time.Instant;

/**
 * One analysis run of one video. Every click on "analyze" creates a new row, so old results stay
 * and the baseline (transcript-only) can later be compared with the agent version (M3).
 */
@Entity
@Table(name = "analysis")
public class VideoAnalysis {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long videoId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AnalysisStatus status;

    /** "transcript-only" (M2 baseline) or "agent" (M3: may call getContext / lookAtFrames). */
    @Column(nullable = false)
    private String mode;

    /** Which model produced it, e.g. "openai-compatible:gpt-4o-mini". */
    private String model;

    @Column(length = 500)
    private String oneLiner;

    /** Full summary with inline [S0012] citations (only valid ones are kept). */
    @Column(columnDefinition = "text")
    private String summary;

    /**
     * Off-topic ranges (intro, ad, lyrics …) as a JSON string. Only displayed for now (and used by M4
     * clipping as "cut this"), never queried, so a JSON column is enough.
     */
    @Column(columnDefinition = "text")
    private String offTopicJson;

    // Citation check results, so "citation validity" is a number we can report per run.
    private int citationsTotal;
    private int citationsValid;
    private int claimsDropped;

    @Column(length = 2000)
    private String rejectedCitations;

    @Column(length = 1000)
    private String errorMessage;

    private long llmMillis;

    // M3 agent mode: how many tools were called / frames extracted, and the full tool log (JSON) for replay.
    private int toolCallCount;
    private int frameCount;

    @Column(columnDefinition = "text")
    private String toolLogJson;

    /** How often the job has been started; a restart resumes it until Jobs.MAX_ATTEMPTS. */
    @ColumnDefault("0")
    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant finishedAt;

    protected VideoAnalysis() {
    }

    public VideoAnalysis(Long videoId, String mode, String model) {
        this.videoId = videoId;
        this.mode = mode;
        this.model = model;
        this.status = AnalysisStatus.RUNNING;
        this.createdAt = Instant.now();
    }

    public void countAttempt() {
        attempts++;
    }

    public void markFailed(String message) {
        this.status = AnalysisStatus.FAILED;
        String msg = message == null ? "unknown error" : message;
        this.errorMessage = msg.length() > 1000 ? msg.substring(0, 1000) : msg;
        this.finishedAt = Instant.now();
    }

    public void markDone(String oneLiner, String summary, String offTopicJson,
                         int citationsTotal, int citationsValid, int claimsDropped, String rejectedCitations,
                         long llmMillis) {
        this.status = AnalysisStatus.DONE;
        this.oneLiner = oneLiner.length() > 500 ? oneLiner.substring(0, 500) : oneLiner;
        this.summary = summary;
        this.offTopicJson = offTopicJson;
        this.citationsTotal = citationsTotal;
        this.citationsValid = citationsValid;
        this.claimsDropped = claimsDropped;
        this.rejectedCitations = rejectedCitations.length() > 2000 ? rejectedCitations.substring(0, 2000) : rejectedCitations;
        this.llmMillis = llmMillis;
        this.finishedAt = Instant.now();
    }

    public void recordTools(int toolCallCount, int frameCount, String toolLogJson) {
        this.toolCallCount = toolCallCount;
        this.frameCount = frameCount;
        this.toolLogJson = toolLogJson;
    }

    public int getAttempts() { return attempts; }
    public Long getId() { return id; }
    public Long getVideoId() { return videoId; }
    public AnalysisStatus getStatus() { return status; }
    public String getMode() { return mode; }
    public String getModel() { return model; }
    public String getOneLiner() { return oneLiner; }
    public String getSummary() { return summary; }
    public String getOffTopicJson() { return offTopicJson; }
    public int getCitationsTotal() { return citationsTotal; }
    public int getCitationsValid() { return citationsValid; }
    public int getClaimsDropped() { return claimsDropped; }
    public String getRejectedCitations() { return rejectedCitations; }
    public String getErrorMessage() { return errorMessage; }
    public long getLlmMillis() { return llmMillis; }
    public int getToolCallCount() { return toolCallCount; }
    public int getFrameCount() { return frameCount; }
    public String getToolLogJson() { return toolLogJson; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
