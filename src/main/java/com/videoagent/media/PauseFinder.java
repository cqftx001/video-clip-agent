package com.videoagent.media;

import com.videoagent.AppProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Pauses from ffmpeg silencedetect, plus VAD pauses when the tool is configured. Both, not one or the other:
 * VAD finds pauses under background music, but it pads speech and merged a 0.23 s pause in clean speech that
 * silencedetect found (real retest: a clip that had 2/2 cuts in pauses dropped to 0/2 with VAD alone).
 */
@Component
public class PauseFinder {

    private static final Logger log = LoggerFactory.getLogger(PauseFinder.class);

    private final MediaTools mediaTools;
    private final AppProperties.Clip settings;

    public PauseFinder(MediaTools mediaTools, AppProperties props) {
        this.mediaTools = mediaTools;
        this.settings = props.clip();
    }

    /** All pauses of a video as [startMs, endMs]. */
    public List<long[]> find(Path source) throws IOException {
        List<long[]> pauses = new ArrayList<>(
                mediaTools.detectSilences(source, settings.silenceNoise(), settings.silenceMinSeconds()));
        String cmd = settings.vadCommand();
        String model = settings.vadModel();
        if (cmd != null && !cmd.isBlank() && model != null && Files.exists(Path.of(model))) {
            try {
                pauses.addAll(mediaTools.detectPausesByVad(source, cmd, model, settings.silenceMinSeconds()));
            } catch (Exception e) {
                log.warn("VAD failed ({}), using silencedetect only", e.getMessage());
            }
        }
        return pauses;
    }
}
