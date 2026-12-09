package com.videoagent.analysis;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * A checked citation: segments fromKey..toKey, already resolved to milliseconds on the original timeline.
 * Storing the resolved times means the page (and M4 clipping) never has to trust the model for times.
 */
@Embeddable
public class EvidenceRange {

    @Column(nullable = false, length = 16)
    private String fromKey;

    @Column(nullable = false, length = 16)
    private String toKey;

    private long startMs;

    private long endMs;

    @Column(length = 100)
    private String note;

    /** M3: "V1" when this evidence is a frame observation, null for plain transcript evidence. */
    @Column(length = 8)
    private String visualKey;

    protected EvidenceRange() {
    }

    public EvidenceRange(String fromKey, String toKey, long startMs, long endMs, String note, String visualKey) {
        this(fromKey, toKey, startMs, endMs, note);
        this.visualKey = visualKey;
    }

    public EvidenceRange(String fromKey, String toKey, long startMs, long endMs, String note) {
        this.fromKey = fromKey;
        this.toKey = toKey;
        this.startMs = startMs;
        this.endMs = endMs;
        this.note = note == null ? "" : (note.length() > 100 ? note.substring(0, 100) : note);
    }

    public static EvidenceRange from(CitationValidator.Evidence e) {
        return new EvidenceRange(e.fromKey(), e.toKey(), e.startMs(), e.endMs(), e.note(), e.visualKey());
    }

    public String getFromKey() { return fromKey; }
    public String getToKey() { return toKey; }
    public long getStartMs() { return startMs; }
    public long getEndMs() { return endMs; }
    public String getNote() { return note; }
    public String getVisualKey() { return visualKey; }
}
