package com.videoagent.clip;

import static org.assertj.core.api.Assertions.assertThat;

import com.videoagent.clip.ClipTimeline.Cue;
import com.videoagent.clip.ClipTimeline.Cut;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClipTimelineTest {

    @Test
    void subtitlesAreShiftedToTheClipTimeline() {
        // Keep 3–6 s (S0002) and 18–24 s (S0007-S0008): the second piece starts at 3 s in the clip.
        List<Cue> cues = ClipTimeline.subtitles(List.of(new Cut(3000, 6000), new Cut(18_000, 24_000)),
                ClipPlanValidatorTest.segments());
        assertThat(cues).containsExactly(
                new Cue(0, 3000, "句子2"),
                new Cue(3000, 6000, "句子7"),
                new Cue(6000, 9000, "句子8"));
    }

    @Test
    void snappedEdgesCutSentencesAndIgnoreSlivers() {
        // Cut snapped to 2.9–6.1 s: only 100 ms of S0001 and S0003 are inside → no cue for them.
        List<Cue> cues = ClipTimeline.subtitles(List.of(new Cut(2900, 6100)), ClipPlanValidatorTest.segments());
        assertThat(cues).containsExactly(new Cue(100, 3100, "句子2"));
    }

    @Test
    void writesSrtAndVtt() {
        List<Cue> cues = List.of(new Cue(0, 1500, "你好"), new Cue(61_000, 3_725_042, "再见"));
        assertThat(ClipTimeline.toSrt(cues)).isEqualTo("""
                1
                00:00:00,000 --> 00:00:01,500
                你好

                2
                00:01:01,000 --> 01:02:05,042
                再见

                """);
        assertThat(ClipTimeline.toVtt(cues)).startsWith("WEBVTT\n\n00:00:00.000 --> 00:00:01.500\n你好\n\n");
    }
}
