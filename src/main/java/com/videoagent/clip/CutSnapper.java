package com.videoagent.clip;

import java.util.List;

/**
 * Moves a cut point into the nearest pause, so a cut never lands in the middle of a word.
 *
 * Sentence times from ASR are estimates (±1–2 s), so cutting exactly there can chop a syllable.
 * ffmpeg's silencedetect gives the quiet intervals of the audio; a cut inside a quiet interval is
 * safe. If the point is already in a pause it stays; otherwise it moves to the closest pause edge,
 * but only if that is within the window (default 0.5 s). Otherwise it stays as it is.
 */
public final class CutSnapper {

    private CutSnapper() {
    }

    /** silences: [startMs, endMs] pairs from ffmpeg silencedetect, in any order. */
    public static long snap(long cutMs, List<long[]> silences, long windowMs) {
        long best = cutMs;
        long bestDistance = Long.MAX_VALUE;
        for (long[] s : silences) {
            long nearest = Math.max(s[0], Math.min(cutMs, s[1])); // clamp the cut into this pause
            long distance = Math.abs(nearest - cutMs);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = nearest;
            }
        }
        return bestDistance <= windowMs ? best : cutMs;
    }
}
