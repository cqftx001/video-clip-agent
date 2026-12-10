package com.videoagent.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import com.videoagent.transcript.TranscriptSegment;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptFormatTest {

    @Test
    void userPromptListsEachSegmentWithIdAndTime() {
        String prompt = SpringAiTranscriptAnalyzer.buildUserPrompt("测试视频", List.of(
                new TranscriptSegment(1L, 1, 0, 2000, "大家好"),
                new TranscriptSegment(1L, 2, 65_500, 70_000, "今天讲缓存")));

        assertThat(prompt).contains("视频标题：测试视频")
                .contains("S0001 [00:00] 大家好\n")
                .contains("S0002 [01:05] 今天讲缓存\n");
    }

    @Test
    void systemPromptForbidsTimestamps() {
        assertThat(SpringAiTranscriptAnalyzer.SYSTEM_PROMPT).contains("不要写任何时间戳").contains("S0007");
    }

    @Test
    void checkReportListsEveryToolResultForTheWriteStep() {
        String report = SpringAiTranscriptAnalyzer.checkReport("S0004 意思仍不明确", java.util.List.of(
                new VideoTools.ToolCall("lookAtFrames", "S0004-S0004, 画面上写了什么", "V1：字幕写着“套圈”", 900)));
        assertThat(report).contains("lookAtFrames(S0004-S0004, 画面上写了什么) → V1").contains("查证小结：\nS0004 意思仍不明确");
        assertThat(SpringAiTranscriptAnalyzer.checkReport("", java.util.List.of())).contains("没有调用工具");
    }

    @Test
    void checkStepHasNoJsonFormat() {
        assertThat(SpringAiTranscriptAnalyzer.AGENT_CHECK_PROMPT).contains("不要输出 JSON").doesNotContain("claims");
    }
}
