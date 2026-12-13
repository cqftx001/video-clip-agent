package com.videoagent.compilation;

import com.videoagent.clip.ClipPlanValidator;
import com.videoagent.library.ChunkStore.Row;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Turns the model's scores into a cutting list with plain code: the model judges, the program counts. */
public final class MaterialPicker {

    /** Parts scored lower only mention the topic. They are never used, not even to fill up the time. */
    static final int MIN_SCORE = 2;

    private MaterialPicker() {
    }

    /** A part about the topic. duplicate = another part says the same; used = it is in the video. */
    public record Found(Long id, Long videoId, String videoTitle, int seq, String fromKey, String toKey, long startMs,
                        long endMs, String summary, int score, String reason, boolean duplicate, boolean used) {

        long durationMs() {
            return endMs - startMs;
        }

        Found withUsed() {
            return new Found(id, videoId, videoTitle, seq, fromKey, toKey, startMs, endMs, summary, score, reason, duplicate, true);
        }
    }

    /** The parts that fit the topic, best first. Scores for parts that were never shown are ignored. */
    static List<Found> relevant(List<Row> seen, ScoreDraft draft) {
        Map<Long, ScoreDraft.Score> scores = new HashMap<>();
        if (draft != null && draft.scores() != null) {
            for (ScoreDraft.Score s : draft.scores()) if (s.id() != null) scores.putIfAbsent(s.id(), s);
        }
        List<Row> rows = seen.stream().filter(r -> scores.containsKey(r.id()) && scores.get(r.id()).score() >= MIN_SCORE)
                .sorted(Comparator.comparing(r -> -scores.get(r.id()).score())).toList(); // stable: keeps the search order
        List<Found> out = new ArrayList<>();
        Set<Long> kept = new HashSet<>();
        Set<Long> repeated = new HashSet<>(); // what the kept parts say they repeat
        for (Row r : rows) {
            ScoreDraft.Score s = scores.get(r.id());
            Long same = r.id().equals(s.sameAs()) ? null : s.sameAs();
            boolean duplicate = same != null && kept.contains(same) || repeated.contains(r.id());
            if (!duplicate) {
                kept.add(r.id());
                if (same != null) repeated.add(same);
            }
            out.add(new Found(r.id(), r.videoId(), r.videoTitle(), r.seq(), r.fromKey(), r.toKey(), r.startMs(), r.endMs(),
                    r.summary(), Math.min(3, s.score()), s.reason() == null ? "" : s.reason().strip(), duplicate, false));
        }
        return out;
    }

    /** Marks the parts that go into the video: no repetition, at most targetMs, as many important seconds as possible. */
    static List<Found> choose(List<Found> found, long targetMs) {
        List<Found> usable = found.stream().filter(f -> !f.duplicate()).toList();
        Set<Long> chosen = new HashSet<>();
        for (int i : ClipPlanValidator.knapsack(usable.stream().mapToLong(Found::durationMs).toArray(),
                usable.stream().mapToInt(Found::score).toArray(), targetMs)) {
            chosen.add(usable.get(i).id());
        }
        return found.stream().map(f -> chosen.contains(f.id()) ? f.withUsed() : f).toList();
    }

    /**
     * The used parts in playing order: the video with the best part first, inside a video by time.
     * Parts that follow each other directly are joined, so there is no cut inside running speech.
     */
    static Map<Long, List<ClipPlanValidator.Piece>> pieces(List<Found> found) {
        Map<Long, List<Found>> byVideo = new java.util.LinkedHashMap<>();
        for (Found f : found) if (f.used()) byVideo.computeIfAbsent(f.videoId(), k -> new ArrayList<>()).add(f);
        Map<Long, List<ClipPlanValidator.Piece>> out = new java.util.LinkedHashMap<>();
        byVideo.forEach((videoId, parts) -> {
            parts.sort(Comparator.comparingInt(Found::seq));
            List<ClipPlanValidator.Piece> pieces = new ArrayList<>();
            int lastSeq = -2;
            for (Found f : parts) {
                if (f.seq() == lastSeq + 1) {
                    ClipPlanValidator.Piece p = pieces.removeLast();
                    pieces.add(new ClipPlanValidator.Piece(p.fromKey(), f.toKey(), p.startMs(), f.endMs(),
                            p.reason() + "；" + f.summary()));
                } else {
                    pieces.add(new ClipPlanValidator.Piece(f.fromKey(), f.toKey(), f.startMs(), f.endMs(), f.summary()));
                }
                lastSeq = f.seq();
            }
            out.put(videoId, pieces);
        });
        return out;
    }
}
