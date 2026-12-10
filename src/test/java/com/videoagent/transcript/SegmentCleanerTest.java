package com.videoagent.transcript;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SegmentCleanerTest {

    @Test
    void sortsDropsInvalidAndClampsToDuration() {
        List<RawSegment> raw = List.of(
                new RawSegment(5000, 7000, " b "),
                new RawSegment(1000, 2000, "a"),
                new RawSegment(3000, 3000, "zero length"),
                new RawSegment(4000, 4500, "   "),
                new RawSegment(4600, 4800, "。"),
                new RawSegment(9000, 12000, "runs past the end"),
                new RawSegment(15000, 16000, "starts after the end"));
        assertThat(SegmentCleaner.clean(raw, 10_000L)).containsExactly(
                new RawSegment(1000, 2000, "a"),
                new RawSegment(5000, 7000, "b"),
                new RawSegment(9000, 10000, "runs past the end"));
    }

    @Test
    void unknownDurationKeepsTimes() {
        assertThat(SegmentCleaner.clean(List.of(new RawSegment(0, 99_000, "x")), null))
                .containsExactly(new RawSegment(0, 99_000, "x"));
    }
}
