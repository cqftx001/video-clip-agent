package com.videoagent.transcript;

import jakarta.persistence.*;

/**
 * One sentence (or short phrase) of the transcript, on the original video timeline.
 * segKey ("S0001", "S0002", ...) is the stable ID the LLM will cite in M2;
 * the program turns that ID back into a time range, the model never writes timestamps.
 */
@Entity
@Table(name = "transcript_segment",
        uniqueConstraints = @UniqueConstraint(columnNames = {"videoId", "segKey"}),
        indexes = @Index(columnList = "videoId, seq"))
public class TranscriptSegment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long videoId;

    /** 1-based order within the video. */
    @Column(nullable = false)
    private int seq;

    @Column(nullable = false, length = 16)
    private String segKey;

    @Column(nullable = false)
    private long startMs;

    @Column(nullable = false)
    private long endMs;

    @Column(nullable = false, length = 2000)
    private String text;

    protected TranscriptSegment() {
    }

    public TranscriptSegment(Long videoId, int seq, long startMs, long endMs, String text) {
        this.videoId = videoId;
        this.seq = seq;
        this.segKey = keyOf(seq);
        this.startMs = startMs;
        this.endMs = endMs;
        this.text = text;
    }

    public static String keyOf(int seq) {
        return String.format("S%04d", seq);
    }

    public Long getId() { return id; }
    public Long getVideoId() { return videoId; }
    public int getSeq() { return seq; }
    public String getSegKey() { return segKey; }
    public long getStartMs() { return startMs; }
    public long getEndMs() { return endMs; }
    public String getText() { return text; }
}
