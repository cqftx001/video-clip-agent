package com.videoagent.library;

import com.videoagent.analysis.AnalysisStatus;
import jakarta.persistence.*;
import java.time.Instant;

/** A video in the library, and the state of the job that splits and embeds its transcript. */
@Entity
@Table(name = "library_index")
public class LibraryIndex {

    @Id
    private Long videoId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AnalysisStatus status;

    /** How often the job has been started; a restart resumes it until Jobs.MAX_ATTEMPTS. */
    @Column(nullable = false)
    private int attempts;

    /** What the program had to correct in the model's split, e.g. "S0099 does not exist". */
    @Column(length = 1000)
    private String note;

    @Column(length = 1000)
    private String errorMessage;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant finishedAt;

    protected LibraryIndex() {
    }

    public LibraryIndex(Long videoId) {
        this.videoId = videoId;
        this.status = AnalysisStatus.RUNNING;
        this.createdAt = Instant.now();
    }

    public void countAttempt() {
        attempts++;
    }

    public void markDone(String note) {
        this.status = AnalysisStatus.DONE;
        this.note = cut(note);
        this.finishedAt = Instant.now();
    }

    public void markFailed(String message) {
        this.status = AnalysisStatus.FAILED;
        this.errorMessage = cut(message == null ? "unknown error" : message);
        this.finishedAt = Instant.now();
    }

    private static String cut(String s) {
        return s.length() > 1000 ? s.substring(0, 1000) : s;
    }

    public Long getVideoId() { return videoId; }
    public AnalysisStatus getStatus() { return status; }
    public int getAttempts() { return attempts; }
    public String getNote() { return note; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getFinishedAt() { return finishedAt; }
}
