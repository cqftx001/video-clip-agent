package com.videoagent.clip;

import java.util.List;

/**
 * Moves a cut point into a pause, so a cut never lands in the middle of a word.
 *
 * Sentence times from ASR are estimates (real test: off by up to 1.4 s), so cutting exactly there can chop
 * a syllable. ffmpeg's silencedetect gives the quiet intervals of the audio; a cut inside one is safe.
 *
 * Rule:
 *  1. already inside a pause → stay;
 *  2. otherwise take the nearest pause edge, but only up to outwardMs OUTSIDE the piece (before a start,
 *     after an end) and up to inwardMs inside it;
 *  3. no pause in range (e.g. a noisy screen recording) → keep the ASR time; the page flags it.
 * Why outward is short: moving a start 1.4 s earlier pulled in the last words of the previous sentence
 * ("而且会一直被读到，第二种方案是…"), which sounds worse than a slightly tight cut.
 */
public final class CutSnapper {

    private CutSnapper() {
    }

    /** isStart: true for the start of a piece (outward = earlier), false for the end (outward = later). */
    public static long snap(long cutMs, List<long[]> silences, long outwardMs, long inwardMs, boolean isStart) {
        if (inPause(cutMs, silences)) return cutMs;
        long best = cutMs;
        long bestDistance = Long.MAX_VALUE;
        for (long[] s : silences) {
            boolean before = s[1] < cutMs;              // this pause is entirely before the cut
            long edge = before ? s[1] : s[0];           // its edge closest to the cut
            long distance = Math.abs(edge - cutMs);
            boolean outward = isStart == before;        // before a start, or after an end
            long limit = outward ? outwardMs : inwardMs;
            if (distance <= limit && distance < bestDistance) {
                best = edge;
                bestDistance = distance;
            }
        }
        return best;
    }

    public static boolean inPause(long cutMs, List<long[]> silences) {
        for (long[] s : silences) {
            if (cutMs >= s[0] && cutMs <= s[1]) return true;
        }
        return false;
    }
}
