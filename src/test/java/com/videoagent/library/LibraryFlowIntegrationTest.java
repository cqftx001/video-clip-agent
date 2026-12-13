package com.videoagent.library;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.videoagent.analysis.AnalysisStatus;
import com.videoagent.library.SplitDraft.Part;
import com.videoagent.transcript.RawSegment;
import com.videoagent.transcript.TranscriptService;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import com.videoagent.video.VideoStatus;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Add two videos → search across them → remove one, with a fake model and fake vectors on a real pgvector. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:tc:pgvector:pg16:///librarytest",
        "app.storage-dir=target/test-videos-library"
})
class LibraryFlowIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    VideoAssetRepository videos;
    @Autowired
    TranscriptService transcripts;
    @Autowired
    LibraryIndexRepository indexes;
    @Autowired
    LibraryService library;
    @Autowired
    ChunkStore store;
    @MockBean
    TranscriptSplitter splitter;
    @MockBean
    EmbeddingModel embeddings;

    private static final SplitDraft SPLIT = new SplitDraft(List.of(
            new Part("S0001", "S0001", "片头", "打招呼"), new Part("S0002", "S0002", "正文", "第一个话题"),
            new Part("S0003", "S0003", "正文", "第二个话题")));

    @BeforeEach
    void fakes() {
        indexes.deleteAll();
        when(splitter.isConfigured()).thenReturn(true);
        when(splitter.split(anyString())).thenReturn(SPLIT);
        when(embeddings.embed(anyString())).thenAnswer(i -> vector(i.getArgument(0)));
        when(embeddings.embed(anyList())).thenAnswer(i -> i.<List<String>>getArgument(0).stream().map(this::vector).toList());
    }

    /** Stands for "meaning": texts about heat point one way, everything else another way. */
    private float[] vector(String text) {
        float[] v = new float[1024];
        v[text.contains("高温") || text.contains("加热") ? 0 : 1] = 1;
        v[2] = 0.1f;
        return v;
    }

    private Long video(String... sentences) {
        VideoAsset v = new VideoAsset();
        v.setTitle("v.mp4");
        v.setSource("upload");
        v.setFilePath("none");
        v.setStatus(VideoStatus.READY);
        videos.save(v);
        List<RawSegment> raw = new java.util.ArrayList<>();
        for (String s : sentences) raw.add(new RawSegment(raw.size() * 10_000L, raw.size() * 10_000L + 10_000, s));
        transcripts.replaceSegments(v.getId(), raw);
        return v.getId();
    }

    private Long added(String... sentences) throws Exception {
        Long id = video(sentences);
        mvc.perform(post("/api/videos/" + id + "/library")).andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(10)).until(() -> indexes.findById(id).orElseThrow().getStatus() != AnalysisStatus.RUNNING);
        assertThat(indexes.findById(id).orElseThrow().getStatus()).isEqualTo(AnalysisStatus.DONE);
        return id;
    }

    @Test
    void findsChunksAcrossVideosByMeaningAndByWords() throws Exception {
        Long food = added("高温大家好。", "高温能杀死寄生虫。", "吃太饱不好。");
        Long cave = added("大家好。", "洞穴里没有阳光。", "谷氨酸钠加热不会致癌。");

        // Both chunks about heat come first; 寄生虫 also matches by words. The intro says 高温 but is never found.
        mvc.perform(get("/api/library/search").param("q", "高温杀死寄生虫").param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].videoId").value(food))
                .andExpect(jsonPath("$[0].fromKey").value("S0002"))
                .andExpect(jsonPath("$[0].startMs").value(10_000))
                .andExpect(jsonPath("$[1].videoId").value(cave))
                .andExpect(jsonPath("$[1].fromKey").value("S0003"));
        mvc.perform(get("/api/library/search").param("q", "谷氨酸钠").param("mode", "TERMS"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].videoId").value(cave));
        mvc.perform(get("/api/library/search").param("q", " ")).andExpect(status().isBadRequest());
        assertThat(store.byVideo(food)).extracting(ChunkStore.Row::kind).containsExactly("片头", "正文", "正文");
    }

    @Test
    void addingAgainReplacesTheChunksAndRemovingDeletesThem() throws Exception {
        Long id = added("大家好。", "高温能杀死寄生虫。", "吃太饱不好。");
        mvc.perform(post("/api/videos/" + id + "/library")).andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(10)).until(() -> indexes.findById(id).orElseThrow().getStatus() == AnalysisStatus.DONE);
        assertThat(store.byVideo(id)).hasSize(3);

        mvc.perform(delete("/api/videos/" + id + "/library")).andExpect(status().isNoContent());
        assertThat(store.byVideo(id)).isEmpty();
        assertThat(videos.existsById(id)).isTrue();
    }

    @Test
    void aModelErrorFailsTheJobAndAnInterruptedJobIsResumed() throws Exception {
        Long id = video("大家好。", "高温能杀死寄生虫。", "吃太饱不好。");
        when(splitter.split(anyString())).thenThrow(new IllegalStateException("model down")).thenReturn(SPLIT);
        mvc.perform(post("/api/videos/" + id + "/library")).andExpect(status().isAccepted());
        await().atMost(Duration.ofSeconds(10)).until(() -> indexes.findById(id).orElseThrow().getStatus() == AnalysisStatus.FAILED);
        assertThat(indexes.findById(id).orElseThrow().getErrorMessage()).isEqualTo("model down");

        indexes.save(new LibraryIndex(id)); // what a killed server leaves behind
        mvc.perform(delete("/api/videos/" + id + "/library")).andExpect(status().isConflict());
        library.resumeInterruptedJobs();
        await().atMost(Duration.ofSeconds(10)).until(() -> indexes.findById(id).orElseThrow().getStatus() == AnalysisStatus.DONE);
        assertThat(store.byVideo(id)).hasSize(3);
    }
}
