package com.videoagent.media;

import java.util.concurrent.CompletableFuture;
import com.videoagent.AppProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Thin wrapper around the ffprobe / ffmpeg command line tools. */
@Component
public class MediaTools {

    private static final Logger log = LoggerFactory.getLogger(MediaTools.class);

    private final AppProperties props;

    public MediaTools(AppProperties props) {
        this.props = props;
    }

    /** Returns the video duration in ms, or null if ffprobe is missing or cannot read the file. */
    public Long probeDurationMs(Path video) {
        try {
            String out = run(List.of(props.ffprobePath(), "-v", "error",
                    "-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1",
                    video.toString()), 60);
            return Math.round(Double.parseDouble(out.strip()) * 1000);
        } catch (Exception e) {
            log.warn("ffprobe failed for {}: {}", video, e.getMessage());
            return null;
        }
    }

    /**
     * Extracts the audio track as mono 16 kHz 32 kbps MP3. Speech stays clear and one hour
     * is about 14 MB, which fits the 25 MB ASR upload limit for videos up to ~100 minutes.
     */
    public void extractAudio(Path video, Path mp3Out) throws IOException {
        run(List.of(props.ffmpegPath(), "-y", "-v", "error", "-i", video.toString(),
                "-vn", "-ac", "1", "-ar", "16000", "-b:a", "32k", mp3Out.toString()), 30 * 60);
    }

    /**
     * M3: grabs one frame at timeMs as a JPEG, scaled to 768 px wide (enough for slides / UI text,
     * and keeps the image the vision model has to read small). "-ss" before "-i" seeks fast.
     */
    public void extractFrame(Path video, long timeMs, Path jpgOut) throws IOException {
        run(List.of(props.ffmpegPath(), "-y", "-v", "error", "-ss", String.format("%.3f", timeMs / 1000.0),
                "-i", video.toString(), "-frames:v", "1", "-vf", "scale=768:-2", "-q:v", "4",
                jpgOut.toString()), 60);
    }

    /** True if the file has at least one audio stream (a screen recording without sound has none). */
    public boolean hasAudio(Path video) throws IOException {
        String out = run(List.of(props.ffprobePath(), "-v", "error", "-select_streams", "a",
                "-show_entries", "stream=index", "-of", "csv=p=0", video.toString()), 60);
        return !out.isBlank();
    }

    /**
     * M4: the quiet parts of the audio as [startMs, endMs] pairs, from ffmpeg's silencedetect filter.
     * One pass over the audio only (-vn), so it is fast even for long videos.
     */
    public List<long[]> detectSilences(Path video, String noise, double minSeconds) throws IOException {
        String out = run(List.of(props.ffmpegPath(), "-hide_banner", "-nostats", "-i", video.toString(), "-vn",
                "-af", "silencedetect=noise=" + noise + ":d=" + minSeconds, "-f", "null", "-"), 30 * 60);
        return parseSilences(out, probeDurationMs(video));
    }

    /**
     * M4: pauses = gaps between speech, found by a voice-activity detector (silero VAD, run through whisper.cpp's
     * `whisper-vad-speech-segments` tool). Unlike silencedetect this ignores background music: on a stand-up clip
     * with music under it, silencedetect found 2 pauses in 147 s and the VAD found 15.
     */
    public List<long[]> detectPausesByVad(Path video, String vadCommand, String vadModel, double minSeconds)
            throws IOException {
        Path wav = Files.createTempFile("vad-", ".wav");
        try {
            run(List.of(props.ffmpegPath(), "-y", "-v", "error", "-i", video.toString(), "-vn", "-ac", "1",
                    "-ar", "16000", "-c:a", "pcm_s16le", wav.toString()), 30 * 60);
            String out = run(List.of(vadCommand, "-vm", vadModel, "-f", wav.toString(), "-np"), 30 * 60);
            return pausesBetween(parseSpeechSegments(out), probeDurationMs(video), Math.round(minSeconds * 1000));
        } finally {
            Files.deleteIfExists(wav);
        }
    }

    /** "Speech segment 3: start = 1258.00, end = 2857.00" — the tool prints times in 10 ms units. */
    static List<long[]> parseSpeechSegments(String output) {
        List<long[]> speech = new ArrayList<>();
        Matcher m = SPEECH.matcher(output);
        while (m.find()) {
            speech.add(new long[] {Math.round(Double.parseDouble(m.group(1)) * 10),
                    Math.round(Double.parseDouble(m.group(2)) * 10)});
        }
        return speech;
    }

    private static final Pattern SPEECH = Pattern.compile("start\\s*=\\s*([\\d.]+)\\s*,\\s*end\\s*=\\s*([\\d.]+)");

    /** The gaps between speech segments (and before the first / after the last) that are at least minMs long. */
    static List<long[]> pausesBetween(List<long[]> speech, Long durationMs, long minMs) {
        List<long[]> pauses = new ArrayList<>();
        long previousEnd = 0;
        for (long[] s : speech) {
            if (s[0] - previousEnd >= minMs) pauses.add(new long[] {previousEnd, s[0]});
            previousEnd = Math.max(previousEnd, s[1]);
        }
        if (durationMs != null && durationMs - previousEnd >= minMs) pauses.add(new long[] {previousEnd, durationMs});
        return pauses;
    }

    /** Parses "silence_start: 1.23" / "silence_end: 2.5 | silence_duration: ..." lines. */
    static List<long[]> parseSilences(String ffmpegOutput, Long durationMs) {
        List<long[]> result = new ArrayList<>();
        Long start = null;
        for (String line : ffmpegOutput.split("\n")) {
            int i = line.indexOf("silence_start:");
            int j = line.indexOf("silence_end:");
            if (i >= 0) {
                start = seconds(line.substring(i + "silence_start:".length()));
            } else if (j >= 0 && start != null) {
                String rest = line.substring(j + "silence_end:".length());
                int bar = rest.indexOf('|');
                result.add(new long[] {Math.max(0, start), seconds(bar >= 0 ? rest.substring(0, bar) : rest)});
                start = null;
            }
        }
        // Silence that runs to the end of the file has a start but no end line.
        if (start != null && durationMs != null) result.add(new long[] {Math.max(0, start), durationMs});
        return result;
    }

    private static long seconds(String text) {
        return Math.round(Double.parseDouble(text.strip()) * 1000);
    }

    /**
     * M4: cuts the given [startMs, endMs] pieces out of the video and joins them in order, re-encoding once
     * (H.264 + AAC). Re-encoding is slower than stream copy but cuts exactly where we ask; stream copy can
     * only cut on keyframes, which can be seconds away.
     */
    public void renderClip(Path video, List<long[]> pieces, boolean withAudio, Path mp4Out) throws IOException {
        List<String> cmd = new ArrayList<>(List.of(props.ffmpegPath(), "-y", "-v", "error", "-i", video.toString(),
                "-filter_complex", concatFilter(pieces, withAudio), "-map", "[outv]"));
        if (withAudio) cmd.addAll(List.of("-map", "[outa]", "-c:a", "aac", "-b:a", "128k"));
        cmd.addAll(List.of("-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
                "-movflags", "+faststart", mp4Out.toString()));
        run(cmd, 60 * 60);
    }

    /**
     * For two pieces with audio:
     * [0:v]trim=start=1.000:end=4.500,setpts=PTS-STARTPTS[v0];[0:a]atrim=...,asetpts=PTS-STARTPTS[a0];...
     * [v0][a0][v1][a1]concat=n=2:v=1:a=1[outv][outa]
     * setpts resets each piece's clock to 0 so concat can put them back to back.
     */
    static String concatFilter(List<long[]> pieces, boolean withAudio) {
        StringBuilder sb = new StringBuilder();
        StringBuilder inputs = new StringBuilder();
        for (int k = 0; k < pieces.size(); k++) {
            String range = String.format(java.util.Locale.ROOT, "start=%.3f:end=%.3f",
                    pieces.get(k)[0] / 1000.0, pieces.get(k)[1] / 1000.0);
            sb.append("[0:v]trim=").append(range).append(",setpts=PTS-STARTPTS[v").append(k).append("];");
            inputs.append("[v").append(k).append(']');
            if (withAudio) {
                sb.append("[0:a]atrim=").append(range).append(",asetpts=PTS-STARTPTS[a").append(k).append("];");
                inputs.append("[a").append(k).append(']');
            }
        }
        sb.append(inputs).append("concat=n=").append(pieces.size()).append(":v=1:a=").append(withAudio ? 1 : 0)
                .append("[outv]").append(withAudio ? "[outa]" : "");
        return sb.toString();
    }

    /** A part of one video file. */
    public record Part(Path file, long startMs, long endMs, boolean hasAudio) {
    }

    /**
     * Joins parts of different videos. concat only accepts inputs with the same size, frame rate and sample rate,
     * so each part is scaled into width × height (black bars instead of distortion), 30 fps, 44.1 kHz stereo.
     */
    public void renderParts(List<Part> parts, int width, int height, Path mp4Out) throws IOException {
        List<String> cmd = new ArrayList<>(List.of(props.ffmpegPath(), "-y", "-v", "error"));
        for (Part p : parts) {
            // -ss before -i jumps there without decoding what comes before; still exact, because we re-encode.
            cmd.addAll(List.of("-ss", sec(p.startMs()), "-t", sec(p.endMs() - p.startMs()), "-i", p.file().toString()));
        }
        cmd.addAll(List.of("-filter_complex", partsFilter(parts, width, height), "-map", "[outv]", "-map", "[outa]",
                "-c:a", "aac", "-b:a", "128k", "-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
                "-movflags", "+faststart", mp4Out.toString()));
        run(cmd, 60 * 60);
    }

    static String partsFilter(List<Part> parts, int width, int height) {
        String size = width + ":" + height;
        StringBuilder sb = new StringBuilder();
        StringBuilder inputs = new StringBuilder();
        for (int k = 0; k < parts.size(); k++) {
            sb.append('[').append(k).append(":v:0]scale=").append(size).append(":force_original_aspect_ratio=decrease,pad=")
                    .append(size).append(":(ow-iw)/2:(oh-ih)/2,setsar=1,fps=30,format=yuv420p,setpts=PTS-STARTPTS[v")
                    .append(k).append("];");
            if (parts.get(k).hasAudio()) {
                sb.append('[').append(k).append(":a:0]aresample=44100,aformat=channel_layouts=stereo,asetpts=PTS-STARTPTS[a");
            } else {
                sb.append("anullsrc=r=44100:cl=stereo,atrim=duration=")
                        .append(sec(parts.get(k).endMs() - parts.get(k).startMs())).append("[a");
            }
            sb.append(k).append("];");
            inputs.append("[v").append(k).append("][a").append(k).append(']');
        }
        return sb.append(inputs).append("concat=n=").append(parts.size()).append(":v=1:a=1[outv][outa]").toString();
    }

    private static String sec(long ms) {
        return String.format(java.util.Locale.ROOT, "%.3f", ms / 1000.0);
    }

    /** True if the picture is higher than wide. Phones store such a video lying down plus a rotation of 90 degrees. */
    public boolean isPortrait(Path video) throws IOException {
        String out = run(List.of(props.ffprobePath(), "-v", "error", "-select_streams", "v:0",
                "-show_entries", "stream=width,height:stream_side_data=rotation", "-of", "default=noprint_wrappers=1",
                video.toString()), 60);
        java.util.Map<String, Integer> v = new java.util.HashMap<>();
        for (String line : out.split("\n")) {
            String[] kv = line.strip().split("=");
            if (kv.length == 2 && kv[1].matches("-?\\d+")) v.put(kv[0], Integer.parseInt(kv[1]));
        }
        boolean turned = Math.abs(v.getOrDefault("rotation", 0)) % 180 == 90;
        return (v.getOrDefault("height", 0) > v.getOrDefault("width", 0)) != turned;
    }

    String run(List<String> command, int timeoutSeconds) throws IOException {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        // Reading the output blocks until the process ends, so the time limit has to run beside it.
        CompletableFuture<Void> killer = CompletableFuture.runAsync(p::destroyForcibly,
                CompletableFuture.delayedExecutor(timeoutSeconds, TimeUnit.SECONDS));
        try {
            byte[] output = p.getInputStream().readAllBytes();
            p.waitFor();
            if (!killer.cancel(false)) throw new IOException("timed out: " + command.get(0));
            String text = new String(output, StandardCharsets.UTF_8);
            if (p.exitValue() != 0) {
                throw new IOException(command.get(0) + " exited with " + p.exitValue() + ": " + text.strip());
            }
            return text;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }
}
