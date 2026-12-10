package com.videoagent.clip;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CutSnapperTest {

    private final List<long[]> silences = List.of(new long[] {1000, 1400}, new long[] {5000, 5200});

    @Test
    void cutInsideAPauseStays() {
        assertThat(CutSnapper.snap(1200, silences, 500)).isEqualTo(1200);
    }

    @Test
    void cutMovesToNearestPauseEdgeWithinWindow() {
        assertThat(CutSnapper.snap(1700, silences, 500)).isEqualTo(1400);
        assertThat(CutSnapper.snap(4600, silences, 500)).isEqualTo(5000);
    }

    @Test
    void cutFarFromAnyPauseStays() {
        assertThat(CutSnapper.snap(3000, silences, 500)).isEqualTo(3000);
        assertThat(CutSnapper.snap(3000, List.of(), 500)).isEqualTo(3000);
    }
}
