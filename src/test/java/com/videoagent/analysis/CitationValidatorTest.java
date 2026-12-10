package com.videoagent.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import com.videoagent.analysis.AnalysisDraft.OffTopicDraft;
import com.videoagent.analysis.AnalysisDraft.ClaimDraft;
import com.videoagent.analysis.AnalysisDraft.EvidenceDraft;
import com.videoagent.transcript.TranscriptSegment;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CitationValidatorTest {

    /** 20 segments of 5 s each: S0001 = 0–5 s, S0020 = 95–100 s. */
    private static List<TranscriptSegment> segments() {
        List<TranscriptSegment> list = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            list.add(new TranscriptSegment(1L, i, (i - 1) * 5000L, i * 5000L, "句子" + i));
        }
        return list;
    }

    private static CitationValidator.Result run(Long durationMs, ClaimDraft... claims) {
        AnalysisDraft draft = new AnalysisDraft("一句话", "", List.of(claims), List.of());
        return new CitationValidator(segments(), durationMs, 8).validate(draft);
    }

    @Test
    void validRangeIsResolvedToMilliseconds() {
        var r = run(100_000L, new ClaimDraft("观点", "前提", List.of(new EvidenceDraft("S0003", "S0005", "实验前提"))));

        assertThat(r.claims()).hasSize(1);
        var e = r.claims().get(0).evidence().get(0);
        assertThat(e.fromKey()).isEqualTo("S0003");
        assertThat(e.toKey()).isEqualTo("S0005");
        assertThat(e.startMs()).isEqualTo(10_000);
        assertThat(e.endMs()).isEqualTo(25_000);
        assertThat(e.note()).isEqualTo("实验前提");
        assertThat(r.citationsTotal()).isEqualTo(1);
        assertThat(r.citationsValid()).isEqualTo(1);
    }

    @Test
    void emptyToMeansSingleSegmentAndLooseIdsAreNormalized() {
        var r = run(null, new ClaimDraft("观点", "", List.of(
                new EvidenceDraft("s7", null, ""),
                new EvidenceDraft(" S0009 ", "", ""))));

        var ev = r.claims().get(0).evidence();
        assertThat(ev).extracting(CitationValidator.Evidence::fromKey).containsExactly("S0007", "S0009");
        assertThat(ev.get(0).toKey()).isEqualTo("S0007");
        assertThat(ev.get(0).startMs()).isEqualTo(30_000);
        assertThat(ev.get(0).endMs()).isEqualTo(35_000);
    }

    @Test
    void unknownIdIsRejectedButOtherEvidenceKept() {
        var r = run(100_000L, new ClaimDraft("观点", "", List.of(
                new EvidenceDraft("S0099", "S0099", "编的"),
                new EvidenceDraft("00:35", "", "写成了时间"),
                new EvidenceDraft("S0002", "S0002", "真的"))));

        assertThat(r.claims().get(0).evidence()).hasSize(1);
        assertThat(r.citationsTotal()).isEqualTo(3);
        assertThat(r.citationsValid()).isEqualTo(1);
        assertThat(r.rejected()).hasSize(2).allMatch(s -> s.contains("unknown segment ID"));
    }

    @Test
    void claimWithoutAnyValidEvidenceIsDropped() {
        var r = run(100_000L,
                new ClaimDraft("没有出处的观点", "", List.of(new EvidenceDraft("S0500", "", ""))),
                new ClaimDraft("没有证据", "", null),
                new ClaimDraft("有出处的观点", "", List.of(new EvidenceDraft("S0001", "", ""))));

        assertThat(r.claims()).extracting(CitationValidator.ValidClaim::text).containsExactly("有出处的观点");
        assertThat(r.droppedClaims()).isEqualTo(2);
    }

    @Test
    void backwardsRangeIsSwappedAndTooLongRangeRejected() {
        var r = run(100_000L, new ClaimDraft("观点", "", List.of(
                new EvidenceDraft("S0006", "S0004", "倒着写"),
                new EvidenceDraft("S0001", "S0012", "太长"))));

        var ev = r.claims().get(0).evidence();
        assertThat(ev).hasSize(1);
        assertThat(ev.get(0).fromKey()).isEqualTo("S0004");
        assertThat(ev.get(0).toKey()).isEqualTo("S0006");
        assertThat(r.rejected()).containsExactly("S0001-S0012: range longer than 8 segments");
    }

    @Test
    void rangeEndingAfterTheVideoIsRejected() {
        // Pretend ffprobe says the video is only 60 s: S0013 (60–65 s) is past the end.
        var r = run(60_000L, new ClaimDraft("观点", "", List.of(
                new EvidenceDraft("S0012", "", ""),
                new EvidenceDraft("S0013", "", ""))));

        assertThat(r.claims().get(0).evidence()).hasSize(1);
        assertThat(r.rejected()).containsExactly("S0013: ends after the video");
    }

    @Test
    void summaryKeepsOnlyValidInlineCitations() {
        AnalysisDraft draft = new AnalysisDraft("一句话", "成本下降一半[S0003]，原因是缓存[S0999]。见[S12]。",
                List.of(new ClaimDraft("观点", "", List.of(new EvidenceDraft("S0001", "", "")))), List.of());

        var r = new CitationValidator(segments(), 100_000L, 8).validate(draft);

        assertThat(r.summary()).isEqualTo("成本下降一半[S0003]，原因是缓存。见[S0012]。");
        assertThat(r.citationsTotal()).isEqualTo(4);
        assertThat(r.citationsValid()).isEqualTo(3);
    }

    @Test
    void offTopicRangesMayBeLongButMustExist() {
        AnalysisDraft draft = new AnalysisDraft("一句话", "",
                List.of(new ClaimDraft("观点", "", List.of(new EvidenceDraft("S0013", "", "")))),
                List.of(new OffTopicDraft("S0012", "S0001", "片头", "背景音乐"),   // 12 segments, reversed: still fine
                        new OffTopicDraft("S0404", "", "广告", "不存在")));

        var r = new CitationValidator(segments(), 100_000L, 8).validate(draft);

        assertThat(r.offTopic()).hasSize(1);
        assertThat(r.offTopic().get(0).range().fromKey()).isEqualTo("S0001");
        assertThat(r.offTopic().get(0).range().endMs()).isEqualTo(60_000);
        assertThat(r.offTopic().get(0).kind()).isEqualTo("片头");
        assertThat(r.citationsTotal()).isEqualTo(1);
    }

    @Test
    void normalizeAcceptsOnlySegmentIds() {
        assertThat(CitationValidator.normalize("S0001")).isEqualTo("S0001");
        assertThat(CitationValidator.normalize("s12")).isEqualTo("S0012");
        assertThat(CitationValidator.normalize("12")).isEqualTo("S0012");
        assertThat(CitationValidator.normalize("00:12")).isNull();
        assertThat(CitationValidator.normalize("")).isNull();
        assertThat(CitationValidator.normalize(null)).isNull();
    }

    // ---------- M3: frame observations ----------

    private static VideoTools.Observation obs(String key, boolean ok) {
        return new VideoTools.Observation(key, "S0007", "S0008", 30_000, 40_000, List.of(35_000L), "图上写了什么",
                ok ? "图上写着 38%" : "看画面失败：timeout", ok);
    }

    @Test
    void visualCitationMustBeAnObservationOfThisRun() {
        var observations = java.util.Map.of("V1", obs("V1", true), "V2", obs("V2", false));
        AnalysisDraft draft = new AnalysisDraft("一句话", "正文[V1]里不留画面编号[S0001]", List.of(
                new ClaimDraft("准确率 38%", "", List.of(new EvidenceDraft("S0007", "S0007", "讲者提到")),
                        List.of("v1", "V2", "V9"))), List.of());

        var r = new CitationValidator(segments(), 100_000L, 8, observations).validate(draft);

        var evidence = r.claims().get(0).evidence();
        assertThat(evidence).hasSize(2);
        assertThat(evidence.get(1).visualKey()).isEqualTo("V1");
        assertThat(evidence.get(1).startMs()).isEqualTo(30_000);
        assertThat(evidence.get(1).note()).isEqualTo("画面");
        assertThat(r.rejected()).anyMatch(x -> x.startsWith("V2: frame observation failed"))
                .anyMatch(x -> x.startsWith("V9: unknown frame observation"));
        assertThat(r.summary()).isEqualTo("正文里不留画面编号[S0001]");
    }

    @Test
    void baselineIgnoresTheVisualField() {
        var r = run(100_000L, new ClaimDraft("观点", "", List.of(new EvidenceDraft("S0001", "S0001", "")), List.of("V1")));

        assertThat(r.claims().get(0).evidence()).hasSize(1);
        assertThat(r.citationsTotal()).isEqualTo(1);
        assertThat(r.rejected()).isEmpty();
    }
}
