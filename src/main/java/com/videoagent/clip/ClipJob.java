package com.videoagent.clip;

import org.hibernate.annotations.ColumnDefault;
import com.videoagent.analysis.AnalysisStatus;
import jakarta.persistence.*;
import java.time.Instant;

/**
 * One clip request: "cut video 5 down to 60 s, focus on X". Every request is a new row, so earlier
 * versions stay and can be compared. Same @Async + status column pattern as uploads and analyses.
 */
@Entity
@Table(name = "clip_job", indexes = @Index(columnList = "videoId"))
public class ClipJob {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long videoId;

    /** The analysis whose claims / off-topic parts were given to the model; null if there was none. */
    private Long analysisId;

    @Column(length = 500)
    private String goal;

    private long targetMs;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AnalysisStatus status;

    /** The kept pieces (IDs, planned and snapped times, reason) as JSON; only displayed, never queried. */
    @Lob
    private String piecesJson;

    private long totalMs;

    /**
     * Unused since planning became "score + knapsack" (no revision round). Kept because databases created by
     * the first M4 version have it as NOT NULL and ddl-auto=update never drops columns; always 0.
     */
    private int revisions;

    /** Notes on the plan, e.g. unknown IDs or "only 70% of the target used"; shown as a warning. */
    @Column(length = 1000)
    private String warning;

    @Column(length = 1000)
    private String errorMessage;

    private long llmMillis;
    private long renderMillis;

    /** How often the job has been started; a restart resumes it until Jobs.MAX_ATTEMPTS. */
    @ColumnDefault("0")
    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant finishedAt;

    protected ClipJob() {
    }

    public ClipJob(Long videoId, long targetMs, String goal) {
        this.videoId = videoId;
        this.targetMs = targetMs;
        this.goal = goal == null ? "" : (goal.length() > 500 ? goal.substring(0, 500) : goal);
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

    public void recordPlan(Long analysisId, String piecesJson, long totalMs, String warning, long llmMillis) {
        this.analysisId = analysisId;
        this.piecesJson = piecesJson;
        this.totalMs = totalMs;
        this.warning = warning == null || warning.length() <= 1000 ? warning : warning.substring(0, 1000);
        this.llmMillis = llmMillis;
    }

    public void markDone(long renderMillis) {
        this.status = AnalysisStatus.DONE;
        this.renderMillis = renderMillis;
        this.finishedAt = Instant.now();
    }

    public int getAttempts() { return attempts; }
    public Long getId() { return id; }
    public Long getVideoId() { return videoId; }
    public Long getAnalysisId() { return analysisId; }
    public String getGoal() { return goal; }
    public long getTargetMs() { return targetMs; }
    public AnalysisStatus getStatus() { return status; }
    public String getPiecesJson() { return piecesJson; }
    public long getTotalMs() { return totalMs; }
    public String getWarning() { return warning; }
    public String getErrorMessage() { return errorMessage; }
    public long getLlmMillis() { return llmMillis; }
    public long getRenderMillis() { return renderMillis; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
