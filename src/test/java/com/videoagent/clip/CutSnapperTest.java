package com.videoagent.clip;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CutSnapperTest {

    private final List<long[]> silences = List.of(new long[] {1000, 1400}, new long[] {5000, 5200});

    @Test
    void cutInsideAPauseStays() {
        assertThat(CutSnapper.snap(1200, silences, 1500, true)).isEqualTo(1200);
        assertThat(CutSnapper.inPause(1200, silences)).isTrue();
    }

    @Test
    void endCutPrefersAPauseAfterItEvenIfOneBeforeIsCloser() {
        // Real case: end at 82.26 s, pauses end at 81.46 (0.8 s before) and start at 83.67 (1.41 s after).
        // The words "缓存失败怎么办" were between 82.26 and 83.67, so going outward is right.
        List<long[]> real = List.of(new long[] {81_250, 81_460}, new long[] {83_670, 83_890});
        assertThat(CutSnapper.snap(82_260, real, 1500, false)).isEqualTo(83_670);
    }

    @Test
    void startCutPrefersAPauseBeforeIt() {
        assertThat(CutSnapper.snap(1700, silences, 1500, true)).isEqualTo(1400);
        // nothing before 4600 within 1.5 s except the pause ending at 1400 (3.2 s away) → look inward
        assertThat(CutSnapper.snap(4600, silences, 1500, true)).isEqualTo(5000);
    }

    @Test
    void startCutGoesInwardWhenNothingIsOutward() {
        // Real case: start at 96.188 s, the only pause nearby is 96.80–97.0 → move in, skipping the end of the previous sentence.
        assertThat(CutSnapper.snap(96_188, List.<long[]>of(new long[] {96_800, 97_000}), 1500, true)).isEqualTo(96_800);
    }

    @Test
    void cutFarFromAnyPauseStays() {
        assertThat(CutSnapper.snap(3000, silences, 1500, true)).isEqualTo(3000);
        assertThat(CutSnapper.snap(3000, List.of(), 1500, false)).isEqualTo(3000);
        assertThat(CutSnapper.inPause(3000, silences)).isFalse();
    }
}
