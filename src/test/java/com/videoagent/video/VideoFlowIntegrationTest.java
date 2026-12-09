package com.videoagent.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Upload → background processing → READY → segments → Range streaming, using an SRT so no ASR key is needed. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:flowtest;DB_CLOSE_DELAY=-1",
        "app.storage-dir=target/test-videos",
        "app.asr.api-key="
})
class VideoFlowIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;

    @Test
    void uploadWithSubtitleBecomesReadyAndStreamsRanges() throws Exception {
        byte[] video = new ClassPathResource("tiny.mp4").getContentAsByteArray();
        String srt = """
                1
                00:00:00,000 --> 00:00:02,000
                片头第一句

                2
                00:00:05,500 --> 00:00:09,000
                最后一句会被截到视频结尾
                """;
        String body = mvc.perform(multipart("/api/videos")
                        .file(new MockMultipartFile("file", "tiny.mp4", "video/mp4", video))
                        .file(new MockMultipartFile("subtitle", "tiny.srt", "text/plain", srt.getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        long id = mapper.readTree(body).get("id").asLong();

        await().atMost(Duration.ofSeconds(20)).until(() -> {
            JsonNode v = mapper.readTree(mvc.perform(get("/api/videos/" + id)).andReturn().getResponse().getContentAsString());
            return !v.get("status").asText().matches("UPLOADED|PROCESSING");
        });

        mvc.perform(get("/api/videos/" + id))
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.transcriptSource").value("srt"));

        String segJson = mvc.perform(get("/api/videos/" + id + "/segments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("S0001"))
                .andExpect(jsonPath("$[0].startMs").value(0))
                .andExpect(jsonPath("$[1].id").value("S0002"))
                .andReturn().getResponse().getContentAsString();
        JsonNode segs = mapper.readTree(segJson);
        JsonNode v = mapper.readTree(mvc.perform(get("/api/videos/" + id)).andReturn().getResponse().getContentAsString());
        if (!v.get("durationMs").isNull()) {
            // With ffprobe installed, the last segment is clamped to the real 6 s duration.
            assertThat(segs.get(1).get("endMs").asLong()).isEqualTo(v.get("durationMs").asLong());
        }

        // The browser seeks with Range requests; we must answer 206 with only the requested bytes.
        mvc.perform(get("/api/videos/" + id + "/stream").header("Range", "bytes=0-99"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Length", "100"))
                .andExpect(header().string("Content-Type", "video/mp4"));
    }

    @Test
    void rejectsNonVideoUpload() throws Exception {
        mvc.perform(multipart("/api/videos")
                        .file(new MockMultipartFile("file", "notes.txt", "text/plain", "hi".getBytes())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void withoutSubtitleAndWithoutAsrKeyFailsWithClearMessage() throws Exception {
        byte[] video = new ClassPathResource("tiny.mp4").getContentAsByteArray();
        String body = mvc.perform(multipart("/api/videos")
                        .file(new MockMultipartFile("file", "tiny.mp4", "video/mp4", video)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        long id = mapper.readTree(body).get("id").asLong();

        await().atMost(Duration.ofSeconds(20)).until(() -> {
            JsonNode v = mapper.readTree(mvc.perform(get("/api/videos/" + id)).andReturn().getResponse().getContentAsString());
            return v.get("status").asText().equals("FAILED");
        });
        mvc.perform(get("/api/videos/" + id))
                .andExpect(jsonPath("$.errorMessage").value(org.hamcrest.Matchers.containsString("ASR_API_KEY")));
    }
}
