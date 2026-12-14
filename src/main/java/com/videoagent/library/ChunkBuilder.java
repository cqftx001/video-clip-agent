package com.videoagent.library;

import com.videoagent.analysis.CitationValidator;
import com.videoagent.clip.ClipPlanValidator;
import com.videoagent.transcript.TranscriptSegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Turns the model's split into chunks with plain code. Whatever the model returns, the result covers every
 * sentence exactly once and in order: unknown IDs and overlaps are dropped, gaps become chunks of their own
 * (without a summary), and chunks that are too long are cut at a sentence end.
 */
final class ChunkBuilder {

    static final long MAX_CHUNK_MS = 90_000;
    private static final Set<String> NOISE = Set.of("片头", "片尾", "广告", "歌词", "闲聊");

    record Result(List<Chunk> chunks, List<String> problems) {
    }

    private ChunkBuilder() {
    }

    static Result build(List<SplitDraft.Part> parts, List<TranscriptSegment> segments) {
        List<int[]> units = ClipPlanValidator.units(segments);
        Map<String, Integer> unitOf = new HashMap<>();
        for (int u = 0; u < units.size(); u++) {
            for (int i = units.get(u)[0]; i <= units.get(u)[1]; i++) unitOf.put(segments.get(i).getSegKey(), u);
        }
        List<Chunk> chunks = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        int next = 0;
        for (SplitDraft.Part p : parts) {
            Integer from = unitOf.get(CitationValidator.normalize(p.from()));
            Integer to = unitOf.get(CitationValidator.normalize(p.to()));
            if (from == null || to == null) {
                problems.add("unknown ID in " + p.from() + "-" + p.to());
                continue;
            }
            int start = Math.max(from, next);
            if (to < start) {
                problems.add(p.from() + "-" + p.to() + " overlaps the part before it");
                continue;
            }
            if (start > next) {
                problems.add("no topic for " + (start - next) + " lines before " + p.from());
                add(chunks, segments, units, next, start - 1, Chunk.CONTENT, "");
            }
            String kind = p.kind() != null && NOISE.contains(p.kind().strip()) ? p.kind().strip() : Chunk.CONTENT;
            String summary = p.summary() == null ? "" : p.summary().strip();
            add(chunks, segments, units, start, to, kind, summary.length() > 500 ? summary.substring(0, 500) : summary);
            next = to + 1;
        }
        if (next < units.size()) {
            problems.add("no topic for the last " + (units.size() - next) + " lines");
            add(chunks, segments, units, next, units.size() - 1, Chunk.CONTENT, "");
        }
        return new Result(chunks, problems);
    }

    /** Adds units first..last as one chunk, or as several when they are longer than MAX_CHUNK_MS. */
    private static void add(List<Chunk> out, List<TranscriptSegment> segments, List<int[]> units,
                            int first, int last, String kind, String summary) {
        int from = first;
        for (int u = first; u <= last; u++) {
            boolean full = u < last && segments.get(units.get(u + 1)[1]).getEndMs()
                    - segments.get(units.get(from)[0]).getStartMs() > MAX_CHUNK_MS;
            if (u < last && !full) continue;
            List<TranscriptSegment> part = segments.subList(units.get(from)[0], units.get(u)[1] + 1);
            out.add(new Chunk(part.getFirst().getSegKey(), part.getLast().getSegKey(), part.getFirst().getStartMs(),
                    part.getLast().getEndMs(), kind, summary,
                    String.join("", part.stream().map(TranscriptSegment::getText).toList())));
            from = u + 1;
        }
    }

    /**
     * The transcript as prompts of at most maxChars each, one sentence per line. A long video needs several:
     * the model would have to write too much in one answer.
     */
    static List<String> prompts(String title, List<TranscriptSegment> segments, int maxChars) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        for (int[] u : ClipPlanValidator.units(segments)) {
            TranscriptSegment a = segments.get(u[0]);
            TranscriptSegment b = segments.get(u[1]);
            StringBuilder line = new StringBuilder(u[0] == u[1] ? a.getSegKey() : a.getSegKey() + "-" + b.getSegKey())
                    .append(String.format(Locale.ROOT, " [%.1fs] ", (b.getEndMs() - a.getStartMs()) / 1000.0));
            for (int i = u[0]; i <= u[1]; i++) line.append(segments.get(i).getText());
            if (!sb.isEmpty() && sb.length() + line.length() > maxChars) {
                out.add(sb.toString());
                sb.setLength(0);
            }
            if (sb.isEmpty()) sb.append("视频标题：").append(title).append("\n\n逐字稿：\n");
            sb.append(line).append('\n');
        }
        if (!sb.isEmpty()) out.add(sb.toString());
        return out;
    }
}
