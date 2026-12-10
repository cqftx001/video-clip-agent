package com.videoagent.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.analysis.AnalysisDraft.OffTopicDraft;
import com.videoagent.analysis.AnalysisDraft.ClaimDraft;
import com.videoagent.analysis.AnalysisDraft.EvidenceDraft;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Upload (with SRT) → READY → POST analysis → DONE, with a fake LLM that returns one valid
 * and one made-up citation. No API key or network needed.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:analysistest;DB_CLOSE_DELAY=-1",
        "app.storage-dir=target/test-videos-analysis",
        "app.asr.api-key="
})
class AnalysisFlowIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @MockBean
    TranscriptAnalyzer analyzer;
    @MockBean
    VisionClient vision;

    @Test
    void analysisValidatesCitationsAndResolvesTimes() throws Exception {
        when(analyzer.isConfigured()).thenReturn(true);
        when(analyzer.name()).thenReturn("fake");
        when(analyzer.analyze(any(), anyList())).thenReturn(new AnalysisDraft(
                "核心主张",
                "开头先打招呼[S0001]，后面编了一句[S0042]。",
                List.of(
                        new ClaimDraft("第一条观点", "只在演示里成立", List.of(
                                new EvidenceDraft("S0001", "S0002", "开场"),
                                new EvidenceDraft("S0042", "", "不存在"))),
                        new ClaimDraft("没有出处的观点", "", List.of(new EvidenceDraft("S0100", "", "")))),
                List.of(new OffTopicDraft("S0002", "", "片尾", "结束语"))));

        long videoId = uploadAndWaitReady();

        mvc.perform(post("/api/videos/" + videoId + "/analysis"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.mode").value("transcript-only"));

        await().atMost(Duration.ofSeconds(10)).until(() -> !latest(videoId).get("status").asText().equals("RUNNING"));

        JsonNode a = latest(videoId);
        assertThat(a.get("status").asText()).isEqualTo("DONE");
        assertThat(a.get("summary").asText()).isEqualTo("开头先打招呼[S0001]，后面编了一句。");
        assertThat(a.get("claims")).hasSize(1);
        JsonNode claim = a.get("claims").get(0);
        assertThat(claim.get("qualifier").asText()).isEqualTo("只在演示里成立");
        assertThat(claim.get("evidence")).hasSize(1);
        assertThat(claim.get("evidence").get(0).get("from").asText()).isEqualTo("S0001");
        assertThat(claim.get("evidence").get(0).get("to").asText()).isEqualTo("S0002");
        assertThat(claim.get("evidence").get(0).get("startMs").asLong()).isEqualTo(0);
        assertThat(claim.get("evidence").get(0).get("endMs").asLong()).isEqualTo(4000);
        JsonNode off = a.get("offTopic").get(0);
        assertThat(off.get("kind").asText()).isEqualTo("片尾");
        assertThat(off.get("startMs").asLong()).isEqualTo(2000);
        // 5 citations: S0001, S0042 in summary; S0001-S0002, S0042, S0100 in claims (off-topic ranges are not citations)
        assertThat(a.get("citationsTotal").asInt()).isEqualTo(5);
        assertThat(a.get("citationsValid").asInt()).isEqualTo(2);
        assertThat(a.get("claimsDropped").asInt()).isEqualTo(1);
    }

    /**
     * M3 agent mode. The fake "model" calls the real tools (real ffmpeg on tiny.mp4), then cites the frame
     * observation it got (V1) and one it never made (V5). Only the vision answer is faked.
     */
    @Test
    void agentRunKeepsFrameEvidenceAndToolLog() throws Exception {
        when(analyzer.isConfigured()).thenReturn(true);
        when(analyzer.name()).thenReturn("fake");
        when(vision.describe(anyList(), any())).thenReturn("画面是彩色测试图，右下角数字为 1");
        when(analyzer.analyzeWithTools(any(), anyList(), any())).thenAnswer(inv -> {
            VideoTools tools = inv.getArgument(2);
            tools.getContext("S0002", 1);
            tools.lookAtFrames("S0001", "S0002", "画面上有什么");
            return new AnalysisDraft("核心主张", "总结[S0001]", List.of(
                    new ClaimDraft("画面上的数字是 1", "", List.of(new EvidenceDraft("S0001", "S0001", "讲者提到")),
                            List.of("V1", "V5"))), List.of());
        });
        long videoId = uploadAndWaitReady();

        mvc.perform(post("/api/videos/" + videoId + "/analysis?mode=agent"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.mode").value("agent"));
        await().atMost(Duration.ofSeconds(20)).until(() -> !latest(videoId).get("status").asText().equals("RUNNING"));

        JsonNode a = latest(videoId);
        assertThat(a.get("status").asText()).isEqualTo("DONE");
        JsonNode evidence = a.get("claims").get(0).get("evidence");
        assertThat(evidence).hasSize(2);
        assertThat(evidence.get(1).get("visualKey").asText()).isEqualTo("V1");
        assertThat(evidence.get(1).get("endMs").asLong()).isEqualTo(4000);
        assertThat(a.get("rejectedCitations").asText()).contains("V5: unknown frame observation");
        assertThat(a.get("toolCallCount").asInt()).isEqualTo(2);
        assertThat(a.get("frameCount").asInt()).isEqualTo(3);
        assertThat(a.get("toolCalls").get(1).get("tool").asText()).isEqualTo("lookAtFrames");

        JsonNode obs = a.get("observations").get(0);
        assertThat(obs.get("answer").asText()).isEqualTo("画面是彩色测试图，右下角数字为 1");
        String frameUrl = obs.get("frameUrls").get(0).asText();
        mvc.perform(get(frameUrl)).andExpect(status().isOk())
                .andExpect(result -> assertThat(result.getResponse().getContentType()).isEqualTo("image/jpeg"));
        mvc.perform(get(frameUrl.replaceAll("/1$", "/9"))).andExpect(status().isNotFound());

        // The run list shows both modes side by side once a baseline exists too.
        JsonNode runs = mapper.readTree(mvc.perform(get("/api/videos/" + videoId + "/analyses"))
                .andReturn().getResponse().getContentAsString());
        assertThat(runs.get(0).get("mode").asText()).isEqualTo("agent");
    }

    @Test
    void unknownModeIsRejected() throws Exception {
        when(analyzer.isConfigured()).thenReturn(true);
        long videoId = uploadAndWaitReady();
        mvc.perform(post("/api/videos/" + videoId + "/analysis?mode=magic")).andExpect(status().isBadRequest());
    }

    @Test
    void refusesWhenLlmNotConfigured() throws Exception {
        when(analyzer.isConfigured()).thenReturn(false);
        long videoId = uploadAndWaitReady();

        mvc.perform(post("/api/videos/" + videoId + "/analysis"))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/videos/" + videoId + "/analysis"))
                .andExpect(status().isNotFound());
    }

    private JsonNode latest(long videoId) throws Exception {
        return mapper.readTree(mvc.perform(get("/api/videos/" + videoId + "/analysis"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private long uploadAndWaitReady() throws Exception {
        byte[] video = new ClassPathResource("tiny.mp4").getContentAsByteArray();
        String srt = """
                1
                00:00:00,000 --> 00:00:02,000
                大家好

                2
                00:00:02,000 --> 00:00:04,000
                今天演示一下
                """;
        String body = mvc.perform(multipart("/api/videos")
                        .file(new MockMultipartFile("file", "tiny.mp4", "video/mp4", video))
                        .file(new MockMultipartFile("subtitle", "tiny.srt", "text/plain", srt.getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        long id = mapper.readTree(body).get("id").asLong();
        await().atMost(Duration.ofSeconds(20)).until(() -> mapper.readTree(
                mvc.perform(get("/api/videos/" + id)).andReturn().getResponse().getContentAsString()
        ).get("status").asText().equals("READY"));
        return id;
    }
}
