package com.videoagent.clip;

import com.videoagent.analysis.CitationValidator;
import com.videoagent.clip.ClipDraft.PieceDraft;
import com.videoagent.transcript.TranscriptSegment;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Checks a clip plan with plain code, like CitationValidator does for citations:
 *  - every ID must exist in this video's transcript (unknown ones are dropped and reported),
 *  - a range written backwards is swapped,
 *  - pieces are put back in video order and overlapping / touching pieces are merged
 *    (the output keeps the speaker's order; nothing is played twice),
 *  - the total duration is computed here, not trusted from the model.
 * The problems are returned as text so they can be sent back to the model for one revision.
 */
public final class ClipPlanValidator {

    private ClipPlanValidator() {
    }

    public record Piece(String fromKey, String toKey, long startMs, long endMs, String reason) {
        public long durationMs() { return endMs - startMs; }
    }

    public record Result(List<Piece> pieces, long totalMs, List<String> problems) {
    }

    public static Result validate(ClipDraft draft, List<TranscriptSegment> segments, long targetMs, int allowedOverPercent) {
        Map<String, TranscriptSegment> byKey = new LinkedHashMap<>();
        Map<String, Integer> indexOf = new LinkedHashMap<>();
        for (TranscriptSegment s : segments) {
            byKey.put(s.getSegKey(), s);
            indexOf.put(s.getSegKey(), indexOf.size());
        }

        List<String> problems = new ArrayList<>();
        List<Piece> pieces = new ArrayList<>();
        List<PieceDraft> drafts = draft == null || draft.pieces() == null ? List.of() : draft.pieces();
        for (PieceDraft p : drafts) {
            // The model sometimes copies a whole line label ("S0005-S0007") into from or to: take the first
            // ID of "from" and the last ID of "to" (or of "from" when "to" is empty).
            List<String> fromIds = ids(p.from());
            List<String> toIds = ids(p.to());
            if (toIds.isEmpty()) toIds = fromIds;
            String fk = fromIds.isEmpty() ? null : fromIds.get(0);
            String tk = toIds.isEmpty() ? null : toIds.get(toIds.size() - 1);
            TranscriptSegment from = fk == null ? null : byKey.get(fk);
            TranscriptSegment to = tk == null ? null : byKey.get(tk);
            if (from == null || to == null) {
                problems.add(p.from() + "-" + p.to() + "：句段 ID 不存在");
                continue;
            }
            if (to.getSeq() < from.getSeq()) { TranscriptSegment t = from; from = to; to = t; }
            int[] unitOf = unitIndex(segments);
            List<int[]> units = units(segments);
            from = segments.get(units.get(unitOf[indexOf.get(from.getSegKey())])[0]);
            to = segments.get(units.get(unitOf[indexOf.get(to.getSegKey())])[1]);
            pieces.add(new Piece(from.getSegKey(), to.getSegKey(), from.getStartMs(), to.getEndMs(),
                    p.reason() == null ? "" : p.reason().strip()));
        }

        // Video order, then merge pieces that overlap or touch (S0003-S0005 + S0005-S0007 → S0003-S0007).
        pieces.sort(Comparator.comparingLong(Piece::startMs));
        List<Piece> merged = new ArrayList<>();
        for (Piece p : pieces) {
            Piece last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && p.startMs() <= last.endMs()) {
                merged.set(merged.size() - 1, new Piece(last.fromKey(), p.endMs() > last.endMs() ? p.toKey() : last.toKey(),
                        last.startMs(), Math.max(last.endMs(), p.endMs()), join(last.reason(), p.reason())));
            } else {
                merged.add(p);
            }
        }

        long total = merged.stream().mapToLong(Piece::durationMs).sum();
        if (merged.isEmpty()) problems.add("没有任何有效片段");
        long limit = targetMs + targetMs * allowedOverPercent / 100;
        if (total > limit) {
            StringBuilder list = new StringBuilder();
            for (Piece p : merged) {
                list.append(String.format(java.util.Locale.ROOT, "%s-%s %.1f秒；", p.fromKey(), p.toKey(), p.durationMs() / 1000.0));
            }
            problems.add(String.format(java.util.Locale.ROOT,
                    "总时长 %.1f 秒，超过目标 %.0f 秒，需要再删掉至少 %.1f 秒。当前片段（已补成整句）：%s请整段删掉次要的片段",
                    total / 1000.0, targetMs / 1000.0, (total - targetMs) / 1000.0, list));
        }
        return new Result(merged, total, problems);
    }

    /**
     * The splitter also cuts long sentences at "，" / "；", so one sentence can be several segments
     * (real test: a question ending in "，" was kept and its answer dropped). A "unit" = segments up to and
     * including the next one that ends a sentence (at most MAX_UNIT segments). The model is shown units,
     * and any piece is grown to whole units, so a clip never starts or ends mid-sentence.
     * Segments with no punctuation at all (hand-made SRT) count as complete, so each is its own unit.
     * Returns [firstIndex, lastIndex] pairs in order.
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

    private static final java.util.regex.Pattern ID = java.util.regex.Pattern.compile("[Ss]\\d{1,5}");

    /** All segment IDs in a string, normalized: "S0005-S0007" → [S0005, S0007]; "s2" → [S0002]. */
    static List<String> ids(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        java.util.regex.Matcher m = ID.matcher(raw);
        while (m.find()) out.add(CitationValidator.normalize(m.group()));
        return out;
    }

    /**
     * Last resort when the plan is still too long after the revision: keep the subset of the model's own
     * pieces whose total is as long as possible but not over the limit (0/1 knapsack, durations in 0.1 s).
     * Only the model's choices are used, in video order, so nothing it did not pick gets in.
     */
    public static List<Piece> fitToLimit(List<Piece> pieces, long limitMs) {
        int n = pieces.size();
        int cap = (int) (limitMs / 100);
        int[] w = new int[n];
        for (int i = 0; i < n; i++) w[i] = (int) ((pieces.get(i).durationMs() + 99) / 100); // round up: never over
        // best[i][c] = longest total using pieces i.. with capacity c
        int[][] best = new int[n + 1][cap + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int c = 0; c <= cap; c++) {
                best[i][c] = best[i + 1][c];
                if (w[i] <= c) best[i][c] = Math.max(best[i][c], best[i + 1][c - w[i]] + w[i]);
            }
        }
        List<Piece> kept = new ArrayList<>();
        int c = cap;
        for (int i = 0; i < n; i++) {
            if (w[i] <= c && best[i][c] == best[i + 1][c - w[i]] + w[i]) {
                kept.add(pieces.get(i));
                c -= w[i];
            }
        }
        return kept;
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
