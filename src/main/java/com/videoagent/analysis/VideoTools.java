package com.videoagent.analysis;

import com.videoagent.AppProperties;
import com.videoagent.media.MediaTools;
import com.videoagent.transcript.TranscriptSegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * The two tools the M3 agent may call. One instance per analysis run (not a Spring bean), so it can
 * keep this run's budget, its tool-call log and the frame observations (V1, V2 …) it produced.
 *
 * Spring AI reads the @Tool / @ToolParam descriptions, sends them to the model as function
 * definitions, runs the method when the model asks for it and sends the return value back.
 *
 * Every tool returns a plain-text answer, also for errors ("unknown segment ID", "budget used up"),
 * so a bad call does not crash the run: the model reads the message and carries on.
 */
public class VideoTools {

    /** One line of the tool log, stored with the analysis so failed runs can be replayed by reading it. */
    public record ToolCall(String tool, String args, String result, long millis) {
    }

    /** What the vision model saw in one range. ok=false when the call failed, then it cannot be cited. */
    public record Observation(String key, String fromKey, String toKey, long startMs, long endMs,
                              List<Long> frameTimesMs, String question, String answer, boolean ok) {
    }

    private final Map<String, TranscriptSegment> byKey = new LinkedHashMap<>();
    private final List<TranscriptSegment> segments;
    private final Path videoFile;
    private final Path frameDir;
    private final MediaTools media;
    private final VisionClient vision;
    private final AppProperties.Agent limits;
    private final int maxSpan;

    private final List<ToolCall> calls = new ArrayList<>();
    private final Map<String, Observation> observations = new LinkedHashMap<>();
    private int contextCalls;
    private int frameCalls;
    private int framesExtracted;

    public VideoTools(List<TranscriptSegment> segments, Path videoFile, Path frameDir, MediaTools media,
                      VisionClient vision, AppProperties.Agent limits, int maxSpan) {
        this.segments = segments;
        for (TranscriptSegment s : segments) byKey.put(s.getSegKey(), s);
        this.videoFile = videoFile;
        this.frameDir = frameDir;
        this.media = media;
        this.vision = vision;
        this.limits = limits;
        this.maxSpan = maxSpan;
    }

    @Tool(name = "getContext", description = """
            查看某一句前后的原文。遇到“提升了三成”“比之前快很多”这类结论时，用它核对指标、比较对象和实验条件。
            返回若干行“句段ID [时间] 原文”。""")
    public synchronized String getContext(
            @ToolParam(description = "中心句段 ID，例如 S0012") String segmentId,
            @ToolParam(description = "前后各取几句，1 到 10") int radius) {
        long t0 = System.currentTimeMillis();
        String result;
        if (++contextCalls > limits.maxContextCalls()) {
            result = "上下文查询次数已用完（每次分析最多 " + limits.maxContextCalls() + " 次），请直接根据已有信息完成分析。";
        } else {
            TranscriptSegment center = find(segmentId);
            if (center == null) {
                result = "没有这个句段 ID：" + segmentId;
            } else {
                int r = Math.max(1, Math.min(10, radius));
                int i = segments.indexOf(center);
                StringBuilder sb = new StringBuilder();
                for (int j = Math.max(0, i - r); j <= Math.min(segments.size() - 1, i + r); j++) {
                    TranscriptSegment s = segments.get(j);
                    sb.append(s.getSegKey()).append(" [").append(SpringAiTranscriptAnalyzer.mmss(s.getStartMs()))
                            .append("] ").append(s.getText()).append('\n');
                }
                result = sb.toString().strip();
            }
        }
        log("getContext", segmentId + ", radius=" + radius, result, t0);
        return result;
    }

    @Tool(name = "lookAtFrames", description = """
            截取视频某个区间的几张画面，交给视觉模型回答一个问题，返回一条画面观察（编号 V1、V2…）。
            只在逐字稿说不清、必须看画面时使用，例如讲者说“看这张图”“大家看屏幕”“如图所示”，或结果只显示在画面上。
            每次分析最多调用几次，次数用完会直接告诉你。""")
    public synchronized String lookAtFrames(
            @ToolParam(description = "区间起点句段 ID，例如 S0007") String fromId,
            @ToolParam(description = "区间终点句段 ID，单句时与 fromId 相同") String toId,
            @ToolParam(description = "想从画面里确认什么，例如“图上两条曲线分别代表什么，数值是多少”") String question) {
        long t0 = System.currentTimeMillis();
        String result;
        if (frameCalls >= limits.maxFrameCalls()) {
            result = "看画面的次数已用完（每次分析最多 " + limits.maxFrameCalls() + " 次）。没确认的内容不要写成结论，可以在 qualifier 里写“需回看画面确认”。";
            log("lookAtFrames", fromId + "-" + toId + ", " + question, result, t0);
            return result;
        }
        TranscriptSegment from = find(fromId);
        TranscriptSegment to = find(toId == null || toId.isBlank() ? fromId : toId);
        if (from == null || to == null) {
            result = "没有这个句段 ID：" + (from == null ? fromId : toId);
        } else {
            if (to.getSeq() < from.getSeq()) { TranscriptSegment t = from; from = to; to = t; }
            if (to.getSeq() - from.getSeq() + 1 > maxSpan) {
                result = "区间太长（超过 " + maxSpan + " 句），请缩小到真正需要看画面的几句。";
            } else {
                frameCalls++;
                result = look(from, to, question == null ? "" : question.trim());
            }
        }
        log("lookAtFrames", fromId + "-" + toId + ", " + question, result, t0);
        return result;
    }

    /** Extract frames evenly inside [start, end], ask the vision model, keep the answer as V1, V2 … */
    private String look(TranscriptSegment from, TranscriptSegment to, String question) {
        String key = "V" + (observations.size() + 1);
        long start = from.getStartMs(), end = to.getEndMs();
        int n = Math.max(1, limits.framesPerCall());
        List<Long> times = new ArrayList<>();
        List<Path> files = new ArrayList<>();
        try {
            Files.createDirectories(frameDir);
            for (int i = 0; i < n; i++) {
                long t = start + (end - start) * (i + 1) / (n + 1); // e.g. 1/4, 2/4, 3/4 of the range
                Path jpg = frameFile(frameDir, key, i + 1);
                media.extractFrame(videoFile, t, jpg);
                times.add(t);
                files.add(jpg);
                framesExtracted++;
            }
            String answer = vision.describe(files, visionPrompt(from, to, times, question));
            if (answer == null || answer.isBlank()) throw new IllegalStateException("vision model returned nothing");
            Observation o = new Observation(key, from.getSegKey(), to.getSegKey(), start, end, times, question, answer.strip(), true);
            observations.put(key, o);
            return key + "（" + from.getSegKey() + "–" + to.getSegKey() + "，" + times.size() + " 张画面）：" + o.answer()
                    + "\n如果这条观察支撑某个观点，在该观点的 visual 字段里写 \"" + key + "\"。";
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            observations.put(key, new Observation(key, from.getSegKey(), to.getSegKey(), start, end, times, question,
                    "看画面失败：" + msg, false));
            return "看画面失败（" + msg + "）。这段画面内容无法确认，不要据此下结论。";
        }
    }

    static String visionPrompt(TranscriptSegment from, TranscriptSegment to, List<Long> times, String question) {
        StringBuilder t = new StringBuilder();
        for (long ms : times) t.append(t.isEmpty() ? "" : "、").append(SpringAiTranscriptAnalyzer.mmss(ms));
        return "这几张图是一段中文视频在 " + t + " 的截图（对应字幕：" + from.getText()
                + (from == to ? "" : " …… " + to.getText()) + "）。\n问题：" + question
                + "\n只描述画面上能确认的内容（文字、数字、图表、操作结果），看不清或无法确认就直接说看不清，不要猜。150 字以内。";
    }

    public static Path frameFile(Path frameDir, String key, int index) {
        return frameDir.resolve(key + "_" + index + ".jpg");
    }

    private TranscriptSegment find(String rawId) {
        String key = CitationValidator.normalize(rawId);
        return key == null ? null : byKey.get(key);
    }

    private void log(String tool, String args, String result, long t0) {
        String shortResult = result.length() > 300 ? result.substring(0, 300) + "…" : result;
        calls.add(new ToolCall(tool, args, shortResult, System.currentTimeMillis() - t0));
    }

    public synchronized List<ToolCall> calls() { return List.copyOf(calls); }
    public synchronized Map<String, Observation> observations() { return Map.copyOf(observations); }
    public synchronized List<Observation> observationList() { return List.copyOf(observations.values()); }
    public synchronized int framesExtracted() { return framesExtracted; }
}
