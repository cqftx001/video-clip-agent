package com.videoagent.compilation;

import com.videoagent.analysis.VideoTools.ToolCall;
import com.videoagent.library.ChunkStore;
import com.videoagent.library.ChunkStore.Row;
import com.videoagent.library.LibrarySearch;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * The tools of one search (not a Spring bean). It remembers every part that was shown to the model: only those
 * can end up in the compilation, so the model cannot make up a part. Limits and errors come back as text the
 * model can read, like in VideoTools.
 */
public class MaterialTools {

    static final int MAX_SEARCHES = 6;
    static final int MAX_CONTEXTS = 4;
    private static final int RESULTS = 8;
    private static final int PREVIEW_CHARS = 120;

    private final LibrarySearch search;
    private final ChunkStore store;
    /** The videos the user picked; null = the whole library. The model never sees or sets this. */
    private final List<Long> videoIds;
    private final Map<Long, Row> seen = new LinkedHashMap<>();
    private final List<ToolCall> calls = new ArrayList<>();
    private int searches;
    private int contexts;

    public MaterialTools(LibrarySearch search, ChunkStore store, List<Long> videoIds) {
        this.search = search;
        this.store = store;
        this.videoIds = videoIds;
    }

    /** The search with the topic itself, made by the program in both modes; not counted as a tool call. */
    public String firstSearch(String topic, int limit) {
        return show(search.search(topic, LibrarySearch.Mode.HYBRID, limit, videoIds));
    }

    @Tool(name = "searchLibrary", description = "在素材库里搜索片段。返回若干行“片段编号｜来源视频｜总结｜原文开头”。")
    public synchronized String searchLibrary(
            @ToolParam(description = "要找的内容，写具体，例如“小龙虾要煮多久”，不超过 50 字") String query) {
        long t0 = System.currentTimeMillis();
        String result;
        if (query == null || query.isBlank()) {
            result = "query 不能为空。";
        } else if (++searches > MAX_SEARCHES) {
            result = "搜索次数已用完（最多 " + MAX_SEARCHES + " 次），请直接总结。";
        } else {
            result = show(search.search(query.length() > 200 ? query.substring(0, 200) : query.strip(),
                    LibrarySearch.Mode.HYBRID, RESULTS, videoIds));
        }
        calls.add(new ToolCall("searchLibrary", query, result, System.currentTimeMillis() - t0));
        return result;
    }

    @Tool(name = "getContext", description = "看某个片段在原视频里的前一段和后一段。")
    public synchronized String getContext(@ToolParam(description = "片段编号，例如 12") Long id) {
        long t0 = System.currentTimeMillis();
        Row center = id == null ? null : seen.get(id);
        String result;
        if (center == null) {
            result = "没有这个片段编号，只能查搜索结果里出现过的片段。";
        } else if (++contexts > MAX_CONTEXTS) {
            result = "查看前后文的次数已用完（最多 " + MAX_CONTEXTS + " 次）。";
        } else {
            result = show(store.byVideo(center.videoId()).stream()
                    .filter(r -> Math.abs(r.seq() - center.seq()) == 1 && r.searchable()).toList());
        }
        calls.add(new ToolCall("getContext", String.valueOf(id), result, System.currentTimeMillis() - t0));
        return result;
    }

    /** Parts the model has read before are only named again, to keep the conversation short. */
    private String show(List<Row> rows) {
        if (rows.isEmpty()) return "没有结果。";
        StringBuilder sb = new StringBuilder();
        for (Row r : rows) {
            sb.append(r.id()).append("｜").append(r.videoTitle()).append("｜").append(r.summary());
            if (seen.putIfAbsent(r.id(), r) != null) {
                sb.append("｜（前面出现过）");
            } else {
                sb.append("｜").append(r.text(), 0, Math.min(PREVIEW_CHARS, r.text().length()));
            }
            sb.append('\n');
        }
        return sb.toString().strip();
    }

    /** Every part shown so far, in the order it was found. */
    public List<Row> seen() { return List.copyOf(seen.values()); }
    public List<ToolCall> calls() { return List.copyOf(calls); }
}
