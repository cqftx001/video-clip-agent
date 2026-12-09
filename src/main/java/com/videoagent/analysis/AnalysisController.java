package com.videoagent.analysis;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/videos/{videoId}/analysis")
public class AnalysisController {

    private final AnalysisService service;

    public AnalysisController(AnalysisService service) {
        this.service = service;
    }

    /** Start a new analysis (202). The page then polls GET until status is DONE or FAILED. */
    @PostMapping
    public ResponseEntity<AnalysisDto> start(@PathVariable Long videoId) {
        VideoAnalysis a = service.start(videoId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(service.toDto(a));
    }

    @GetMapping
    public AnalysisDto latest(@PathVariable Long videoId) {
        return service.latest(videoId);
    }
}
