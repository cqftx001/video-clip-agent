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

    @Test
    void knownWhisperHallucinationsAreDropped() {
        // The exact sentence whisper.cpp produced over a 30 s music intro in a real test.
        List<RawSegment> raw = List.of(
                new RawSegment(0, 30_000, "请不吝点赞 订阅 转发 打赏支持明镜与点点栏目"),
                new RawSegment(30_000, 32_000, "大家好，今天我们聊缓存。"),
                new RawSegment(90_000, 92_000, "字幕由 Amara.org 社区提供"));
        assertThat(SegmentCleaner.dropKnownHallucinations(raw)).extracting(RawSegment::text)
                .containsExactly("大家好，今天我们聊缓存。");
    }
}
