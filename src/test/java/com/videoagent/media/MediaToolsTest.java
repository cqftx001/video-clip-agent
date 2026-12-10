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
}
