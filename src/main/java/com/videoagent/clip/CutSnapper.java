package com.videoagent.clip;

import java.util.List;

/**
 * Moves a cut point into a pause, so a cut never lands in the middle of a word.
 *
 * Sentence times from ASR are estimates (real test: off by 0.6–1.4 s), so cutting exactly there can chop
 * a syllable. ffmpeg's silencedetect gives the quiet intervals of the audio; a cut inside one is safe.
 *
 * Rule (the same for every cut, so it is easy to explain):
 *  1. already inside a pause → stay;
 *  2. otherwise look OUTWARD first (before a start, after an end) within the window: keeping a bit
 *     more is better than eating the first or last word;
 *  3. no pause outward → look inward within the window;
 *  4. no pause at all (e.g. a noisy screen recording) → keep the ASR time; the page flags it.
 */
public final class CutSnapper {

    private CutSnapper() {
    }

    /** isStart: true for the start of a piece (outward = earlier), false for the end (outward = later). */
    public static long snap(long cutMs, List<long[]> silences, long windowMs, boolean isStart) {
        if (inPause(cutMs, silences)) return cutMs;
        Long outward = nearest(cutMs, silences, windowMs, isStart);
        if (outward != null) return outward;
        Long inward = nearest(cutMs, silences, windowMs, !isStart);
        return inward != null ? inward : cutMs;
    }

    public static boolean inPause(long cutMs, List<long[]> silences) {
        for (long[] s : silences) {
            if (cutMs >= s[0] && cutMs <= s[1]) return true;
        }
        return false;
    }

    /** The closest pause edge before (before = true) or after the cut, within the window; null if none. */
    private static Long nearest(long cutMs, List<long[]> silences, long windowMs, boolean before) {
        Long best = null;
        for (long[] s : silences) {
            long edge = before ? s[1] : s[0];   // the pause edge closest to the cut on that side
            boolean rightSide = before ? edge < cutMs : edge > cutMs;
            if (rightSide && Math.abs(cutMs - edge) <= windowMs
                    && (best == null || Math.abs(cutMs - edge) < Math.abs(cutMs - best))) {
                best = edge;
            }
        }
        return best;
    }
}
