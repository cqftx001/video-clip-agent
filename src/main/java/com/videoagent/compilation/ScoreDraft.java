package com.videoagent.compilation;

import java.util.List;

/** The model's judgement of the parts the search found. */
public record ScoreDraft(List<Score> scores) {

    /** id = the part; sameAs = the id of a part that says the same, or null. The reason comes before the score (0–3) on purpose. */
    public record Score(Long id, String reason, int score, Long sameAs) {
    }
}
