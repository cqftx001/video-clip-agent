package com.videoagent.clip;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Times in these tests come from the real runs on video 39 (silencedetect -35dB). */
class CutSnapperTest {

    private static long snap(long cut, List<long[]> silences, boolean isStart) {
        return CutSnapper.snap(cut, silences, 300, 1500, isStart);
    }

    @Test
    void cutInsideAPauseStays() {
        assertThat(snap(37_307, List.<long[]>of(new long[] {37_206, 37_438}), true)).isEqualTo(37_307);
        assertThat(CutSnapper.inPause(37_307, List.<long[]>of(new long[] {37_206, 37_438}))).isTrue();
    }

    @Test
    void smallOutwardMoveIsAllowed() {
        // end at 69.818 s, pause starts 6 ms later
        assertThat(snap(69_818, List.<long[]>of(new long[] {69_824, 70_040}), false)).isEqualTo(69_824);
    }

    @Test
    void largeOutwardMoveIsRefused() {
        // start at 56.072 s; moving 1.4 s back to the pause ending at 54.665 pulled in "而且会一直被读到".
        assertThat(snap(56_072, List.<long[]>of(new long[] {54_394, 54_665}), true)).isEqualTo(56_072);
    }

    @Test
    void inwardMoveUpToTheInwardLimit() {
        // start at 96.188 s, the sentence really begins after the pause at 96.80 s
        assertThat(snap(96_188, List.<long[]>of(new long[] {96_800, 97_000}), true)).isEqualTo(96_800);
        // an end 2 s after a pause is too far to pull in
        assertThat(snap(5000, List.<long[]>of(new long[] {2800, 3000}), false)).isEqualTo(5000);
    }

    @Test
    void noPauseKeepsTheTime() {
        assertThat(snap(3000, List.of(), false)).isEqualTo(3000);
        assertThat(CutSnapper.inPause(3000, List.of())).isFalse();
    }
}
