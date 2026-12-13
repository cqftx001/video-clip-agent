package com.videoagent.library;

import static org.assertj.core.api.Assertions.assertThat;

import com.videoagent.library.SplitDraft.Part;
import com.videoagent.transcript.TranscriptSegment;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChunkBuilderTest {

    /** Ten sentences of 10 s each. */
    private final List<TranscriptSegment> segments = segments(10);

    private static List<TranscriptSegment> segments(int n) {
        List<TranscriptSegment> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) out.add(new TranscriptSegment(1L, i, (i - 1) * 10_000L, i * 10_000L, "第" + i + "句。"));
        return out;
    }

    private static String ranges(ChunkBuilder.Result r) {
        return String.join(" ", r.chunks().stream().map(c -> c.fromKey() + "-" + c.toKey() + c.kind()).toList());
    }

    @Test
    void aCleanSplitIsKeptAndNoiseIsNotSearchable() {
        var r = ChunkBuilder.build(List.of(new Part("S0001", "S0001", "片头", "打招呼"),
                new Part("S0002", "S0010", "正文", "讲寄生虫")), segments);
        assertThat(ranges(r)).isEqualTo("S0001-S0001片头 S0002-S0010正文");
        assertThat(r.problems()).isEmpty();
        assertThat(r.chunks()).extracting(Chunk::searchable).containsExactly(false, true);
        assertThat(r.chunks().get(1).startMs()).isEqualTo(10_000);
        assertThat(r.chunks().get(1).text()).startsWith("第2句。第3句。");
    }

    @Test
    void everySentenceIsCoveredOnceWhateverTheModelReturns() {
        var r = ChunkBuilder.build(List.of(new Part("S0002", "S0004", "正文", "a"), new Part("S0003", "S0006", "没见过的类型", "b"),
                new Part("S0005", "S0005", "正文", "inside b"), new Part("S0007", "S0099", "正文", "made up"),
                new Part("S0008", "S0009", null, null)), segments);
        assertThat(ranges(r)).isEqualTo(
                "S0001-S0001正文 S0002-S0004正文 S0005-S0006正文 S0007-S0007正文 S0008-S0009正文 S0010-S0010正文");
        assertThat(r.problems()).hasSize(5);
    }

    @Test
    void aLongTopicIsCutAtSentenceEndsAndKeepsItsSummary() {
        var r = ChunkBuilder.build(List.of(new Part("S0001", "S0020", "正文", "长话题")), segments(20));
        assertThat(ranges(r)).isEqualTo("S0001-S0009正文 S0010-S0018正文 S0019-S0020正文");
        assertThat(r.chunks()).extracting(Chunk::summary).containsOnly("长话题");
        assertThat(r.chunks()).allMatch(c -> c.endMs() - c.startMs() <= ChunkBuilder.MAX_CHUNK_MS);
    }

    @Test
    void aLongTranscriptBecomesSeveralPrompts() {
        List<String> prompts = ChunkBuilder.prompts("标题", segments, 80);
        assertThat(prompts.size()).isGreaterThan(1);
        assertThat(prompts).allMatch(p -> p.startsWith("视频标题：标题"));
        assertThat(String.join("", prompts)).contains("S0001 [10.0s] 第1句。").contains("S0010 [10.0s] 第10句。");
    }
}
