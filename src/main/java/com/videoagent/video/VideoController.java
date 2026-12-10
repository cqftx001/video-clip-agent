package com.videoagent.video;

import com.videoagent.transcript.SegmentDto;
import com.videoagent.transcript.TranscriptService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/videos")
public class VideoController {

    private final VideoService videoService;
    private final TranscriptService transcriptService;

    public VideoController(VideoService videoService, TranscriptService transcriptService) {
        this.videoService = videoService;
        this.transcriptService = transcriptService;
    }

    /** Upload a video, optionally with an .srt subtitle file. Processing continues in the background. */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<VideoDto> upload(@RequestParam("file") MultipartFile file,
                                           @RequestParam(value = "subtitle", required = false) MultipartFile subtitle,
                                           @RequestParam(value = "language", required = false) String language)
            throws IOException {
        VideoAsset video = videoService.upload(file, subtitle, language);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(VideoDto.from(video));
    }

    /** M3: import by link. Body: {"url": "https://.../talk.mp4", "subtitleUrl": "https://.../talk.srt" (optional)} */
    @PostMapping(path = "/import", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<VideoDto> importLink(@RequestBody ImportRequest request) throws IOException {
        VideoAsset video = videoService.importLink(request.url(), request.subtitleUrl());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(VideoDto.from(video));
    }

    public record ImportRequest(String url, String subtitleUrl) {
    }

    @GetMapping
    public List<VideoDto> list() {
        return videoService.list().stream().map(VideoDto::from).toList();
    }

    /** The page polls this until status is READY or FAILED. */
    @GetMapping("/{id}")
    public VideoDto get(@PathVariable Long id) {
        return VideoDto.from(videoService.get(id));
    }

    @GetMapping("/{id}/segments")
    public List<SegmentDto> segments(@PathVariable Long id) {
        videoService.get(id); // 404 if the video does not exist
        return transcriptService.listSegments(id);
    }

    @PostMapping("/{id}/retry")
    public ResponseEntity<VideoDto> retry(@PathVariable Long id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(VideoDto.from(videoService.retry(id)));
    }

    /**
     * Streams the video file. Returning a Resource lets Spring MVC handle HTTP Range requests
     * (206 Partial Content), which the browser needs to seek to a timestamp without downloading everything.
     */
    @GetMapping("/{id}/stream")
    public ResponseEntity<Resource> stream(@PathVariable Long id) {
        VideoAsset video = videoService.get(id);
        Path path = Path.of(video.getFilePath());
        if (!Files.exists(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "video file missing on disk");
        }
        Resource resource = new FileSystemResource(path);
        MediaType type = MediaTypeFactory.getMediaType(resource).orElse(MediaType.APPLICATION_OCTET_STREAM);
        return ResponseEntity.ok().contentType(type).body(resource);
    }
}
