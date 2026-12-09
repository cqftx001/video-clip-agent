package com.videoagent.analysis;

import com.videoagent.AppProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/videos/{videoId}")
public class AnalysisController {

    private final AnalysisService service;
    private final FrameObservationRepository observationRepository;
    private final Path framesRoot;

    public AnalysisController(AnalysisService service, FrameObservationRepository observationRepository,
                              AppProperties props) {
        this.service = service;
        this.observationRepository = observationRepository;
        this.framesRoot = AnalysisProcessor.framesRoot(props);
    }

    /**
     * Start a new analysis (202). mode = transcript-only (default, M2 baseline) or agent (M3, with tools).
     * The page then polls GET until status is DONE or FAILED.
     */
    @PostMapping("/analysis")
    public ResponseEntity<AnalysisDto> start(@PathVariable Long videoId,
                                             @RequestParam(defaultValue = "transcript-only") String mode) {
        VideoAnalysis a = service.start(videoId, mode);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(service.toDto(a));
    }

    @GetMapping("/analysis")
    public AnalysisDto latest(@PathVariable Long videoId) {
        return service.latest(videoId);
    }

    /** All runs, newest first, so baseline and agent results of the same video can be compared. */
    @GetMapping("/analyses")
    public List<AnalysisDto.RunSummary> runs(@PathVariable Long videoId) {
        return service.runs(videoId);
    }

    @GetMapping("/analyses/{analysisId}")
    public AnalysisDto one(@PathVariable Long videoId, @PathVariable Long analysisId) {
        return service.one(videoId, analysisId);
    }

    /**
     * One frame image of an observation. The path is built from DB values only (analysis ID, "V1", a
     * number checked against the stored frame count), never from a file name in the URL.
     */
    @GetMapping("/analyses/{analysisId}/frames/{obsKey}/{index}")
    public ResponseEntity<Resource> frame(@PathVariable Long videoId, @PathVariable Long analysisId,
                                          @PathVariable String obsKey, @PathVariable int index) {
        service.find(videoId, analysisId);
        FrameObservation o = observationRepository.findByAnalysisIdAndObsKey(analysisId, obsKey)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "observation not found"));
        int frames = o.getFrameTimesMs() == null || o.getFrameTimesMs().isBlank() ? 0 : o.getFrameTimesMs().split(",").length;
        if (index < 1 || index > frames) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "frame not found");
        Path file = VideoTools.frameFile(framesRoot.resolve(String.valueOf(analysisId)), o.getObsKey(), index);
        if (!Files.exists(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "frame file missing");
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).body(new FileSystemResource(file));
    }
}
