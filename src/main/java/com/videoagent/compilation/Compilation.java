package com.videoagent.compilation;

import com.videoagent.analysis.AnalysisStatus;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * "Cut everything in the library about this topic into one video." The job has two steps in two pools:
 * find the material (model), then cut it (ffmpeg). foundJson is set in between, so a restart during the
 * second step does not pay for the search again.
 */
@Entity
@Table(name = "compilation")
public class Compilation {

    /** ONCE: one search with the topic itself. AGENT: the model searches again until it has enough. */
    public enum Mode { ONCE, AGENT }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 200)
    private String topic;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Mode mode;

    /** null = only find the material. */
    private Long targetMs;

    /** Only use these videos; null = the whole library. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    private List<Long> videoIds;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AnalysisStatus status;

    @Column(nullable = false)
    private int attempts;

    @Column(columnDefinition = "text")
    private String foundJson;
    @Column(columnDefinition = "text")
    private String piecesJson;
    @Column(columnDefinition = "text")
    private String toolLogJson;

    /** What the model or the program wants the user to know, e.g. "nothing about X was found". */
    @Column(length = 2000)
    private String note;

    @Column(length = 1000)
    private String errorMessage;

    private long totalMs;
    private long findMillis;
    private long renderMillis;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant finishedAt;

    protected Compilation() {
    }

    public Compilation(String topic, Mode mode, Long targetMs, List<Long> videoIds) {
        this.topic = topic;
        this.mode = mode;
        this.targetMs = targetMs;
        this.videoIds = videoIds;
        this.status = AnalysisStatus.RUNNING;
        this.createdAt = Instant.now();
    }

    public void countAttempt() {
        attempts++;
    }

    /** The search is done; the cut gets its own attempts. */
    public void recordFound(String foundJson, String toolLogJson, String note, long findMillis) {
        this.foundJson = foundJson;
        this.toolLogJson = toolLogJson;
        this.note = cut(note, 2000);
        this.findMillis = findMillis;
        this.attempts = 0;
    }

    public void recordPieces(String piecesJson, long totalMs) {
        this.piecesJson = piecesJson;
        this.totalMs = totalMs;
    }

    public void markDone(long renderMillis) {
        this.status = AnalysisStatus.DONE;
        this.renderMillis = renderMillis;
        this.finishedAt = Instant.now();
    }

    public void markFailed(String message) {
        this.status = AnalysisStatus.FAILED;
        this.errorMessage = cut(message == null ? "unknown error" : message, 1000);
        this.finishedAt = Instant.now();
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    public Long getId() { return id; }
    public String getTopic() { return topic; }
    public Mode getMode() { return mode; }
    public Long getTargetMs() { return targetMs; }
    public List<Long> getVideoIds() { return videoIds; }
    public AnalysisStatus getStatus() { return status; }
    public int getAttempts() { return attempts; }
    public String getFoundJson() { return foundJson; }
    public String getPiecesJson() { return piecesJson; }
    public String getToolLogJson() { return toolLogJson; }
    public String getNote() { return note; }
    public String getErrorMessage() { return errorMessage; }
    public long getTotalMs() { return totalMs; }
    public long getFindMillis() { return findMillis; }
    public long getRenderMillis() { return renderMillis; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
