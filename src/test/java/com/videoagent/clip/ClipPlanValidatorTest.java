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
        assertThat(r.problems()).singleElement().asString().contains("12.0 秒").contains("10 秒")
                .contains("至少 2.0 秒").contains("S0001-S0004 12.0秒");
        // 11 s is still inside the 10% margin
        var ok = ClipPlanValidator.validate(new ClipDraft(List.of(new PieceDraft("S0001", "S0003", ""))),
                segments(), 10_000, 10);
        assertThat(ok.problems()).isEmpty();
    }

    @Test
    void piecesGrowToWholeSentences() {
        // S0002 ends with "，" (a question whose answer is S0003); S0005 ends with "，" too.
        List<TranscriptSegment> segs = List.of(
                new TranscriptSegment(1L, 1, 0, 3000, "开场。"),
                new TranscriptSegment(1L, 2, 3000, 6000, "如果删除缓存失败怎么办，"),
                new TranscriptSegment(1L, 3, 6000, 9000, "可以延迟双删。"),
                new TranscriptSegment(1L, 4, 9000, 12000, "就是更新数据库之后，"),
                new TranscriptSegment(1L, 5, 12000, 15000, "先删一次缓存，"),
                new TranscriptSegment(1L, 6, 15000, 18000, "过一会再删一次。"));
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(
                new PieceDraft("S0002", "S0002", "问题"),
                new PieceDraft("S0005", "S0005", "做法"))), segs, 60_000, 10);
        // S0002 → S0002-S0003 (answer added); S0005 → S0004-S0006 (start and end grown); they touch → merged
        assertThat(r.pieces()).singleElement().satisfies(p -> {
            assertThat(p.fromKey()).isEqualTo("S0002");
            assertThat(p.toKey()).isEqualTo("S0006");
        });
        assertThat(ClipPlanValidator.endsMidSentence("没有标点的字幕")).isFalse();
    }

    @Test
    void lineLabelCopiedIntoFromIsSplit() {
        // Real case: the model wrote from = "S0005-S0007", to = "S0005-S0007".
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(new PieceDraft("S0005-S0007", "S0005-S0007", ""))),
                segments(), 60_000, 10);
        assertThat(r.problems()).isEmpty();
        assertThat(r.pieces().get(0).fromKey()).isEqualTo("S0005");
        assertThat(r.pieces().get(0).toKey()).isEqualTo("S0007");
    }

    @Test
    void fitToLimitKeepsTheLongestSubsetUnderTheLimit() {
        // Real case: units of 32.5 s, 42.2 s, 12 s, 12 s, target 60 s → 32.5 + 12 + 12 = 56.5 s
        List<ClipPlanValidator.Piece> pieces = List.of(
                new ClipPlanValidator.Piece("S0002", "S0004", 0, 32_500, ""),
                new ClipPlanValidator.Piece("S0005", "S0007", 40_000, 82_200, ""),
                new ClipPlanValidator.Piece("S0008", "S0008", 90_000, 102_000, ""),
                new ClipPlanValidator.Piece("S0009", "S0009", 102_000, 114_000, ""));
        assertThat(ClipPlanValidator.fitToLimit(pieces, 60_000)).extracting(ClipPlanValidator.Piece::fromKey)
                .containsExactly("S0002", "S0008", "S0009");
        assertThat(ClipPlanValidator.fitToLimit(pieces, 10_000)).isEmpty();
    }

    @Test
    void emptyPlanIsAProblem() {
        assertThat(ClipPlanValidator.validate(new ClipDraft(null), segments(), 10_000, 10).problems())
                .containsExactly("没有任何有效片段");
    }
}
