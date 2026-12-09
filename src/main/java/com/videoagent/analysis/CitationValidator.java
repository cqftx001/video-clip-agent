package com.videoagent.analysis;

import com.videoagent.analysis.AnalysisDraft.AudienceDraft;
import com.videoagent.analysis.AnalysisDraft.ClaimDraft;
import com.videoagent.analysis.AnalysisDraft.EvidenceDraft;
import com.videoagent.transcript.TranscriptSegment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks every citation the model made, with plain code (no second LLM call).
 *
 * A citation is valid when:
 *  1. the ID exists in THIS video's transcript (the lookup map only holds this video's segments,
 *     so an ID from another video can never pass),
 *  2. the range is in order and not longer than maxSpan segments (a 10-minute "range" proves nothing),
 *  3. the time range lies inside the video duration.
 *
 * Invalid citations are removed; a claim left with no valid evidence is dropped.
 * The counts are kept so "citation validity" can be reported as a number in the eval.
 * Whether the cited text really SUPPORTS the claim is a semantic question: that is checked by hand in the eval.
 */
public class CitationValidator {

    /** Inline citations inside the summary text, e.g. "……成本下降了一半[S0012]". */
    static final Pattern INLINE = Pattern.compile("\\[(S\\d+)\\]");
    private static final Pattern KEY = Pattern.compile("[Ss]?0*(\\d{1,6})");

    private final Map<String, TranscriptSegment> byKey = new LinkedHashMap<>();
    private final Long durationMs;
    private final int maxSpan;

    private int total;
    private int valid;
    private final List<String> rejected = new ArrayList<>();

    public CitationValidator(List<TranscriptSegment> segments, Long durationMs, int maxSpan) {
        for (TranscriptSegment s : segments) byKey.put(s.getSegKey(), s);
        this.durationMs = durationMs;
        this.maxSpan = maxSpan;
    }

    public Result validate(AnalysisDraft draft) {
        List<ValidClaim> claims = new ArrayList<>();
        int dropped = 0;
        for (ClaimDraft c : nullSafe(draft.claims())) {
            if (isBlank(c.claim())) continue;
            List<Evidence> evidence = new ArrayList<>();
            for (EvidenceDraft e : nullSafe(c.evidence())) {
                Evidence ok = check(e.from(), isBlank(e.to()) ? e.from() : e.to(), trim(e.note()));
                if (ok != null) evidence.add(ok);
            }
            if (evidence.isEmpty()) {
                dropped++; // a claim we cannot point to in the video is not shown
            } else {
                claims.add(new ValidClaim(c.claim().trim(), trim(c.qualifier()), evidence));
            }
        }

        List<ValidAudience> audiences = new ArrayList<>();
        for (AudienceDraft a : nullSafe(draft.audiences())) {
            if (isBlank(a.who())) continue;
            List<Evidence> evidence = new ArrayList<>();
            for (String id : nullSafe(a.evidence())) {
                Evidence ok = check(id, id, "");
                if (ok != null) evidence.add(ok);
            }
            audiences.add(new ValidAudience(a.who().trim(), trim(a.reason()), evidence));
        }

        String summary = cleanSummary(draft.summary());
        return new Result(trim(draft.oneLiner()), summary, claims, audiences, dropped, total, valid, List.copyOf(rejected));
    }

    /** Keeps valid "[S0012]" markers (normalized), deletes the rest so the page never shows a dead link. */
    private String cleanSummary(String summary) {
        if (summary == null) return "";
        Matcher m = INLINE.matcher(summary);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            Evidence ok = check(m.group(1), m.group(1), "");
            m.appendReplacement(out, ok == null ? "" : Matcher.quoteReplacement("[" + ok.fromKey() + "]"));
        }
        m.appendTail(out);
        return out.toString().trim();
    }

    /** Returns the resolved evidence, or null (and records the reason) if the citation is invalid. */
    private Evidence check(String fromRaw, String toRaw, String note) {
        total++;
        String fromKey = normalize(fromRaw);
        String toKey = normalize(toRaw);
        TranscriptSegment from = fromKey == null ? null : byKey.get(fromKey);
        TranscriptSegment to = toKey == null ? null : byKey.get(toKey);
        if (from == null || to == null) {
            return reject((Objects.equals(fromRaw, toRaw) ? fromRaw : fromRaw + "-" + toRaw) + ": unknown segment ID");
        }
        if (to.getSeq() < from.getSeq()) {           // model wrote the range backwards: just swap
            TranscriptSegment tmp = from; from = to; to = tmp;
        }
        if (to.getSeq() - from.getSeq() + 1 > maxSpan) {
            return reject(from.getSegKey() + "-" + to.getSegKey() + ": range longer than " + maxSpan + " segments");
        }
        if (durationMs != null && to.getEndMs() > durationMs) {
            return reject(to.getSegKey() + ": ends after the video");
        }
        valid++;
        return new Evidence(from.getSegKey(), to.getSegKey(), from.getStartMs(), to.getEndMs(), note);
    }

    private Evidence reject(String reason) {
        rejected.add(reason);
        return null;
    }

    /** "S12", "s0012", " S0012 " → "S0012". Anything else → null. */
    static String normalize(String raw) {
        if (raw == null) return null;
        Matcher m = KEY.matcher(raw.trim());
        if (!m.matches()) return null;
        return TranscriptSegment.keyOf(Integer.parseInt(m.group(1)));
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    public record Evidence(String fromKey, String toKey, long startMs, long endMs, String note) {
    }

    public record ValidClaim(String text, String qualifier, List<Evidence> evidence) {
    }

    public record ValidAudience(String who, String reason, List<Evidence> evidence) {
    }

    public record Result(String oneLiner, String summary, List<ValidClaim> claims, List<ValidAudience> audiences,
                         int droppedClaims, int citationsTotal, int citationsValid, List<String> rejected) {
    }
}
