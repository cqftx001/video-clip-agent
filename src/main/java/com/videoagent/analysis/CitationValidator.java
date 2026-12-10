package com.videoagent.analysis;

import com.videoagent.analysis.AnalysisDraft.OffTopicDraft;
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
 *
 * M3: in agent mode a claim may also cite frame observations ("V1"). Such a citation is valid only if
 * that observation was really made in THIS run and the vision call succeeded; it is stored as an
 * evidence range (the observation's segment range) with visualKey set, so the page can show the frames.
 */
public class CitationValidator {

    /** Inline citations inside the summary text, e.g. "……成本下降了一半[S0012]". */
    static final Pattern INLINE = Pattern.compile("\\[(S\\d+)\\]");
    private static final Pattern KEY = Pattern.compile("[Ss]?0*(\\d{1,6})");
    private static final Pattern VISUAL_KEY = Pattern.compile("[Vv]0*(\\d{1,3})");
    private static final Pattern INLINE_VISUAL = Pattern.compile("\\[[Vv]\\d+\\]");

    private final Map<String, TranscriptSegment> byKey = new LinkedHashMap<>();
    private final Long durationMs;
    private final int maxSpan;
    /** null in baseline mode: the visual field is ignored completely. */
    private final Map<String, VideoTools.Observation> observations;

    private int total;
    private int valid;
    private final List<String> rejected = new ArrayList<>();

    public CitationValidator(List<TranscriptSegment> segments, Long durationMs, int maxSpan) {
        this(segments, durationMs, maxSpan, null);
    }

    public CitationValidator(List<TranscriptSegment> segments, Long durationMs, int maxSpan,
                             Map<String, VideoTools.Observation> observations) {
        for (TranscriptSegment s : segments) byKey.put(s.getSegKey(), s);
        this.durationMs = durationMs;
        this.maxSpan = maxSpan;
        this.observations = observations;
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
            if (observations != null) {
                for (String v : nullSafe(c.visual())) {
                    Evidence ok = checkVisual(v);
                    if (ok != null) evidence.add(ok);
                }
            }
            if (evidence.isEmpty()) {
                dropped++; // a claim we cannot point to in the video is not shown
            } else {
                claims.add(new ValidClaim(c.claim().trim(), trim(c.qualifier()), evidence));
            }
        }

        // Off-topic ranges use the same rules (existing IDs, ordered, inside the video) but may be long:
        // a 2-minute intro is one range. They are not counted as citations.
        List<ValidOffTopic> offTopic = new ArrayList<>();
        for (OffTopicDraft o : nullSafe(draft.offTopic())) {
            Evidence range = resolveRange(o.from(), isBlank(o.to()) ? o.from() : o.to());
            if (range != null) offTopic.add(new ValidOffTopic(range, trim(o.kind()), trim(o.reason())));
        }

        String summary = cleanSummary(draft.summary());
        return new Result(trim(draft.oneLiner()), summary, claims, offTopic, dropped, total, valid, List.copyOf(rejected));
    }

    /** Keeps valid "[S0012]" markers (normalized), deletes the rest so the page never shows a dead link. */
    private String cleanSummary(String summary) {
        if (summary == null) return "";
        summary = INLINE_VISUAL.matcher(summary).replaceAll(""); // frame IDs belong in claims, not in the text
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
        return new Evidence(from.getSegKey(), to.getSegKey(), from.getStartMs(), to.getEndMs(), note, null);
    }

    /** A frame observation citation: must exist in this run and the vision call must have succeeded. */
    private Evidence checkVisual(String raw) {
        total++;
        Matcher m = raw == null ? null : VISUAL_KEY.matcher(raw.trim());
        VideoTools.Observation o = (m != null && m.matches()) ? observations.get("V" + Integer.parseInt(m.group(1))) : null;
        if (o == null) return reject(raw + ": unknown frame observation");
        if (!o.ok()) return reject(raw + ": frame observation failed, cannot be cited");
        valid++;
        return new Evidence(o.fromKey(), o.toKey(), o.startMs(), o.endMs(), "画面", o.key());
    }

    /** Range lookup without the citation counters and without the max-span rule. Null if an ID is unknown. */
    private Evidence resolveRange(String fromRaw, String toRaw) {
        String fk = normalize(fromRaw), tk = normalize(toRaw);
        TranscriptSegment from = fk == null ? null : byKey.get(fk);
        TranscriptSegment to = tk == null ? null : byKey.get(tk);
        if (from == null || to == null) return null;
        if (to.getSeq() < from.getSeq()) { TranscriptSegment t = from; from = to; to = t; }
        return new Evidence(from.getSegKey(), to.getSegKey(), from.getStartMs(), to.getEndMs(), "", null);
    }

    private Evidence reject(String reason) {
        rejected.add(reason);
        return null;
    }

    /** "S12", "s0012", " S0012 " → "S0012". Anything else → null. */
    public static String normalize(String raw) {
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

    /** visualKey is null for transcript evidence, "V1" etc. for a frame observation. */
    public record Evidence(String fromKey, String toKey, long startMs, long endMs, String note, String visualKey) {
    }

    public record ValidClaim(String text, String qualifier, List<Evidence> evidence) {
    }

    public record ValidOffTopic(Evidence range, String kind, String reason) {
    }

    public record Result(String oneLiner, String summary, List<ValidClaim> claims, List<ValidOffTopic> offTopic,
                         int droppedClaims, int citationsTotal, int citationsValid, List<String> rejected) {
    }
}
