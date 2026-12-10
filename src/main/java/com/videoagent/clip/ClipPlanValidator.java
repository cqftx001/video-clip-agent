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
        for (TranscriptSegment s : segments) byKey.put(s.getSegKey(), s);

        List<String> problems = new ArrayList<>();
        List<Piece> pieces = new ArrayList<>();
        List<PieceDraft> drafts = draft == null || draft.pieces() == null ? List.of() : draft.pieces();
        for (PieceDraft p : drafts) {
            String fk = CitationValidator.normalize(p.from());
            String tk = CitationValidator.normalize(p.to() == null || p.to().isBlank() ? p.from() : p.to());
            TranscriptSegment from = fk == null ? null : byKey.get(fk);
            TranscriptSegment to = tk == null ? null : byKey.get(tk);
            if (from == null || to == null) {
                problems.add(p.from() + "-" + p.to() + "：句段 ID 不存在");
                continue;
            }
            if (to.getSeq() < from.getSeq()) { TranscriptSegment t = from; from = to; to = t; }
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
            problems.add(String.format("总时长 %.1f 秒，超过目标 %.0f 秒，请删掉次要的片段", total / 1000.0, targetMs / 1000.0));
        }
        return new Result(merged, total, problems);
    }

    private static String join(String a, String b) {
        if (a.isEmpty()) return b;
        if (b.isEmpty() || List.of(a.split("；")).contains(b)) return a;
        return a + "；" + b;
    }
}
