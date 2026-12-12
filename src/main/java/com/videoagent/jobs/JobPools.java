package com.videoagent.jobs;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Two bounded pools instead of Spring Boot's shared default (8 threads, endless queue).
 * Media jobs run ffmpeg (about 235 MB each), so their number is what bounds memory. Analysis jobs mostly
 * wait for the model; in a pool of their own they cannot be held up by a batch of video work. A full queue rejects the job: the caller gets 429 instead of a job that silently waits for hours.
 */
@Configuration(proxyBeanMethods = false)
public class JobPools {

    public static final String MEDIA = "mediaPool";
    public static final String MODEL = "modelPool";

    @Bean(MEDIA)
    ThreadPoolTaskExecutor mediaPool(@Value("${app.jobs.media-threads}") int threads,
                                     @Value("${app.jobs.media-queue}") int queue) {
        return pool("media-", threads, queue);
    }

    @Bean(MODEL)
    ThreadPoolTaskExecutor modelPool(@Value("${app.jobs.model-threads}") int threads,
                                     @Value("${app.jobs.model-queue}") int queue) {
        return pool("model-", threads, queue);
    }

    /**
     * Without a read timeout, one stuck model call would hold its pool thread forever.
     * The JDK client is chosen on purpose: with the default (HttpURLConnection) a dropped connection only
     * shows up while the response is read, as an exception type that Spring AI does not retry.
     */
    @Bean
    RestClientCustomizer modelTimeouts(@Value("${app.jobs.model-timeout}") Duration timeout) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        factory.setReadTimeout(timeout);
        return builder -> builder.requestFactory(factory);
    }

    private static ThreadPoolTaskExecutor pool(String name, int threads, int queue) {
        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix(name);
        pool.setCorePoolSize(threads);
        pool.setMaxPoolSize(threads);
        pool.setQueueCapacity(queue);
        pool.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        return pool;
    }
}
