package com.videoagent.clip;

import static org.assertj.core.api.Assertions.assertThat;

import com.videoagent.analysis.AnalysisDto.OffTopicDto;
import com.videoagent.analysis.Claim;
import com.videoagent.analysis.EvidenceRange;
import com.videoagent.clip.ClipDto.PieceDto;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClipProcessorTest {

    @Test
    void snapPiecesMovesCutsIntoPausesAndCountsClipTime() {
        List<ClipPlanValidator.Piece> pieces = List.of(
                new ClipPlanValidator.Piece("S0002", "S0003", 3000, 9000, "a"),
                new ClipPlanValidator.Piece("S0005", "S0005", 12_000, 15_000, "b"));
        List<long[]> silences = List.of(new long[] {2600, 2800}, new long[] {9100, 9300});
        List<PieceDto> out = ClipProcessor.snapPieces(pieces, silences, 500, 500, 14_000);
        assertThat(out).hasSize(2);
        assertThat(out.get(0).cutStartMs()).isEqualTo(2800);  // moved back into the pause
        assertThat(out.get(0).cutEndMs()).isEqualTo(9100);    // moved forward into the pause
        assertThat(out.get(1).cutEndMs()).isEqualTo(14_000);  // clamped to the video length
        assertThat(out.get(1).clipStartMs()).isEqualTo(6300); // after the first piece (9100 - 2800)
        assertThat(out.get(0).startInPause()).isTrue();
        assertThat(out.get(1).startInPause()).isFalse();      // no pause near 12 s → flagged on the page
    }

    @Test
    void snapPiecesNeverOverlapsAndDropsBlips() {
        List<ClipPlanValidator.Piece> pieces = List.of(
                new ClipPlanValidator.Piece("S0001", "S0001", 0, 3000, ""),
                new ClipPlanValidator.Piece("S0002", "S0002", 3100, 3300, ""));
        // The second piece snaps to 3100–3200 (its end moves into the pause): 100 ms is a blip, dropped.
        List<PieceDto> out = ClipProcessor.snapPieces(pieces, List.of(new long[] {2900, 3200}), 500, 500, 60_000);
        assertThat(out).hasSize(1);
        assertThat(out.get(0).cutEndMs()).isEqualTo(3000);
    }

    @Test
    void inwardSnapTakesAtMostAQuarterOfThePiece() {
        // Real case: a 2.46 s line with pauses 0.5 s in from the start and 1.3 s in from the end shrank to 0.61 s.
        List<ClipPlanValidator.Piece> pieces = List.of(new ClipPlanValidator.Piece("S0024", "S0024", 10_000, 12_460, ""));
        List<long[]> silences = List.of(new long[] {10_500, 10_600}, new long[] {11_160, 11_200});
        List<PieceDto> out = ClipProcessor.snapPieces(pieces, silences, 300, 1500, 60_000);
        assertThat(out).hasSize(1);
        assertThat(out.get(0).cutStartMs()).isEqualTo(10_500);   // 0.5 s in, within the 615 ms cap (2460 / 4)
        assertThat(out.get(0).cutEndMs()).isEqualTo(12_460);     // 1.26 s in > cap → keep the ASR time; 1.96 s kept, not 0.61 s
    }

    @Test
    void promptHasDurationsClaimsAndOffTopic() {
        Claim claim = new Claim(1L, 1L, 1, "缓存要先删再写", "只在单机时", List.of(
                new EvidenceRange("S0007", "S0008", 18_000, 24_000, ""),
                new EvidenceRange("S0007", "S0007", 18_000, 21_000, "", "V1")));
        String p = ClipProcessor.buildPrompt("讲缓存", ClipPlanValidatorTest.segments(), List.of(claim),
                List.of(new OffTopicDto("S0001", "S0001", 0, 3000, "片头", "打招呼")), 60_000, "只留结论");
        assertThat(p).contains("不超过 60 秒").contains("用户要求：只留结论")
                .contains("1. 缓存要先删再写（限定：只在单机时） [S0007-S0008]")
                .contains("S0001 片头 打招呼")
                .contains("S0002 [00:03 3.0s] 句子2");
    }

    @Test
    void promptShowsWholeSentenceUnitsWithTheirLength() {
        List<com.videoagent.transcript.TranscriptSegment> segs = List.of(
                new com.videoagent.transcript.TranscriptSegment(1L, 1, 0, 3000, "如果删除缓存失败怎么办，"),
                new com.videoagent.transcript.TranscriptSegment(1L, 2, 3000, 7500, "可以延迟双删。"),
                new com.videoagent.transcript.TranscriptSegment(1L, 3, 7500, 9000, "好。"));
        String p = ClipProcessor.buildPrompt("t", segs, List.of(), List.of(), 60_000, "");
        assertThat(p).contains("S0001-S0002 [00:00 7.5s] 如果删除缓存失败怎么办，可以延迟双删。\n")
                .contains("S0003 [00:07 1.5s] 好。");
    }
}
