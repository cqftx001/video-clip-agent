package com.videoagent.transcript;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SentenceSplitterTest {

    @Test
    void wordsCutByAsrAreJoinedAndSplitAtSentenceEnds() {
        // Like the real whisper output: "高并" | "发", and two sentences in the second segment.
        List<RawSegment> asr = List.of(
                new RawSegment(0, 4000, "先删缓存,在高并"),          // 8 chars → 0.5 s each
                new RawSegment(4000, 8000, "发下会有问题。第二种方案"),  // 12 chars → 0.333 s each
                new RawSegment(8000, 10000, "更好。"));
        List<RawSegment> out = SentenceSplitter.resegment(asr);

        assertThat(out).extracting(RawSegment::text).containsExactly("先删缓存，在高并发下会有问题。", "第二种方案更好。");
        assertThat(out.get(0).startMs()).isEqualTo(0);
        assertThat(out.get(0).endMs()).isEqualTo(6333);   // "。" is the 7th char of segment 2: 4000 + 7 × 333
        assertThat(out.get(1).startMs()).isEqualTo(6333);
        assertThat(out.get(1).endMs()).isEqualTo(10000);
    }

    @Test
    void lonePunctuationIsDroppedAndLongSentencesAreCutAtACommaS() {
        String longPart = "这是一个很长很长的句子".repeat(6);   // 66 chars, no sentence end
        List<RawSegment> out = SentenceSplitter.resegment(List.of(
                new RawSegment(0, 6600, longPart + "，后半句。"),
                new RawSegment(6600, 7000, "。")));

        assertThat(out).extracting(RawSegment::text).containsExactly(longPart + "，", "后半句。");
    }

    @Test
    void fullWidthPunctuationButNumbersStayIntact() {
        assertThat(SentenceSplitter.toFullWidth("QPS 从 1,000 到 3.5k, 是吗? 12:30 开始:好!"))
                .isEqualTo("QPS 从 1,000 到 3.5k， 是吗？ 12:30 开始：好！");
    }

    @Test
    void englishWordsAcrossSegmentsKeepASpace() {
        List<RawSegment> out = SentenceSplitter.resegment(List.of(
                new RawSegment(0, 1000, "用 Redis"), new RawSegment(1000, 2000, "cluster 做分片。")));
        assertThat(out.get(0).text()).isEqualTo("用 Redis cluster 做分片。");
    }

    @Test
    void aLonePeriodSegmentStillEndsTheSentenceBeforeIt() {
        // Real whisper.cpp output: the "。" came back as its own tiny segment.
        List<RawSegment> out = SentenceSplitter.resegment(List.of(
                new RawSegment(0, 2000, "直接读数据库就好"),
                new RawSegment(2000, 2100, "。"),
                new RawSegment(2100, 4000, "今天就讲到这里。")));
        assertThat(out).extracting(RawSegment::text).containsExactly("直接读数据库就好。", "今天就讲到这里。");
    }

    @Test
    void aSpaceBetweenChineseClausesBecomesACommaButNotNextToEnglish() {
        assertThat(SentenceSplitter.toFullWidth("大家好 今天聊缓存 用 Redis 做")).isEqualTo("大家好，今天聊缓存，用 Redis 做");
    }
}
