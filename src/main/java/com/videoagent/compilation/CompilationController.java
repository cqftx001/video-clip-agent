package com.videoagent.compilation;

import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/compilations")
public class CompilationController {

    public record Request(String topic, Integer targetSeconds, Compilation.Mode mode, List<Long> videoIds) {
    }

    private final CompilationService service;

    public CompilationController(CompilationService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public CompilationDto start(@RequestBody Request r) {
        return service.toDto(service.start(r.topic(), r.targetSeconds(), r.mode(), r.videoIds()));
    }

    @GetMapping
    public List<CompilationDto> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    public CompilationDto one(@PathVariable Long id) {
        return service.toDto(service.find(id));
    }

    @GetMapping("/{id}/video")
    public ResponseEntity<Resource> video(@PathVariable Long id) {
        return file(id, "mp4", "video/mp4");
    }

    @GetMapping("/{id}/subtitles.vtt")
    public ResponseEntity<Resource> vtt(@PathVariable Long id) {
        return file(id, "vtt", "text/vtt;charset=UTF-8");
    }

    @GetMapping("/{id}/subtitles.srt")
    public ResponseEntity<Resource> srt(@PathVariable Long id) {
        return file(id, "srt", "application/x-subrip;charset=UTF-8");
    }

    /** A Resource body gives Range / 206 support, which the player needs to seek. */
    private ResponseEntity<Resource> file(Long id, String extension, String type) {
        ResponseEntity.BodyBuilder response = ResponseEntity.ok().contentType(MediaType.parseMediaType(type));
        if (extension.equals("srt")) {
            response.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"compilation-" + id + ".srt\"");
        }
        return response.body(new FileSystemResource(service.file(id, extension)));
    }
}
