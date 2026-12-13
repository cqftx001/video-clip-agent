package com.videoagent.compilation;

import java.util.List;

/** The model's judgement of the parts the search found. */
public record ScoreDraft(List<Score> scores) {

    /** id = the part; score 0–3; sameAs = the id of a part that says the same, or null. */
    public record Score(Long id, int score, String reason, Long sameAs) {
    }
}
