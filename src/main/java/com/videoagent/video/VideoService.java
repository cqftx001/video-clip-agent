package com.videoagent.video;

import com.videoagent.AppProperties;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
public class VideoService {

    private static final Logger log = LoggerFactory.getLogger(VideoService.class);
    private static final Set<String> VIDEO_EXTENSIONS = Set.of("mp4", "m4v", "mov", "webm");

    private final VideoAssetRepository repository;
    private final VideoProcessor processor;
    private final LinkDownloader linkDownloader;
    private final Path storageDir;

    public VideoService(VideoAssetRepository repository, VideoProcessor processor, LinkDownloader linkDownloader,
                        AppProperties props) {
        this.repository = repository;
        this.processor = processor;
        this.linkDownloader = linkDownloader;
        this.storageDir = Path.of(props.storageDir()).toAbsolutePath();
    }

    /**
     * M3: import a direct video link (https URL of the file itself), optionally with an .srt link.
     * Only the URL is checked here; the download runs in the background job, like transcription.
     */
    public VideoAsset importLink(String url, String subtitleUrl) throws IOException {
        URI uri = checked(url);
        boolean hasSubtitle = subtitleUrl != null && !subtitleUrl.isBlank();
        if (hasSubtitle) checked(subtitleUrl);

        String name = fileNameOf(uri);
        String ext = extensionOf(name);
        if (!VIDEO_EXTENSIONS.contains(ext)) ext = "mp4"; // links often have no extension; ffprobe checks later

        VideoAsset video = new VideoAsset();
        video.setTitle(name.isBlank() ? uri.getHost() : name);
        video.setSource(uri.toString());
        video.setSubtitleUrl(hasSubtitle ? subtitleUrl.trim() : null);
        video.setStatus(VideoStatus.UPLOADED);
        video.setFilePath("pending");
        video = repository.save(video);

        Files.createDirectories(storageDir);
        video.setFilePath(storageDir.resolve(video.getId() + "." + ext).toString());
        if (hasSubtitle) video.setSubtitlePath(storageDir.resolve(video.getId() + ".srt").toString());
        video = repository.save(video);

        processor.process(video.getId()); // downloads, then the same steps as an upload
        return video;
    }

    private URI checked(String url) {
        try {
            return linkDownloader.checkUrl(url);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private static String fileNameOf(URI uri) {
        String path = uri.getPath() == null ? "" : uri.getPath();
        String last = path.substring(path.lastIndexOf('/') + 1);
        return URLDecoder.decode(last, StandardCharsets.UTF_8);
    }

    public VideoAsset upload(MultipartFile file, MultipartFile subtitle) throws IOException {
        return upload(file, subtitle, null);
    }

    private static final Set<String> LANGUAGES = Set.of("zh", "en", "auto");

    public VideoAsset upload(MultipartFile file, MultipartFile subtitle, String language) throws IOException {
        if (language != null && !language.isBlank() && !LANGUAGES.contains(language)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "language must be zh, en or auto");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "video file is required");
        }
        String ext = extensionOf(file.getOriginalFilename());
        if (!VIDEO_EXTENSIONS.contains(ext)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unsupported video type: ." + ext);
        }
        boolean hasSubtitle = subtitle != null && !subtitle.isEmpty();
        if (hasSubtitle && !"srt".equals(extensionOf(subtitle.getOriginalFilename()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "subtitle must be a .srt file");
        }

        // Save the row first to get an ID, then name the files after the ID.
        VideoAsset video = new VideoAsset();
        video.setTitle(file.getOriginalFilename());
        video.setSource("upload");
        video.setLanguage(language == null || language.isBlank() ? null : language);
        video.setContentType(file.getContentType());
        video.setStatus(VideoStatus.UPLOADED);
        video.setFilePath("pending");
        video = repository.save(video);

        Files.createDirectories(storageDir);
        Path videoPath = storageDir.resolve(video.getId() + "." + ext);
        copy(file, videoPath);
        video.setFilePath(videoPath.toString());
        if (hasSubtitle) {
            Path srtPath = storageDir.resolve(video.getId() + ".srt");
            copy(subtitle, srtPath);
            video.setSubtitlePath(srtPath.toString());
        }
        video = repository.save(video);

        processor.process(video.getId()); // returns immediately (@Async)
        return video;
    }

    public VideoAsset retry(Long id) {
        VideoAsset video = get(id);
        if (video.getStatus() == VideoStatus.PROCESSING || video.getStatus() == VideoStatus.UPLOADED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "video is still processing");
        }
        video.setStatus(VideoStatus.UPLOADED);
        video.setErrorMessage(null);
        video = repository.save(video);
        processor.process(id);
        return video;
    }

    public VideoAsset get(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "video " + id + " not found"));
    }

    public List<VideoAsset> list() {
        return repository.findAllByOrderByIdDesc();
    }

    /**
     * Jobs live only in memory, so a restart kills any job that was running.
     * Mark those rows FAILED so the user sees it and can press retry instead of waiting forever.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void markInterruptedJobs() {
        List<VideoAsset> stuck = repository.findByStatusIn(List.of(VideoStatus.UPLOADED, VideoStatus.PROCESSING));
        for (VideoAsset v : stuck) {
            v.setStatus(VideoStatus.FAILED);
            v.setErrorMessage("Interrupted by a server restart, please retry.");
            repository.save(v);
        }
        if (!stuck.isEmpty()) log.info("marked {} interrupted jobs as FAILED", stuck.size());
    }

    private static void copy(MultipartFile file, Path target) throws IOException {
        try (InputStream in = file.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String extensionOf(String filename) {
        if (filename == null || !filename.contains(".")) return "";
        return filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }
}
