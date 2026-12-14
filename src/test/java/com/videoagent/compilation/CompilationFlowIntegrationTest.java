package com.videoagent.compilation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.videoagent.compilation.ScoreDraft.Score;
import com.videoagent.library.Chunk;
import com.videoagent.library.ChunkStore;
import com.videoagent.library.LibraryIndex;
import com.videoagent.library.LibraryIndexRepository;
import com.videoagent.media.MediaTools;
import com.videoagent.transcript.RawSegment;
import com.videoagent.transcript.TranscriptService;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import com.videoagent.video.VideoStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Two videos in the library → topic → search → fake scores → one video cut by the real ffmpeg. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:tc:pgvector:pg16:///compilationtest",
        "app.storage-dir=target/test-videos-compilation"
})
class CompilationFlowIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    VideoAssetRepository videos;
    @Autowired
    TranscriptService transcripts;
    @Autowired
    LibraryIndexRepository indexes;
    @Autowired
    ChunkStore store;
    @Autowired
    CompilationRepository compilations;
    @Autowired
    CompilationService service;
    @Autowired
    MediaTools mediaTools;
    @MockBean
    MaterialModel model;
    @MockBean
    EmbeddingModel embeddings;

    private Long heat;
    private Long cave;

    @BeforeEach
    void library() throws Exception {
        videos.deleteAll();
        when(model.isConfigured()).thenReturn(true);
        when(embeddings.embed(anyString())).thenReturn(vector());
        when(embeddings.embed(anyList())).thenReturn(List.of(vector(), vector()));
        heat = video("heat.mp4", "高温能杀死寄生虫。", "小龙虾要煮熟。");
        cave = video("cave.mp4", "洞穴里没有阳光。", "高温杀不死黄曲霉毒素。");
    }

    private static float[] vector() {
        float[] v = new float[1024];
        v[0] = 1;
        return v;
    }

    /** tiny.mp4 is 6 s long; each sentence is 3 s and one part of the library. */
    private Long video(String title, String first, String second) throws Exception {
        VideoAsset v = new VideoAsset();
        v.setTitle(title);
        v.setSource("upload");
        v.setFilePath(new ClassPathResource("tiny.mp4").getFile().getAbsolutePath());
        v.setStatus(VideoStatus.READY);
        v.setDurationMs(6000L);
        videos.save(v);
        transcripts.replaceSegments(v.getId(), List.of(new RawSegment(0, 3000, first), new RawSegment(3000, 6000, second)));
        LibraryIndex index = new LibraryIndex(v.getId());
        index.markDone("");
        indexes.save(index);
        store.replace(v.getId(), List.of(new Chunk("S0001", "S0001", 0, 3000, Chunk.CONTENT, first, first),
                new Chunk("S0002", "S0002", 3000, 6000, Chunk.CONTENT, second, second)), List.of(vector(), vector()));
        return v.getId();
    }

    private Long partId(Long video, int seq) {
        return store.byVideo(video).get(seq - 1).id();
    }

    private JsonNode finished(String body) throws Exception {
        String json = mvc.perform(post("/api/compilations").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return finished(mapper.readTree(json).get("id").asLong());
    }

    private JsonNode finished(long id) throws Exception {
        await().atMost(Duration.ofSeconds(60)).until(() -> !one(id).get("status").asText().equals("RUNNING"));
        JsonNode c = one(id);
        assertThat(c.get("status").asText()).as(c.toString()).isEqualTo("DONE");
        return c;
    }

    private JsonNode one(long id) throws Exception {
        return mapper.readTree(mvc.perform(get("/api/compilations/" + id)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void theAgentsFindsAreCutIntoOneVideoWithSources() throws Exception {
        when(model.search(anyString(), any())).thenAnswer(i -> {
            assertThat(i.<MaterialTools>getArgument(1).searchLibrary("煮多久")).contains("前面出现过");
            return "库里没有讲细菌。";
        });
        when(model.score(anyString())).thenReturn(new ScoreDraft(List.of(
                new Score(partId(heat, 1), "直接回答", 3, null), new Score(partId(cave, 2), "例外", 2, null),
                new Score(partId(cave, 1), "无关", 0, null), new Score(987654L, "编的", 3, null))));

        JsonNode c = finished("{\"topic\":\"高温能杀死什么\",\"targetSeconds\":10,\"mode\":\"AGENT\"}");
        assertThat(c.get("mode").asText()).isEqualTo("AGENT");
        assertThat(c.get("found")).hasSize(2);
        assertThat(c.get("toolCalls")).hasSize(1);
        // 6 s of material for a 10 s target: it says so instead of adding the part about caves.
        assertThat(c.get("note").asText()).contains("库里没有讲细菌", "只够剪 6 秒");
        assertThat(c.get("pieces")).hasSize(2);
        assertThat(c.get("pieces").get(0).get("videoTitle").asText()).isEqualTo("heat.mp4");
        assertThat(c.get("pieces").get(1).get("videoId").asLong()).isEqualTo(cave);
        assertThat(c.get("pieces").get(1).get("clipStartMs").asLong()).isEqualTo(
                c.get("pieces").get(0).get("cutEndMs").asLong() - c.get("pieces").get(0).get("cutStartMs").asLong());

        Path mp4 = Path.of("target/test-videos-compilation/compilations/" + c.get("id").asLong() + ".mp4");
        assertThat(mediaTools.probeDurationMs(mp4)).isBetween(c.get("totalMs").asLong() - 200, c.get("totalMs").asLong() + 200);
        mvc.perform(get(c.get("videoUrl").asText()).header("Range", "bytes=0-99")).andExpect(status().isPartialContent());
        assertThat(mvc.perform(get(c.get("vttUrl").asText())).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("高温能杀死寄生虫。", "高温杀不死黄曲霉毒素。").doesNotContain("洞穴");
    }

    @Test
    void nothingIsCutWhenNothingFits() throws Exception {
        when(model.score(anyString())).thenReturn(new ScoreDraft(List.of(new Score(partId(heat, 1), "沾边", 1, null))));
        JsonNode c = finished("{\"topic\":\"猫为什么怕水\",\"targetSeconds\":60,\"mode\":\"ONCE\"}");
        assertThat(c.get("found")).isEmpty();
        assertThat(c.get("videoUrl").isNull()).isTrue();
        verify(model, never()).search(anyString(), any());
        mvc.perform(get("/api/compilations/" + c.get("id").asLong() + "/video")).andExpect(status().isNotFound());
    }

    @Test
    void aRestartDuringTheCutDoesNotSearchAgain() throws Exception {
        when(model.score(anyString())).thenReturn(new ScoreDraft(List.of(new Score(partId(heat, 1), "好", 3, null))));
        JsonNode done = finished("{\"topic\":\"高温\",\"targetSeconds\":10,\"mode\":\"ONCE\"}");

        Compilation killed = new Compilation("高温", Compilation.Mode.ONCE, 10_000L, null); // what a killed server leaves behind
        killed.recordFound(compilations.findById(done.get("id").asLong()).orElseThrow().getFoundJson(), "[]", null, 5);
        compilations.save(killed);
        clearInvocations(model);
        service.resumeInterruptedJobs();
        assertThat(finished(killed.getId()).get("pieces")).hasSize(1);
        verify(model, never()).score(anyString());
    }

    @Test
    void onlyTheChosenVideosAreUsed() throws Exception {
        when(model.score(anyString())).thenReturn(new ScoreDraft(List.of(
                new Score(partId(heat, 1), "好", 3, null), new Score(partId(cave, 2), "没选的视频", 3, null))));
        JsonNode c = finished("{\"topic\":\"高温\",\"targetSeconds\":10,\"videoIds\":[" + heat + "]}");
        assertThat(c.get("mode").asText()).isEqualTo("ONCE");
        assertThat(c.get("pieces")).hasSize(1);
        assertThat(c.get("pieces").get(0).get("videoId").asLong()).isEqualTo(heat);
        mvc.perform(post("/api/compilations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"topic\":\"高温\",\"videoIds\":[987654]}")).andExpect(status().isBadRequest());
    }

    @Test
    void badRequestsAreRejected() throws Exception {
        for (String body : List.of("{\"topic\":\" \"}", "{\"topic\":\"x\",\"targetSeconds\":5}", "{\"topic\":\"x\",\"targetSeconds\":601}")) {
            mvc.perform(post("/api/compilations").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
    }
}
