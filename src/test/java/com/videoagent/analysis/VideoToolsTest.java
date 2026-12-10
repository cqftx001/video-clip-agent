package com.videoagent.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import com.videoagent.AppProperties;
import com.videoagent.media.MediaTools;
import com.videoagent.transcript.TranscriptSegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The agent tools on the real 6-second test video with real ffmpeg; only the vision model is faked. */
class VideoToolsTest {

    @TempDir
    Path tmp;

    private static final AppProperties PROPS = new AppProperties("unused", "ffmpeg", "ffprobe", null, null, null,
            new AppProperties.Agent("fake-vl", 2, 3, 2), null);

    /** 6 segments of 1 s each: S0001 = 0–1 s … S0006 = 5–6 s. */
    private static List<TranscriptSegment> segments() {
        List<TranscriptSegment> list = new ArrayList<>();
        for (int i = 1; i <= 6; i++) list.add(new TranscriptSegment(1L, i, (i - 1) * 1000L, i * 1000L, "第" + i + "句"));
        return list;
    }

    private VideoTools tools(VisionClient vision) throws Exception {
        Path video = tmp.resolve("tiny.mp4");
        try (var in = getClass().getResourceAsStream("/tiny.mp4")) {
            Files.copy(in, video);
        }
        return new VideoTools(segments(), video, tmp.resolve("frames"), new MediaTools(PROPS), vision, PROPS.agent(), 4);
    }

    @Test
    void lookAtFramesExtractsFramesInsideTheRangeAndKeepsTheAnswer() throws Exception {
        AtomicInteger imagesSent = new AtomicInteger();
        VideoTools tools = tools(new VisionClient() {
            public String describe(List<Path> frames, String prompt) {
                imagesSent.addAndGet(frames.size());
                assertThat(prompt).contains("第2句").contains("第3句").contains("屏幕上的数字");
                return "画面中央显示数字 2";
            }
            public String model() { return "fake-vl"; }
        });

        String reply = tools.lookAtFrames("S0002", "s3", "屏幕上的数字是多少");

        assertThat(reply).startsWith("V1（S0002–S0003，3 张画面）：画面中央显示数字 2");
        assertThat(imagesSent.get()).isEqualTo(3);
        VideoTools.Observation o = tools.observations().get("V1");
        assertThat(o.ok()).isTrue();
        assertThat(o.frameTimesMs()).containsExactly(1500L, 2000L, 2500L); // 1/4, 2/4, 3/4 of 1000–3000 ms
        assertThat(Files.size(VideoTools.frameFile(tmp.resolve("frames"), "V1", 1))).isGreaterThan(0);
        assertThat(tools.framesExtracted()).isEqualTo(3);
    }

    @Test
    void badCallsReturnAMessageInsteadOfThrowing() throws Exception {
        VideoTools tools = tools(new VisionClient() {
            public String describe(List<Path> frames, String prompt) { throw new IllegalStateException("timeout"); }
            public String model() { return "fake-vl"; }
        });

        assertThat(tools.lookAtFrames("S0099", "S0099", "?")).startsWith("没有这个句段 ID");
        assertThat(tools.lookAtFrames("S0001", "S0006", "?")).startsWith("区间太长");
        // A failed vision call is recorded (ok=false, so it can never be cited) and uses up budget.
        assertThat(tools.lookAtFrames("S0001", "S0001", "?")).startsWith("看画面失败（timeout）");
        assertThat(tools.observations().get("V1").ok()).isFalse();
        tools.lookAtFrames("S0002", "S0002", "?");
        assertThat(tools.lookAtFrames("S0003", "S0003", "?")).startsWith("看画面的次数已用完");
        assertThat(tools.calls()).hasSize(5);
    }

    @Test
    void getContextReturnsNeighboursAndHasABudget() throws Exception {
        VideoTools tools = tools(null);

        assertThat(tools.getContext("S0001", 1)).isEqualTo("S0001 [00:00] 第1句\nS0002 [00:01] 第2句");
        assertThat(tools.getContext("S0004", 1).lines()).hasSize(3);
        assertThat(tools.getContext("S0004", 1)).startsWith("上下文查询次数已用完");
        assertThat(tools.calls()).extracting(VideoTools.ToolCall::tool).containsOnly("getContext");
    }
}
