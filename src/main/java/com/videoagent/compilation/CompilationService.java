package com.videoagent.compilation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.AppProperties;
import com.videoagent.analysis.AnalysisStatus;
import com.videoagent.jobs.Jobs;
import java.nio.file.Files;
import com.videoagent.library.LibraryIndexRepository;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CompilationService {

    private static final Logger log = LoggerFactory.getLogger(CompilationService.class);

    private final CompilationRepository compilations;
    private final LibraryIndexRepository indexes;
    private final MaterialModel model;
    private final CompilationFinder finder;
    private final CompilationRenderer renderer;
    private final ObjectMapper mapper;
    private final Path root;

    public CompilationService(CompilationRepository compilations, LibraryIndexRepository indexes, MaterialModel model,
                              CompilationFinder finder, CompilationRenderer renderer, ObjectMapper mapper, AppProperties props) {
        this.compilations = compilations;
        this.indexes = indexes;
        this.model = model;
        this.finder = finder;
        this.renderer = renderer;
        this.mapper = mapper;
        this.root = CompilationRenderer.root(props);
    }

    /** targetSeconds = null only looks for the material; videoIds = null or empty uses the whole library. */
    public Compilation start(String topic, Integer targetSeconds, Compilation.Mode mode, List<Long> videoIds) {
        if (topic == null || topic.isBlank() || topic.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "topic must have 1 to 200 characters");
        }
        if (targetSeconds != null && (targetSeconds < 10 || targetSeconds > 600)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "targetSeconds must be between 10 and 600");
        }
        List<Long> only = videoIds == null || videoIds.isEmpty() ? null : videoIds.stream().distinct().toList();
        if (only != null && indexes.findAllById(only).stream().filter(i -> i.getStatus() == AnalysisStatus.DONE).count() < only.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "every chosen video must be in the library");
        }
        if (!model.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "LLM is not configured: set LLM_API_KEY");
        }
        Compilation c = compilations.save(new Compilation(topic.strip(),
                mode == null ? Compilation.Mode.ONCE : mode, targetSeconds == null ? null : targetSeconds * 1000L, only));
        Jobs.submit(() -> finder.run(c.getId()), m -> markFailed(c, m));
        return c;
    }

    public List<CompilationDto> list() {
        return compilations.findTop20ByOrderByIdDesc().stream().map(this::toDto).toList();
    }

    public Compilation find(Long id) {
        return compilations.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "compilation not found"));
    }

    /** The file name comes from the row's id, never from the URL. */
    public Path file(Long id, String extension) {
        Compilation c = find(id);
        Path file = root.resolve(c.getId() + "." + extension);
        if (c.getStatus() != AnalysisStatus.DONE || !Files.exists(file)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "there is no video for this compilation");
        }
        return file;
    }

    public CompilationDto toDto(Compilation c) {
        String base = c.getStatus() == AnalysisStatus.DONE && c.getPiecesJson() != null ? "/api/compilations/" + c.getId() : null;
        return new CompilationDto(c.getId(), c.getTopic(), c.getMode(), c.getTargetMs(), c.getVideoIds(), c.getStatus(),
                read(c.getFoundJson(), new TypeReference<>() { }), read(c.getPiecesJson(), new TypeReference<>() { }),
                read(c.getToolLogJson(), new TypeReference<>() { }), c.getNote(), c.getErrorMessage(), c.getTotalMs(),
                c.getFindMillis(), c.getRenderMillis(), base == null ? null : base + "/video",
                base == null ? null : base + "/subtitles.vtt", base == null ? null : base + "/subtitles.srt", c.getCreatedAt());
    }

    private <T> T read(String json, TypeReference<T> type) {
        try {
            return json == null ? null : mapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void resumeInterruptedJobs() {
        for (Compilation c : compilations.findByStatus(AnalysisStatus.RUNNING)) {
            log.info("resuming compilation {} after {} attempts", c.getId(), c.getAttempts());
            boolean searched = c.getFoundJson() != null;
            Jobs.resume(c.getAttempts(), () -> {
                if (searched) renderer.run(c.getId());
                else finder.run(c.getId());
            }, m -> markFailed(c, m));
        }
    }

    private void markFailed(Compilation c, String message) {
        c.markFailed(message);
        compilations.save(c);
    }
}
