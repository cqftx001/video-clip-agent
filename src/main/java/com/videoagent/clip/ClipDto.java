package com.videoagent.clip;

import com.videoagent.analysis.AnalysisStatus;
import java.time.Instant;
import java.util.List;

/** What the page gets for one clip job. URLs are only set once the clip is DONE. */
public record ClipDto(Long id, Long videoId, Long analysisId, AnalysisStatus status, String goal, long targetMs,
                      long totalMs, List<PieceDto> pieces, int revisions, String warning, String errorMessage,
                      long llmMillis, long renderMillis, String videoUrl, String vttUrl, String srtUrl,
                      Instant createdAt, Instant finishedAt) {

    /**
     * One kept piece. startMs/endMs = sentence times from the transcript; cutStartMs/cutEndMs = where the
     * cut really is after moving into a pause; clipStartMs = where the piece starts inside the clip.
     * startInPause / endInPause = false means no pause was found near that cut, so it may cut a word
     * (shown as a warning on the page).
     */
    public record PieceDto(String from, String to, long startMs, long endMs, long cutStartMs, long cutEndMs,
                           long clipStartMs, String reason, boolean startInPause, boolean endInPause) {
    }
}
