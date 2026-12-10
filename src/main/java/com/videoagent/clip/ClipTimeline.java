package com.videoagent.clip;

import com.videoagent.transcript.TranscriptSegment;
import java.util.ArrayList;
import java.util.List;

/**
 * Maps original-video times to clip times and writes the clip's subtitles.
 *
 * The clip is the pieces played one after another, so a moment at t inside piece k is at
 * (sum of the lengths of pieces 0..k-1) + (t - piece k start) in the clip. Each transcript sentence that
 * overlaps a piece becomes one subtitle, cut to the part inside the piece.
 */
public final class ClipTimeline {

    private ClipTimeline() {
    }

    /** A piece with its final (snapped) cut times on the original timeline. */
    public record Cut(long startMs, long endMs) {
    }

    public record Cue(long startMs, long endMs, String text) {
    }

    public static List<Cue> subtitles(List<Cut> cuts, List<TranscriptSegment> segments) {
        List<Cue> cues = new ArrayList<>();
        long offset = 0;
        for (Cut c : cuts) {
            for (TranscriptSegment s : segments) {
                long start = Math.max(s.getStartMs(), c.startMs());
                long end = Math.min(s.getEndMs(), c.endMs());
                if (end - start < 200) continue; // not really in this piece (or just a sliver at a snapped edge)
                cues.add(new Cue(offset + start - c.startMs(), offset + end - c.startMs(), s.getText()));
            }
            offset += c.endMs() - c.startMs();
        }
        return cues;
    }

    public static String toSrt(List<Cue> cues) {
        StringBuilder sb = new StringBuilder();
        int n = 1;
        for (Cue c : cues) {
            sb.append(n++).append('\n').append(time(c.startMs(), ',')).append(" --> ").append(time(c.endMs(), ','))
                    .append('\n').append(c.text()).append("\n\n");
        }
        return sb.toString();
    }

    /** WebVTT is what the browser's <track> element can show; same cues, different header and decimal mark. */
    public static String toVtt(List<Cue> cues) {
        StringBuilder sb = new StringBuilder("WEBVTT\n\n");
        for (Cue c : cues) {
            sb.append(time(c.startMs(), '.')).append(" --> ").append(time(c.endMs(), '.')).append('\n')
                    .append(c.text()).append("\n\n");
        }
        return sb.toString();
    }

    static String time(long ms, char decimal) {
        return String.format("%02d:%02d:%02d%c%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, decimal, ms % 1000);
    }
}
