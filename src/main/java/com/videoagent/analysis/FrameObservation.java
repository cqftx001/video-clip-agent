package com.videoagent.analysis;

import jakarta.persistence.*;

/**
 * What the vision model saw in one range during an agent run (V1, V2 … within that run).
 * Frame images live on disk at {storage}/frames/{analysisId}/{key}_{n}.jpg, so only the times are stored.
 */
@Entity
@Table(name = "frame_observation", indexes = @Index(columnList = "analysisId"))
public class FrameObservation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long analysisId;

    @Column(nullable = false, length = 8)
    private String obsKey;

    @Column(nullable = false, length = 16)
    private String fromKey;

    @Column(nullable = false, length = 16)
    private String toKey;

    private long startMs;
    private long endMs;

    /** Comma separated, e.g. "38000,40000,42000". */
    @Column(length = 200)
    private String frameTimesMs;

    @Column(length = 500)
    private String question;

    @Column(length = 2000)
    private String answer;

    /** false = the vision call failed; such an observation can never be cited. */
    private boolean ok;

    protected FrameObservation() {
    }

    public FrameObservation(Long analysisId, VideoTools.Observation o) {
        this.analysisId = analysisId;
        this.obsKey = o.key();
        this.fromKey = o.fromKey();
        this.toKey = o.toKey();
        this.startMs = o.startMs();
        this.endMs = o.endMs();
        this.frameTimesMs = String.join(",", o.frameTimesMs().stream().map(String::valueOf).toList());
        this.question = cut(o.question(), 500);
        this.answer = cut(o.answer(), 2000);
        this.ok = o.ok();
    }

    private static String cut(String s, int max) {
        return s == null ? "" : (s.length() > max ? s.substring(0, max) : s);
    }

    public Long getId() { return id; }
    public Long getAnalysisId() { return analysisId; }
    public String getObsKey() { return obsKey; }
    public String getFromKey() { return fromKey; }
    public String getToKey() { return toKey; }
    public long getStartMs() { return startMs; }
    public long getEndMs() { return endMs; }
    public String getFrameTimesMs() { return frameTimesMs; }
    public String getQuestion() { return question; }
    public String getAnswer() { return answer; }
    public boolean isOk() { return ok; }
}
