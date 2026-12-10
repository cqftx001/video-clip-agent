package com.videoagent.clip;

import static org.assertj.core.api.Assertions.assertThat;

import com.videoagent.clip.ClipDraft.PieceDraft;
import com.videoagent.transcript.TranscriptSegment;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClipPlanValidatorTest {

    /** 10 sentences of 3 s each: S0001 = 0–3 s, S0002 = 3–6 s … */
    static List<TranscriptSegment> segments() {
        return java.util.stream.IntStream.rangeClosed(1, 10)
                .mapToObj(i -> new TranscriptSegment(1L, i, (i - 1) * 3000L, i * 3000L, "句子" + i)).toList();
    }

    @Test
    void resolvesIdsToTimesAndKeepsVideoOrder() {
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(
                new PieceDraft("S0007", "S0008", "结论"),
                new PieceDraft("s2", "", "开场"))), segments(), 20_000, 10);
        assertThat(r.problems()).isEmpty();
        assertThat(r.pieces()).extracting(ClipPlanValidator.Piece::fromKey).containsExactly("S0002", "S0007");
        assertThat(r.pieces().get(0).startMs()).isEqualTo(3000);
        assertThat(r.pieces().get(0).endMs()).isEqualTo(6000);
        assertThat(r.totalMs()).isEqualTo(9000);
    }

    @Test
    void dropsUnknownIdsAndSwapsReversedRanges() {
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(
                new PieceDraft("S0005", "S0004", "倒着写"),
                new PieceDraft("S0099", "S0100", "编的"))), segments(), 20_000, 10);
        assertThat(r.pieces()).hasSize(1);
        assertThat(r.pieces().get(0).fromKey()).isEqualTo("S0004");
        assertThat(r.pieces().get(0).toKey()).isEqualTo("S0005");
        assertThat(r.problems()).singleElement().asString().contains("S0099");
    }

    @Test
    void mergesOverlappingAndTouchingPieces() {
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(
                new PieceDraft("S0001", "S0003", "开场"),
                new PieceDraft("S0003", "S0004", "例子"),
                new PieceDraft("S0005", "S0005", "例子"))), segments(), 20_000, 10);
        assertThat(r.pieces()).singleElement().satisfies(p -> {
            assertThat(p.fromKey()).isEqualTo("S0001");
            assertThat(p.toKey()).isEqualTo("S0005");
            assertThat(p.reason()).isEqualTo("开场；例子");
        });
        assertThat(r.totalMs()).isEqualTo(15_000);
    }

    @Test
    void reportsPlanOverTarget() {
        // 4 sentences = 12 s; target 10 s + 10% = 11 s → too long
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(new PieceDraft("S0001", "S0004", ""))),
                segments(), 10_000, 10);
        assertThat(r.problems()).singleElement().asString().contains("12.0 秒").contains("10 秒");
        // 11 s is still inside the 10% margin
        var ok = ClipPlanValidator.validate(new ClipDraft(List.of(new PieceDraft("S0001", "S0003", ""))),
                segments(), 10_000, 10);
        assertThat(ok.problems()).isEmpty();
    }

    @Test
    void emptyPlanIsAProblem() {
        assertThat(ClipPlanValidator.validate(new ClipDraft(null), segments(), 10_000, 10).problems())
                .containsExactly("没有任何有效片段");
    }
}
