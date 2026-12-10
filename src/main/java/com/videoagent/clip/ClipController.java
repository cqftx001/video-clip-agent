package com.videoagent.clip;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/videos/{videoId}/clips")
public class ClipController {

    public record ClipRequest(Integer targetSeconds, String goal) {
    }

    private final ClipService service;

    public ClipController(ClipService service) {
        this.service = service;
    }

    /** Start a clip job (202); the page polls GET /clips/{id} until DONE or FAILED. */
    @PostMapping
    public ResponseEntity<ClipDto> start(@PathVariable Long videoId, @RequestBody ClipRequest request) {
        int target = request.targetSeconds() == null ? 60 : request.targetSeconds();
        ClipJob job = service.start(videoId, target, request.goal());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(service.toDto(job));
    }

    @GetMapping
    public List<ClipDto> list(@PathVariable Long videoId) {
        return service.list(videoId);
    }

    @GetMapping("/{clipId}")
    public ClipDto one(@PathVariable Long videoId, @PathVariable Long clipId) {
        return service.toDto(service.find(videoId, clipId));
    }

    /** The clip itself; a Resource body gives Range / 206 support for seeking, like the original video. */
    @GetMapping("/{clipId}/video")
    public ResponseEntity<Resource> video(@PathVariable Long videoId, @PathVariable Long clipId) {
        Path file = existing(service.file(service.find(videoId, clipId), "mp4"));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("video/mp4")).body(new FileSystemResource(file));
    }

    @GetMapping("/{clipId}/subtitles.vtt")
    public ResponseEntity<Resource> vtt(@PathVariable Long videoId, @PathVariable Long clipId) {
        Path file = existing(service.file(service.find(videoId, clipId), "vtt"));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/vtt;charset=UTF-8"))
                .body(new FileSystemResource(file));
    }

    @GetMapping("/{clipId}/subtitles.srt")
    public ResponseEntity<Resource> srt(@PathVariable Long videoId, @PathVariable Long clipId) {
        Path file = existing(service.file(service.find(videoId, clipId), "srt"));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/x-subrip;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"clip-" + clipId + ".srt\"")
                .body(new FileSystemResource(file));
    }

    private static Path existing(Path file) {
        if (!Files.exists(file)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "clip file missing on disk");
        return file;
    }
}
