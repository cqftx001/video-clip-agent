package com.videoagent.clip;

import static org.assertj.core.api.Assertions.assertThat;

import com.videoagent.clip.ClipDraft.Pick;
import com.videoagent.transcript.TranscriptSegment;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClipPlanValidatorTest {

    /** 10 sentences of 3 s each: S0001 = 0–3 s, S0002 = 3–6 s … (no punctuation → each is its own line) */
    static List<TranscriptSegment> segments() {
        return java.util.stream.IntStream.rangeClosed(1, 10)
                .mapToObj(i -> new TranscriptSegment(1L, i, (i - 1) * 3000L, i * 3000L, "句子" + i)).toList();
    }

    @Test
    void picksHighestScoresThatFitAndKeepsVideoOrder() {
        // target 9 s = 3 lines. Scores: S0007=3, S0002=2, S0004=2, S0009=1 → keep S0002, S0004, S0007.
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(
                new Pick("S0007", 3, "结论"), new Pick("s2", 2, "原因"),
                new Pick("S0009", 1, "补充"), new Pick("S0004", 2, "例子"))), segments(), 9_000);
        assertThat(r.problems()).isEmpty();
        assertThat(r.pieces()).extracting(ClipPlanValidator.Piece::fromKey).containsExactly("S0002", "S0004", "S0007");
        assertThat(r.totalMs()).isEqualTo(9000);
    }

    @Test
    void neighbouringLinesBecomeOnePiece() {
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(
                new Pick("S0003", 3, "开场"), new Pick("S0004", 2, "例子"), new Pick("S0005", 2, "例子"))),
                segments(), 9_000);
        assertThat(r.pieces()).singleElement().satisfies(p -> {
            assertThat(p.fromKey()).isEqualTo("S0003");
            assertThat(p.toKey()).isEqualTo("S0005");
            assertThat(p.reason()).isEqualTo("[3] 开场；[2] 例子");
        });
    }

    @Test
    void unknownIdsAreReportedAndSkipped() {
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(
                new Pick("S0099", 3, "编的"), new Pick("S0001", 2, ""))), segments(), 60_000);
        assertThat(r.pieces()).hasSize(1);
        assertThat(r.problems()).anySatisfy(p -> assertThat(p).contains("S0099"));
    }

    /**
     * Real case (video 39, target 60 s): lines of 32.5, 30, 12, 12.5 s. Before, the model chose 32.5 + 42.2
     * and the program could only keep one of them (42.2 s). Scoring the lines and letting the knapsack pick
     * gives 32.5 + 12 + 12.5 = 57 s.
     */
    @Test
    void realCaseFillsTheTargetWithTheBestLines() {
        List<TranscriptSegment> segs = List.of(
                new TranscriptSegment(1L, 1, 0, 32_500, "先更新缓存和先删缓存都有问题。"),
                new TranscriptSegment(1L, 2, 32_500, 62_500, "业界更常用第三种，如果删除缓存失败怎么办，可以放进消息队列。"),
                new TranscriptSegment(1L, 3, 62_500, 74_500, "还有延迟双删。"),
                new TranscriptSegment(1L, 4, 74_500, 87_000, "最后设置过期时间兜底。"));
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(
                new Pick("S0001", 3, "对比"), new Pick("S0002", 2, "方案"),
                new Pick("S0003", 3, "延迟双删"), new Pick("S0004", 3, "兜底"))), segs, 60_000);
        assertThat(r.totalMs()).isEqualTo(57_000);
        assertThat(r.problems()).isEmpty();
    }

    /** Real case 2: a 30 s core conclusion scored 3 must beat two short lines scored 2 (target 40 s). */
    @Test
    void oneLongCoreLineBeatsTwoShortSideLines() {
        List<TranscriptSegment> segs = List.of(
                new TranscriptSegment(1L, 1, 0, 11_000, "第一种方案。"),
                new TranscriptSegment(1L, 2, 11_000, 26_000, "第二种方案。"),
                new TranscriptSegment(1L, 3, 26_000, 56_000, "第三种方案才是推荐做法。"));
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(
                new Pick("S0001", 2, ""), new Pick("S0002", 2, ""), new Pick("S0003", 3, "核心结论"))), segs, 40_000);
        assertThat(r.pieces()).extracting(ClipPlanValidator.Piece::fromKey).contains("S0003");
    }

    @Test
    void linesGroupWholeSentencesAndLabelsAreAccepted() {
        // S0002 ends with "，" (a question; the answer is S0003) → one line "S0002-S0003".
        List<TranscriptSegment> segs = List.of(
                new TranscriptSegment(1L, 1, 0, 3000, "开场。"),
                new TranscriptSegment(1L, 2, 3000, 6000, "如果删除缓存失败怎么办，"),
                new TranscriptSegment(1L, 3, 6000, 9000, "可以延迟双删。"));
        assertThat(ClipPlanValidator.units(segs)).hasSize(2);
        // The model copies the label, or names only the second segment of the line: both keep the whole line.
        for (String label : List.of("S0002-S0003", "S0003")) {
            var r = ClipPlanValidator.validate(new ClipDraft(List.of(new Pick(label, 3, ""))), segs, 6_000);
            assertThat(r.pieces()).singleElement().satisfies(p -> {
                assertThat(p.fromKey()).isEqualTo("S0002");
                assertThat(p.toKey()).isEqualTo("S0003");
            });
        }
        assertThat(ClipPlanValidator.endsMidSentence("没有标点的字幕")).isFalse();
    }

    @Test
    void claimEvidenceIsAlwaysScoredThreeAndOffTopicIsNeverKept() {
        // The model scored S0005 only 1, but a claim cites it → 3. S0001-S0002 are an intro → never kept.
        // Target 6 s = 2 lines: S0005 (claim) + S0007 (model 3). Unscored S0003 etc. only get 1.
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(new Pick("S0005", 1, ""), new Pick("S0007", 3, "结论"))),
                segments(), 6_000, java.util.Set.of("S0005"), java.util.Set.of("S0001", "S0002"));
        assertThat(r.pieces()).extracting(ClipPlanValidator.Piece::fromKey).containsExactly("S0005", "S0007");
        assertThat(r.pieces().get(0).reason()).startsWith("[3] 观点证据");
    }

    /** Real case: "这些话" (0.7 s) inside an evidence range got the floor and chopped a 30 s clip into crumbs. */
    @Test
    void shortFragmentsDoNotGetTheClaimFloor() {
        List<TranscriptSegment> segs = List.of(
                new TranscriptSegment(1L, 1, 0, 700, "这些话。"),
                new TranscriptSegment(1L, 2, 700, 4700, "二十八岁不算老。"),
                new TranscriptSegment(1L, 3, 4700, 8700, "但也不新鲜了。"));
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(new Pick("S0003", 1, ""))), segs, 8_000,
                java.util.Set.of("S0001", "S0002"), java.util.Set.of());
        assertThat(r.pieces()).extracting(ClipPlanValidator.Piece::fromKey).containsExactly("S0002");
        assertThat(r.pieces().get(0).toKey()).isEqualTo("S0003");
    }

    @Test
    void unscoredLinesFillLeftoverTime() {
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(new Pick("S0001", 3, ""))), segments(), 9_000);
        assertThat(r.totalMs()).isEqualTo(9_000);
        assertThat(r.pieces().get(r.pieces().size() - 1).reason()).contains("[1] 补足时长");
    }

    @Test
    void warnsWhenTheClipUsesLittleOfTheTarget() {
        java.util.Set<String> off = new java.util.HashSet<>();
        for (int i = 2; i <= 10; i++) off.add(String.format("S%04d", i));
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(new Pick("S0001", 3, ""))), segments(), 10_000,
                java.util.Set.of(), off);
        assertThat(r.problems()).singleElement().asString().contains("30%");
    }

    @Test
    void sentenceStartingWithAConnectorStaysWithThePreviousOne() {
        // Real case: "这个方案的问题是…" was kept without the sentence that named the plan.
        List<TranscriptSegment> segs = List.of(
                new TranscriptSegment(1L, 1, 0, 3000, "先看最简单的方案，先更新缓存再更新数据库。"),
                new TranscriptSegment(1L, 2, 3000, 6000, "这个方案的问题是会有脏数据。"),
                new TranscriptSegment(1L, 3, 6000, 9000, "第二种方案。"));
        assertThat(ClipPlanValidator.units(segs)).hasSize(2);
        var r = ClipPlanValidator.validate(new ClipDraft(List.of(new Pick("S0002", 3, ""))), segs, 6_000);
        assertThat(r.pieces()).singleElement().satisfies(p -> {
            assertThat(p.fromKey()).isEqualTo("S0001");
            assertThat(p.toKey()).isEqualTo("S0002");
        });
    }

    @Test
    void emptyOrTooLongIsAProblem() {
        assertThat(ClipPlanValidator.validate(new ClipDraft(null), segments(), 10_000).problems())
                .containsExactly("模型没有给任何句子打分");
        assertThat(ClipPlanValidator.validate(new ClipDraft(List.of(new Pick("S0001", 3, ""))), segments(), 2_000)
                .problems()).containsExactly("打了分的句子每一句都比目标时长还长");
        assertThat(ClipPlanValidator.validate(new ClipDraft(null), segments(), 10_000).pieces()).isEmpty();
    }
}
