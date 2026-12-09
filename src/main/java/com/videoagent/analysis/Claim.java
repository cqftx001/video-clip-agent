package com.videoagent.analysis;

import jakarta.persistence.*;
import java.util.ArrayList;
import java.util.List;

/**
 * One core claim of a video, with the segment ranges that support it.
 * Evidence is stored as an @ElementCollection (table claim_evidence): it has no life of its own,
 * it is always loaded and saved together with its claim.
 */
@Entity
@Table(name = "claim", indexes = @Index(columnList = "analysisId, seq"))
public class Claim {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long analysisId;

    @Column(nullable = false)
    private Long videoId;

    @Column(nullable = false)
    private int seq;

    @Column(nullable = false, length = 1000)
    private String text;

    /** The condition under which the claim holds; empty if none. */
    @Column(length = 1000)
    private String qualifier;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "claim_evidence", joinColumns = @JoinColumn(name = "claim_id"))
    @OrderColumn(name = "pos")
    private List<EvidenceRange> evidence = new ArrayList<>();

    protected Claim() {
    }

    public Claim(Long analysisId, Long videoId, int seq, String text, String qualifier, List<EvidenceRange> evidence) {
        this.analysisId = analysisId;
        this.videoId = videoId;
        this.seq = seq;
        this.text = text;
        this.qualifier = qualifier;
        this.evidence = new ArrayList<>(evidence);
    }

    public Long getId() { return id; }
    public Long getAnalysisId() { return analysisId; }
    public Long getVideoId() { return videoId; }
    public int getSeq() { return seq; }
    public String getText() { return text; }
    public String getQualifier() { return qualifier; }
    public List<EvidenceRange> getEvidence() { return evidence; }
}
