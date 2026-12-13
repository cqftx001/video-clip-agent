package com.videoagent.compilation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.AppProperties;
import com.videoagent.clip.ClipDto.PieceDto;
import com.videoagent.clip.ClipPlanValidator;
import com.videoagent.clip.ClipProcessor;
import com.videoagent.clip.ClipTimeline;
import com.videoagent.compilation.CompilationDto.Piece;
import com.videoagent.compilation.MaterialPicker.Found;
import com.videoagent.jobs.JobPools;
import com.videoagent.jobs.Jobs;
import com.videoagent.media.MediaTools;
import com.videoagent.media.PauseFinder;
import com.videoagent.transcript.TranscriptSegment;
import com.videoagent.transcript.TranscriptSegmentRepository;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/** Second step: move the cuts into pauses, join the parts of all videos with ffmpeg, write the subtitles. */
@Component
public class CompilationRenderer {

    private static final Logger log = LoggerFactory.getLogger(CompilationRenderer.class);
    private static final int LONG_SIDE = 1280;
    private static final int SHORT_SIDE = 720;

    private final CompilationRepository compilations;
    private final VideoAssetRepository videos;
    private final TranscriptSegmentRepository segments;
    private final MediaTools mediaTools;
    private final PauseFinder pauseFinder;
    private final ObjectMapper mapper;
    private final AppProperties.Clip settings;
    private final Jobs jobs;
    private final Path root;

    public CompilationRenderer(CompilationRepository compilations, VideoAssetRepository videos,
                               TranscriptSegmentRepository segments, MediaTools mediaTools, PauseFinder pauseFinder,
                               ObjectMapper mapper, AppProperties props, Jobs jobs) {
        this.compilations = compilations;
        this.videos = videos;
        this.segments = segments;
        this.mediaTools = mediaTools;
        this.pauseFinder = pauseFinder;
        this.mapper = mapper;
        this.settings = props.clip();
        this.jobs = jobs;
        this.root = root(props);
    }

    /** Compilation 3 is written to {storage}/compilations/3.mp4, 3.srt, 3.vtt. */
    static Path root(AppProperties props) {
        return Path.of(props.storageDir()).toAbsolutePath().resolve("compilations");
    }

    @Async(JobPools.MEDIA)
    public void run(Long id) {
        Compilation c = compilations.findById(id).orElse(null);
        if (c == null) return;
        long t0 = System.currentTimeMillis();
        try {
            c.countAttempt();
            compilations.save(c);
            List<Found> found = mapper.readValue(c.getFoundJson(), new TypeReference<>() { });

            List<Piece> pieces = new ArrayList<>();
            List<MediaTools.Part> parts = new ArrayList<>();
            List<ClipTimeline.Cue> cues = new ArrayList<>();
            long portraitMs = 0;
            long clipTime = 0;
            for (Map.Entry<Long, List<ClipPlanValidator.Piece>> e : MaterialPicker.pieces(found).entrySet()) {
                VideoAsset video = videos.findById(e.getKey()).orElseThrow();
                Path file = Path.of(video.getFilePath());
                boolean audio = mediaTools.hasAudio(file);
                boolean portrait = mediaTools.isPortrait(file);
                List<TranscriptSegment> transcript = segments.findByVideoIdOrderBySeq(video.getId());
                long duration = video.getDurationMs() == null ? Long.MAX_VALUE : video.getDurationMs();
                for (PieceDto p : ClipProcessor.snapPieces(e.getValue(), audio ? pauseFinder.find(file) : List.of(),
                        settings.snapOutwardMs(), settings.snapInwardMs(), duration)) {
                    long length = p.cutEndMs() - p.cutStartMs();
                    pieces.add(new Piece(video.getId(), video.getTitle(), p.from(), p.to(), p.cutStartMs(), p.cutEndMs(),
                            clipTime, p.reason()));
                    parts.add(new MediaTools.Part(file, p.cutStartMs(), p.cutEndMs(), audio));
                    for (ClipTimeline.Cue q : ClipTimeline.subtitles(
                            List.of(new ClipTimeline.Cut(p.cutStartMs(), p.cutEndMs())), transcript)) {
                        cues.add(new ClipTimeline.Cue(clipTime + q.startMs(), clipTime + q.endMs(), q.text()));
                    }
                    if (portrait) portraitMs += length;
                    clipTime += length;
                }
            }
            if (parts.isEmpty()) throw new IllegalStateException("All parts were too short after snapping.");
            c.recordPieces(mapper.writeValueAsString(pieces), clipTime);

            Files.createDirectories(root);
            boolean upright = portraitMs * 2 > clipTime; // the shape most of the material has
            mediaTools.renderParts(parts, upright ? SHORT_SIDE : LONG_SIDE, upright ? LONG_SIDE : SHORT_SIDE,
                    root.resolve(id + ".mp4"));
            Files.writeString(root.resolve(id + ".srt"), ClipTimeline.toSrt(cues), StandardCharsets.UTF_8);
            Files.writeString(root.resolve(id + ".vtt"), ClipTimeline.toVtt(cues), StandardCharsets.UTF_8);

            c.markDone(System.currentTimeMillis() - t0);
            compilations.save(c);
            log.info("compilation {} rendered: {} pieces, {} ms long, took {} ms", id, pieces.size(), clipTime, c.getRenderMillis());
        } catch (Exception e) {
            if (jobs.stopping()) {
                log.info("compilation {} interrupted by shutdown, resumes at the next start", id);
                return;
            }
            log.error("compilation {} failed while rendering", id, e);
            c.markFailed(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            compilations.save(c);
        }
    }
}
