package com.videoagent.compilation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.compilation.MaterialPicker.Found;
import com.videoagent.jobs.JobPools;
import com.videoagent.jobs.Jobs;
import com.videoagent.library.ChunkStore;
import com.videoagent.library.ChunkStore.Row;
import com.videoagent.library.LibrarySearch;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * First step of a compilation: search (once, or by the agent) → the model scores what was found → code picks what
 * fits the target. ONCE and AGENT differ only in the search, so comparing them shows what the agent adds.
 */
@Component
public class CompilationFinder {

    private static final Logger log = LoggerFactory.getLogger(CompilationFinder.class);
    /** Measured: with 10 results a search finds 72% of the parts about broad topics, with 20 it finds 91% (docs/measurements.md). */
    private static final int FIRST_RESULTS = 20;

    private final CompilationRepository compilations;
    private final LibrarySearch search;
    private final ChunkStore store;
    private final MaterialModel model;
    private final CompilationRenderer renderer;
    private final ObjectMapper mapper;
    private final Jobs jobs;

    public CompilationFinder(CompilationRepository compilations, LibrarySearch search, ChunkStore store, MaterialModel model,
                             CompilationRenderer renderer, ObjectMapper mapper, Jobs jobs) {
        this.compilations = compilations;
        this.search = search;
        this.store = store;
        this.model = model;
        this.renderer = renderer;
        this.mapper = mapper;
        this.jobs = jobs;
    }

    @Async(JobPools.MODEL)
    public void run(Long id) {
        Compilation c = compilations.findById(id).orElse(null);
        if (c == null) return;
        long t0 = System.currentTimeMillis();
        try {
            c.countAttempt();
            compilations.save(c);

            MaterialTools tools = new MaterialTools(search, store, c.getVideoIds());
            String first = tools.firstSearch(c.getTopic(), FIRST_RESULTS);
            List<String> notes = new ArrayList<>();
            if (c.getMode() == Compilation.Mode.AGENT && !tools.seen().isEmpty()) {
                String note = model.search("主题：" + c.getTopic() + "\n\n用主题原话搜到的片段：\n" + first, tools);
                if (note != null && !note.isBlank()) notes.add(note.strip());
            }
            List<Found> found = tools.seen().isEmpty() ? List.of()
                    : MaterialPicker.relevant(tools.seen(), model.score(scorePrompt(c.getTopic(), tools.seen())));
            if (c.getTargetMs() != null && !found.isEmpty()) {
                found = MaterialPicker.choose(found, c.getTargetMs());
                long used = found.stream().filter(Found::used).mapToLong(Found::durationMs).sum();
                if (used == 0) {
                    notes.add("找到的每一段都比目标时长长，请把目标时长调大。");
                } else if (used < c.getTargetMs() * 8 / 10) {
                    notes.add("合适的素材只够剪 " + used / 1000 + " 秒，没有用无关内容凑时长。");
                }
            }
            c.recordFound(mapper.writeValueAsString(found), mapper.writeValueAsString(tools.calls()),
                    String.join("\n", notes), System.currentTimeMillis() - t0);
            log.info("compilation {} ({}): {} parts seen, {} fit the topic, {} tool calls, {} ms", id, c.getMode(),
                    tools.seen().size(), found.size(), tools.calls().size(), c.getFindMillis());
            if (found.stream().noneMatch(Found::used)) {
                c.markDone(0);
                compilations.save(c);
                return;
            }
            compilations.save(c);
        } catch (Exception e) {
            if (jobs.stopping()) {
                log.info("compilation {} interrupted by shutdown, resumes at the next start", id);
                return;
            }
            log.error("compilation {} failed while searching", id, e);
            c.markFailed(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            compilations.save(c);
            return;
        }
        Jobs.resume(0, () -> renderer.run(id), m -> {
            c.markFailed(m);
            compilations.save(c);
        });
    }

    static String scorePrompt(String topic, List<Row> rows) {
        StringBuilder sb = new StringBuilder("合集主题：").append(topic).append("\n\n候选片段：\n");
        for (Row r : rows) {
            sb.append("【").append(r.id()).append("】来源：").append(r.videoTitle()).append("\n总结：").append(r.summary())
                    .append("\n原文：").append(r.text()).append("\n\n");
        }
        return sb.toString();
    }
}
