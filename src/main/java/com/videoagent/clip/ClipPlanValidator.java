package com.videoagent.clip;

import com.videoagent.analysis.CitationValidator;
import com.videoagent.transcript.TranscriptSegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the model's scores into a clip plan with plain code:
 *  1. map each pick to a whole-sentence unit (unknown IDs are dropped and reported);
 *  2. 0/1 knapsack over the scored units: the most "important seconds" (seconds × weight of the score)
 *     whose duration fits the target;
 *  3. keep the chosen units in video order and merge neighbours into pieces.
 * The model never adds durations; the program never judges importance.
 */
public final class ClipPlanValidator {

    private ClipPlanValidator() {
    }

    public record Piece(String fromKey, String toKey, long startMs, long endMs, String reason) {
        public long durationMs() { return endMs - startMs; }
    }

    public record Result(List<Piece> pieces, long totalMs, List<String> problems) {
    }

    /** A unit with its score after mapping the model's picks. */
    record Scored(int first, int last, long durationMs, int score, String reason) {
    }

    public static Result validate(ClipDraft draft, List<TranscriptSegment> segments, long targetMs) {
        Map<String, Integer> indexOf = new HashMap<>();
        for (int i = 0; i < segments.size(); i++) indexOf.put(segments.get(i).getSegKey(), i);
        List<int[]> units = units(segments);
        int[] unitOf = unitIndex(segments);

        List<String> problems = new ArrayList<>();
        int[] score = new int[units.size()];
        String[] reason = new String[units.size()];
        List<ClipDraft.Pick> picks = draft == null || draft.picks() == null ? List.of() : draft.picks();
        for (ClipDraft.Pick p : picks) {
            // The model may write "S0005-S0007", "S0005" or "s5": the first ID names the line.
            List<String> ids = ids(p.unit());
            Integer index = ids.isEmpty() ? null : indexOf.get(ids.get(0));
            if (index == null) {
                problems.add(p.unit() + "：句段 ID 不存在");
                continue;
            }
            int u = unitOf[index];
            int s = Math.max(0, Math.min(3, p.score()));
            if (s > score[u]) {
                score[u] = s;
                // The score goes into the reason ("[3] 核心结论"), so the page and the DB show why a line was kept.
                reason[u] = "[" + s + "] " + (p.reason() == null ? "" : p.reason().strip());
            }
        }

        List<Scored> candidates = new ArrayList<>();
        for (int u = 0; u < units.size(); u++) {
            if (score[u] == 0) continue;
            int[] r = units.get(u);
            long d = segments.get(r[1]).getEndMs() - segments.get(r[0]).getStartMs();
            candidates.add(new Scored(r[0], r[1], d, score[u], reason[u]));
        }
        List<Scored> chosen = knapsack(candidates, targetMs);

        // Video order is kept by knapsack; merge units that follow each other directly into one piece.
        List<Piece> pieces = new ArrayList<>();
        int lastIndex = -2;
        for (Scored c : chosen) {
            TranscriptSegment from = segments.get(c.first());
            TranscriptSegment to = segments.get(c.last());
            if (c.first() == lastIndex + 1 && !pieces.isEmpty()) {
                Piece prev = pieces.remove(pieces.size() - 1);
                pieces.add(new Piece(prev.fromKey(), to.getSegKey(), prev.startMs(), to.getEndMs(), join(prev.reason(), c.reason())));
            } else {
                pieces.add(new Piece(from.getSegKey(), to.getSegKey(), from.getStartMs(), to.getEndMs(), c.reason()));
            }
            lastIndex = c.last();
        }

        long total = pieces.stream().mapToLong(Piece::durationMs).sum();
        if (candidates.isEmpty()) problems.add("模型没有给任何句子打分");
        else if (pieces.isEmpty()) problems.add("打了分的句子每一句都比目标时长还长");
        else if (total < targetMs * 8 / 10) {
            problems.add(String.format(Locale.ROOT, "成片 %.1f 秒，只用了目标的 %d%%（打了分的句子不够或太长）",
                    total / 1000.0, total * 100 / targetMs));
        }
        return new Result(pieces, total, problems);
    }

    /**
     * Weight per second of a line with score 0..3. The knapsack maximizes "important seconds":
     * a 3-point line is worth 4× a 2-point line of the same length, so one long core conclusion beats
     * two short side remarks (real test: with plain score sums, two 2-point lines pushed out the
     * 30 s core conclusion).
     */
    static final int[] WEIGHT = {0, 1, 4, 16};

    /**
     * 0/1 knapsack, durations in 0.1 s (rounded up, so the result never exceeds the target).
     * value = WEIGHT[score] × duration: fill the target with as many important seconds as possible.
     */
    static List<Scored> knapsack(List<Scored> items, long targetMs) {
        int n = items.size();
        int cap = (int) (targetMs / 100);
        int[] w = new int[n];
        long[] v = new long[n];
        for (int i = 0; i < n; i++) {
            w[i] = (int) ((items.get(i).durationMs() + 99) / 100);
            v[i] = (long) WEIGHT[items.get(i).score()] * w[i];
        }
        long[][] best = new long[n + 1][cap + 1];   // best[i][c] = best value using items i.. with capacity c
        for (int i = n - 1; i >= 0; i--) {
            for (int c = 0; c <= cap; c++) {
                best[i][c] = best[i + 1][c];
                if (w[i] <= c) best[i][c] = Math.max(best[i][c], best[i + 1][c - w[i]] + v[i]);
            }
        }
        List<Scored> kept = new ArrayList<>();
        int c = cap;
        for (int i = 0; i < n; i++) {
            if (w[i] <= c && best[i][c] == best[i + 1][c - w[i]] + v[i]) {
                kept.add(items.get(i));
                c -= w[i];
            }
        }
        return kept;
    }

    /**
     * The splitter also cuts long sentences at "，" / "；", so one sentence can be several segments
     * (real test: a question ending in "，" was kept and its answer dropped). A "unit" = segments up to and
     * including the next one that ends a sentence (at most MAX_UNIT segments). The model sees and scores
     * units, so a clip never starts or ends mid-sentence. Segments with no punctuation at all
     * (hand-made SRT) count as complete, so each is its own unit. Returns [firstIndex, lastIndex] pairs.
     */
    public static List<int[]> units(List<TranscriptSegment> segments) {
        List<int[]> units = new ArrayList<>();
        int i = 0;
        while (i < segments.size()) {
            int j = i;
            while (j < segments.size() - 1 && j - i + 1 < MAX_UNIT && endsMidSentence(segments.get(j).getText())) j++;
            units.add(new int[] {i, j});
            i = j + 1;
        }
        return units;
    }

    /** For each segment index, the number of the unit it belongs to. */
    static int[] unitIndex(List<TranscriptSegment> segments) {
        int[] unitOf = new int[segments.size()];
        List<int[]> units = units(segments);
        for (int u = 0; u < units.size(); u++) {
            for (int k = units.get(u)[0]; k <= units.get(u)[1]; k++) unitOf[k] = u;
        }
        return unitOf;
    }

    static final int MAX_UNIT = 4;

    private static final Pattern ID = Pattern.compile("[Ss]\\d{1,5}");

    /** All segment IDs in a string, normalized: "S0005-S0007" → [S0005, S0007]; "s2" → [S0002]. */
    static List<String> ids(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        Matcher m = ID.matcher(raw);
        while (m.find()) out.add(CitationValidator.normalize(m.group()));
        return out;
    }

    static boolean endsMidSentence(String text) {
        String t = text == null ? "" : text.strip();
        if (t.isEmpty()) return false;
        char last = t.charAt(t.length() - 1);
        return last == '，' || last == '、' || last == '；' || last == '：' || last == ',' || last == ';';
    }

    private static String join(String a, String b) {
        if (a.isEmpty()) return b;
        if (b.isEmpty() || List.of(a.split("；")).contains(b)) return a;
        return a + "；" + b;
    }
}
