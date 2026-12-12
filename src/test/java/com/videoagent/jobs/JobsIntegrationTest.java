package com.videoagent.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import com.videoagent.transcript.RawSegment;
import com.videoagent.transcript.SpeechToText;
import com.videoagent.transcript.TranscriptSegmentRepository;
import com.videoagent.video.VideoAsset;
import com.videoagent.video.VideoAssetRepository;
import com.videoagent.video.VideoService;
import com.videoagent.video.VideoStatus;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.ResponseErrorHandler;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

/** Full queues, restarts and stuck model calls, with one media thread and a queue of one. */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:jobstest;DB_CLOSE_DELAY=-1",
        "app.storage-dir=target/test-videos-jobs",
        "app.jobs.media-threads=1",
        "app.jobs.media-queue=1",
        "app.jobs.model-timeout=1s"
})
class JobsIntegrationTest {

    @Autowired
    VideoService service;
    @Autowired
    VideoAssetRepository videos;
    @Autowired
    TranscriptSegmentRepository segments;
    @Autowired
    RestClient.Builder restClient;
    @Autowired
    ResponseErrorHandler springAiErrorHandler;
    @MockBean
    SpeechToText asr;

    @BeforeEach
    void asrWorks() {
        when(asr.isConfigured()).thenReturn(true);
        when(asr.name()).thenReturn("asr:fake");
        when(asr.transcribe(any(), any())).thenReturn(List.of(new RawSegment(0, 2000, "第一句。")));
    }

    @Test
    void aFullQueueAnswers429AndLeavesNoJobRunningForever() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(asr.transcribe(any(), any())).thenAnswer(i -> {
            release.await();
            return List.of(new RawSegment(0, 2000, "第一句。"));
        });
        long running = upload();
        await().until(() -> status(running) == VideoStatus.PROCESSING);
        long queued = upload();
        assertThatThrownBy(this::upload).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(429));
        VideoAsset rejected = videos.findAllByOrderByIdDesc().get(0);
        assertThat(rejected.getStatus()).isEqualTo(VideoStatus.FAILED);

        release.countDown();
        await().until(() -> status(running) == VideoStatus.READY && status(queued) == VideoStatus.READY);
        service.retry(rejected.getId()); // the file was kept, so no second upload
        await().until(() -> status(rejected.getId()) == VideoStatus.READY);
    }

    @Test
    void aJobCutOffByARestartIsFinished() throws Exception {
        long id = interrupted(1, false);
        service.resumeInterruptedJobs();
        await().until(() -> status(id) == VideoStatus.READY);
        assertThat(videos.findById(id).orElseThrow().getAttempts()).isEqualTo(2);
        assertThat(segments.findByVideoIdOrderBySeq(id)).hasSize(1);
    }

    @Test
    void aVideoThatKeepsCrashingTheServerIsNotStartedAFourthTime() throws Exception {
        org.mockito.Mockito.clearInvocations(asr);
        long id = interrupted(Jobs.MAX_ATTEMPTS, false);
        service.resumeInterruptedJobs();
        assertThat(status(id)).isEqualTo(VideoStatus.FAILED);
        verify(asr, times(0)).transcribe(any(), any());

        service.retry(id); // a person may still decide to try again
        await().until(() -> status(id) == VideoStatus.READY);
    }

    @Test
    void aHalfUploadedFileCannotBeResumed() throws Exception {
        long id = interrupted(0, true);
        service.resumeInterruptedJobs();
        assertThat(videos.findById(id).orElseThrow().getErrorMessage()).contains("upload the file again");
    }

    @Test
    void aStuckModelCallTimesOut() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                never.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        try {
            long t0 = System.currentTimeMillis();
            assertThatThrownBy(() -> restClient.build().get()
                    .uri("http://127.0.0.1:" + server.getAddress().getPort() + "/").retrieve().body(String.class))
                    .isInstanceOf(ResourceAccessException.class);
            assertThat(System.currentTimeMillis() - t0).isLessThan(5000);
        } finally {
            never.countDown();
            server.stop(0);
        }
    }

    /** Spring AI retries ResourceAccessException but not the general RestClientException. */
    @Test
    void aDroppedConnectionIsAnErrorSpringAiRetries() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread.startVirtualThread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        socket.getInputStream().read(); // take the request, then hang up without an answer
                    } catch (java.io.IOException e) {
                        return;
                    }
                }
            });
            RestClient client = restClient.defaultStatusHandler(springAiErrorHandler).build();
            assertThatThrownBy(() -> client.post().uri("http://127.0.0.1:" + server.getLocalPort() + "/")
                    .body("{}").retrieve().toEntity(String.class)).isInstanceOf(ResourceAccessException.class);
        }
    }

    private long upload() throws Exception {
        byte[] video = new ClassPathResource("tiny.mp4").getContentAsByteArray();
        return service.upload(new MockMultipartFile("file", "tiny.mp4", "video/mp4", video), null).getId();
    }

    /** A row as a killed server leaves it behind. */
    private long interrupted(int attempts, boolean filePending) throws Exception {
        VideoAsset v = new VideoAsset();
        v.setTitle("tiny.mp4");
        v.setSource("upload");
        v.setStatus(attempts == 0 ? VideoStatus.UPLOADED : VideoStatus.PROCESSING);
        v.setAttempts(attempts);
        v.setFilePath("pending");
        v = videos.save(v);
        if (!filePending) {
            Path file = Path.of("target/test-videos-jobs").toAbsolutePath().resolve(v.getId() + ".mp4");
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.write(file, new ClassPathResource("tiny.mp4").getContentAsByteArray());
            v.setFilePath(file.toString());
            videos.save(v);
        }
        return v.getId();
    }

    private VideoStatus status(long id) {
        return videos.findById(id).orElseThrow().getStatus();
    }
}
