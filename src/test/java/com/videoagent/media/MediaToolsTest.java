package com.videoagent.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class MediaToolsTest {

    @Test
    void parsesSilenceDetectOutput() {
        String out = """
                [silencedetect @ 0x1] silence_start: 0.301859
                [silencedetect @ 0x1] silence_end: 1.5 | silence_duration: 1.198
                size=N/A time=00:00:09.00
                [silencedetect @ 0x1] silence_start: 8.2
                """;
        List<long[]> s = MediaTools.parseSilences(out, 9000L);
        assertThat(s).hasSize(2);
        assertThat(s.get(0)).containsExactly(302, 1500);
        assertThat(s.get(1)).containsExactly(8200, 9000); // silence until the end of the file
    }

    @Test
    void buildsConcatFilter() {
        List<long[]> pieces = List.of(new long[] {1000, 4500}, new long[] {6000, 7250});
        assertThat(MediaTools.concatFilter(pieces, true)).isEqualTo(
                "[0:v]trim=start=1.000:end=4.500,setpts=PTS-STARTPTS[v0];"
                        + "[0:a]atrim=start=1.000:end=4.500,asetpts=PTS-STARTPTS[a0];"
                        + "[0:v]trim=start=6.000:end=7.250,setpts=PTS-STARTPTS[v1];"
                        + "[0:a]atrim=start=6.000:end=7.250,asetpts=PTS-STARTPTS[a1];"
                        + "[v0][a0][v1][a1]concat=n=2:v=1:a=1[outv][outa]");
        assertThat(MediaTools.concatFilter(pieces.subList(0, 1), false)).isEqualTo(
                "[0:v]trim=start=1.000:end=4.500,setpts=PTS-STARTPTS[v0];[v0]concat=n=1:v=1:a=0[outv]");
    }

    @Test
    void vadSpeechSegmentsBecomePauses() {
        String out = """
                Detected 3 speech segments:
                Speech segment 0: start = 50.00, end = 1258.00
                Speech segment 1: start = 1290.00, end = 2857.00
                Speech segment 2: start = 2900.00, end = 3400.00
                """;
        List<long[]> speech = MediaTools.parseSpeechSegments(out);
        assertThat(speech.get(0)).containsExactly(500, 12_580); // 10 ms units
        List<long[]> pauses = MediaTools.pausesBetween(speech, 36_000L, 200);
        // 0–0.5 s, 12.58–12.9 s, 28.57–29.0 s, 34–36 s are all ≥ 0.2 s
        assertThat(pauses).hasSize(4);
        assertThat(pauses.get(1)).containsExactly(12_580, 12_900);
        assertThat(pauses.get(3)).containsExactly(34_000, 36_000);
        assertThat(MediaTools.pausesBetween(speech, 36_000L, 400)).hasSize(3); // the 0.32 s gap is too short
    }

    @Test
    void aHungProcessIsKilledAtTheTimeLimit() {
        long t0 = System.currentTimeMillis();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new MediaTools(null).run(List.of("sleep", "30"), 1))
                .isInstanceOf(java.io.IOException.class).hasMessageContaining("timed out");
        assertThat(System.currentTimeMillis() - t0).isLessThan(5000);
    }

    /** A lying 160x90 video with sound + an upright one without sound and with another frame rate. */
    @Test
    void joinsVideosOfDifferentShapes(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        MediaTools tools = new MediaTools(new com.videoagent.AppProperties(null, "ffmpeg", "ffprobe", null, null, null, null, null));
        java.nio.file.Path lying = new org.springframework.core.io.ClassPathResource("tiny.mp4").getFile().toPath();
        java.nio.file.Path upright = dir.resolve("upright.mp4");
        tools.run(List.of("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=s=90x160:r=15:d=3", "-pix_fmt", "yuv420p",
                upright.toString()), 60);
        assertThat(tools.isPortrait(lying)).isFalse();
        assertThat(tools.isPortrait(upright)).isTrue();
        // What phones do: the picture is stored lying down, plus "turn it by 90 degrees".
        java.nio.file.Path turned = dir.resolve("turned.mp4");
        tools.run(List.of("ffmpeg", "-v", "error", "-display_rotation", "90", "-i", lying.toString(), "-c", "copy",
                turned.toString()), 60);
        assertThat(tools.isPortrait(turned)).isTrue();

        java.nio.file.Path out = dir.resolve("out.mp4");
        tools.renderParts(List.of(new MediaTools.Part(lying, 1000, 3000, true), new MediaTools.Part(upright, 500, 2000, false),
                new MediaTools.Part(turned, 0, 1000, true)), 320, 180, out);
        assertThat(tools.probeDurationMs(out)).isBetween(4400L, 4700L);
        assertThat(tools.hasAudio(out)).isTrue();
        assertThat(tools.run(List.of("ffprobe", "-v", "error", "-select_streams", "v", "-show_entries",
                "stream=width,height,r_frame_rate", "-of", "csv=p=0", out.toString()), 60).strip()).isEqualTo("320,180,30/1");
    }
}
