package com.videoagent.clip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.clip.ClipDraft.PieceDraft;
import com.videoagent.media.MediaTools;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Upload (6 s tiny.mp4 + 3-line SRT) → clip to 5 s with a fake planner → real ffmpeg render.
 * The first fake plan is 6 s (too long), so the job must send it back once; the second plan keeps
 * S0001 + S0003 = 4 s.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:cliptest;DB_CLOSE_DELAY=-1",
        "app.storage-dir=target/test-videos-clip",
        "app.asr.api-key="
})
class ClipFlowIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    MediaTools mediaTools;
    @MockBean
    ClipPlanner planner;

    @Test
    void clipIsPlannedRevisedRenderedAndSubtitled() throws Exception {
        when(planner.isConfigured()).thenReturn(true);
        when(planner.plan(anyString(), isNull())).thenReturn(new ClipDraft(List.of(
                new PieceDraft("S0001", "S0003", "全部"))));
        when(planner.plan(anyString(), anyString())).thenReturn(new ClipDraft(List.of(
                new PieceDraft("S0003", "S0003", "结论"),
                new PieceDraft("S0001", "S0001", "开场"),
                new PieceDraft("S0042", "S0042", "编的"))));
        long videoId = uploadAndWaitReady();

        mvc.perform(post("/api/videos/" + videoId + "/clips").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetSeconds\":5,\"goal\":\"只留开场和结论\"}"))
                .andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(60)).until(() -> !latest(videoId).get("status").asText().equals("RUNNING"));

        JsonNode c = latest(videoId);
        assertThat(c.get("status").asText()).as(c.toString()).isEqualTo("DONE");
        assertThat(c.get("revisions").asInt()).isEqualTo(1);
        verify(planner, times(2)).plan(anyString(), any());
        assertThat(c.get("warning").asText()).contains("S0042"); // the made-up ID is still reported
        assertThat(c.get("pieces")).hasSize(2);
        assertThat(c.get("pieces").get(0).get("from").asText()).isEqualTo("S0001");
        assertThat(c.get("pieces").get(1).get("clipStartMs").asLong()).isEqualTo(2000);
        assertThat(c.get("totalMs").asLong()).isEqualTo(4000);

        // The rendered file really is ~4 s long.
        Path mp4 = Path.of("target/test-videos-clip/clips/" + c.get("id").asLong() + ".mp4");
        assertThat(mediaTools.probeDurationMs(mp4)).isBetween(3800L, 4300L);
        mvc.perform(get(c.get("videoUrl").asText())).andExpect(status().isOk());

        String vtt = mvc.perform(get(c.get("vttUrl").asText())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(vtt).isEqualTo("""
                WEBVTT

                00:00:00.000 --> 00:00:02.000
                大家好

                00:00:02.000 --> 00:00:04.000
                结论在这里

                """);
        assertThat(Files.readString(Path.of("target/test-videos-clip/clips/" + c.get("id").asLong() + ".srt")))
                .startsWith("1\n00:00:00,000 --> 00:00:02,000\n大家好");
    }

    @Test
    void targetMustBeShorterThanTheVideo() throws Exception {
        when(planner.isConfigured()).thenReturn(true);
        long videoId = uploadAndWaitReady();
        mvc.perform(post("/api/videos/" + videoId + "/clips").contentType(MediaType.APPLICATION_JSON)
                .content("{\"targetSeconds\":60}")).andExpect(status().isBadRequest());
    }

    private JsonNode latest(long videoId) throws Exception {
        return mapper.readTree(mvc.perform(get("/api/videos/" + videoId + "/clips"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).get(0);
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

                3
                00:00:04,000 --> 00:00:06,000
                结论在这里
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
