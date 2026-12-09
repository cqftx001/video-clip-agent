package com.videoagent.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Link import against a small local HTTP server (so the SSRF check is turned off in this test):
 * a redirect to an .mp4 plus an .srt link → READY with the same transcript as an upload;
 * a link to an HTML page → FAILED with a clear message.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:linktest;DB_CLOSE_DELAY=-1",
        "app.storage-dir=target/test-videos-link",
        "app.asr.api-key=",
        "app.link.allow-private-hosts=true"
})
class LinkImportIntegrationTest {

    static HttpServer server;
    static String base;

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;

    @BeforeAll
    static void startServer() throws Exception {
        byte[] video = new ClassPathResource("tiny.mp4").getContentAsByteArray();
        byte[] srt = """
                1
                00:00:00,000 --> 00:00:02,000
                链接导入的第一句

                2
                00:00:02,000 --> 00:00:05,000
                第二句
                """.getBytes(StandardCharsets.UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/files/talk.mp4", ex -> {
            ex.getResponseHeaders().add("Content-Type", "video/mp4");
            ex.sendResponseHeaders(200, video.length);
            ex.getResponseBody().write(video);
            ex.close();
        });
        server.createContext("/files/talk.srt", ex -> {
            ex.sendResponseHeaders(200, srt.length);
            ex.getResponseBody().write(srt);
            ex.close();
        });
        server.createContext("/share/abc", ex -> { // like a short link that redirects to the file
            ex.getResponseHeaders().add("Location", "/files/talk.mp4");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/watch", ex -> {
            byte[] html = "<html><body>video page</body></html>".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/html");
            ex.sendResponseHeaders(200, html.length);
            ex.getResponseBody().write(html);
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    @Test
    void importedLinkBecomesReadyLikeAnUpload() throws Exception {
        long id = importLink(base + "/share/abc", base + "/files/talk.srt");
        JsonNode v = waitDone(id);

        assertThat(v.get("status").asText()).isEqualTo("READY");
        assertThat(v.get("source").asText()).isEqualTo(base + "/share/abc");
        assertThat(v.get("title").asText()).isEqualTo("abc");
        assertThat(v.get("durationMs").asLong()).isEqualTo(6000);
        JsonNode segs = mapper.readTree(mvc.perform(get("/api/videos/" + id + "/segments"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(segs.get(0).get("text").asText()).isEqualTo("链接导入的第一句");
        assertThat(segs.get(1).get("startMs").asLong()).isEqualTo(2000);
    }

    @Test
    void webPageInsteadOfVideoFailsClearly() throws Exception {
        JsonNode v = waitDone(importLink(base + "/watch", null));

        assertThat(v.get("status").asText()).isEqualTo("FAILED");
        assertThat(v.get("errorMessage").asText()).contains("direct link");
    }

    @Test
    void badUrlIsRejectedBeforeAnythingIsSaved() throws Exception {
        mvc.perform(post("/api/videos/import").contentType(MediaType.APPLICATION_JSON).content("{\"url\":\"ftp://x/a.mp4\"}"))
                .andExpect(status().isBadRequest());
    }

    private long importLink(String url, String srt) throws Exception {
        String json = mapper.writeValueAsString(srt == null
                ? java.util.Map.of("url", url) : java.util.Map.of("url", url, "subtitleUrl", srt));
        String body = mvc.perform(post("/api/videos/import").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("id").asLong();
    }

    private JsonNode waitDone(long id) {
        JsonNode[] last = new JsonNode[1];
        await().atMost(Duration.ofSeconds(20)).until(() -> {
            last[0] = mapper.readTree(mvc.perform(get("/api/videos/" + id)).andReturn().getResponse()
                    .getContentAsString(StandardCharsets.UTF_8));
            return !last[0].get("status").asText().matches("UPLOADED|PROCESSING");
        });
        return last[0];
    }
}
