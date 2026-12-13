package com.videoagent.compilation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.videoagent.clip.ClipPlanValidator.Piece;
import com.videoagent.compilation.MaterialPicker.Found;
import com.videoagent.compilation.ScoreDraft.Score;
import com.videoagent.library.ChunkStore.Row;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MaterialPickerTest {

    /** Part 12 = video 1, position 2; every part is 20 s long. */
    private static Row row(int id) {
        int seq = id % 10;
        return new Row((long) id, id / 10L, "v" + id / 10, seq, "S" + seq, "S" + seq, seq * 20_000L, seq * 20_000L + 20_000,
                "正文", "总结" + id, "原文" + id);
    }

    private static Score score(long id, int score, Long sameAs) {
        return new Score(id, "理由", score, sameAs);
    }

    @Test
    void keepsOnlyShownPartsThatFitTheTopicBestFirst() {
        List<Found> found = MaterialPicker.relevant(List.of(row(11), row(12), row(21), row(22)), new ScoreDraft(List.of(
                score(11, 1, null),     // only mentions the topic
                score(12, 2, null), score(21, 3, null),
                score(99, 3, null))));  // made up; 22 was not scored at all
        assertThat(found).extracting(Found::id).containsExactly(21L, 12L);
        assertThat(MaterialPicker.relevant(List.of(row(11)), null)).isEmpty();
    }

    @Test
    void aRepetitionIsMarkedWhicheverPartNamesTheOther() {
        // 12 says it repeats 11; 21 (better, so kept first) says it repeats 22; 23 names itself, which means nothing.
        List<Found> found = MaterialPicker.relevant(List.of(row(11), row(12), row(22), row(21), row(23)), new ScoreDraft(List.of(
                score(11, 3, null), score(12, 3, 11L), score(22, 2, null), score(21, 3, 22L), score(23, 2, 23L))));
        assertThat(found).filteredOn(Found::duplicate).extracting(Found::id).containsExactlyInAnyOrder(12L, 22L);
    }

    @Test
    void fillsTheTimeWithTheBestPartsAndNeverWithRepetitions() {
        List<Found> found = MaterialPicker.relevant(List.of(row(11), row(12), row(21)), new ScoreDraft(List.of(
                score(11, 2, null), score(12, 3, null), score(21, 3, 12L))));
        assertThat(MaterialPicker.choose(found, 50_000)).filteredOn(Found::used).extracting(Found::id).containsExactly(12L, 11L);
        assertThat(MaterialPicker.choose(found, 30_000)).filteredOn(Found::used).extracting(Found::id).containsExactly(12L);
        assertThat(MaterialPicker.choose(found, 10_000)).noneMatch(Found::used);
    }

    @Test
    void playsVideoByVideoInTimeOrderAndJoinsNeighbours() {
        // Best first: 22, then 13, 11, 12 of video 1 → video 2 plays first; 11 + 12 + 13 are one piece.
        List<Found> found = MaterialPicker.choose(MaterialPicker.relevant(List.of(row(22), row(13), row(11), row(12), row(15)),
                new ScoreDraft(List.of(score(22, 3, null), score(13, 3, null), score(11, 2, null), score(12, 2, null),
                        score(15, 2, null)))), 200_000);
        Map<Long, List<Piece>> pieces = MaterialPicker.pieces(found);
        assertThat(pieces.keySet()).containsExactly(2L, 1L);
        assertThat(pieces.get(1L)).extracting(Piece::fromKey, Piece::toKey, Piece::startMs, Piece::endMs)
                .containsExactly(tuple("S1", "S3", 20_000L, 80_000L), tuple("S5", "S5", 100_000L, 120_000L));
    }
}
