package com.videoagent.transcript;

import com.fasterxml.jackson.databind.JsonNode;
import com.videoagent.AppProperties;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * Calls an OpenAI-compatible POST {baseUrl}/audio/transcriptions endpoint with
 * response_format=verbose_json, which returns segments with start/end in seconds:
 * {"text": "...", "segments": [{"start": 0.0, "end": 2.4, "text": "..."}]}
 *
 * whisper-1 supports verbose_json; the newer gpt-4o-*-transcribe models only return plain text,
 * so they cannot be used here. The upload limit is 25 MB, which is why the audio is
 * extracted as a small mono MP3 first (see MediaTools).
 */
@Component
public class WhisperApiClient implements SpeechToText {

    private final AppProperties.Asr config;
    private final RestClient restClient;

    public WhisperApiClient(AppProperties props, RestClient.Builder builder) {
        this.config = props.asr();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        factory.setReadTimeout(10 * 60_000); // long audio can take minutes
        // Buffering sends a Content-Length header instead of chunked encoding; the audio is at most 25 MB.
        this.restClient = builder.baseUrl(config.baseUrl())
                .requestFactory(new BufferingClientHttpRequestFactory(factory))
                .build();
    }

    @Override
    public List<RawSegment> transcribe(Path audioFile) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", new FileSystemResource(audioFile));
        form.add("model", config.model());
        form.add("response_format", "verbose_json");
        form.add("timestamp_granularities[]", "segment");
        if (config.language() != null && !config.language().isBlank()) form.add("language", config.language());
        if (config.prompt() != null && !config.prompt().isBlank()) form.add("prompt", config.prompt());

        JsonNode body = restClient.post()
                .uri("/audio/transcriptions")
                .header("Authorization", "Bearer " + config.apiKey())
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve()
                .body(JsonNode.class);
        return parseSegments(body);
    }

    /** Package-private so it can be unit tested without calling the API. */
    static List<RawSegment> parseSegments(JsonNode body) {
        List<RawSegment> result = new ArrayList<>();
        if (body == null || !body.has("segments")) {
            throw new IllegalStateException("ASR response has no 'segments'; is the model returning verbose_json?");
        }
        for (JsonNode seg : body.get("segments")) {
            long start = Math.round(seg.path("start").asDouble() * 1000);
            long end = Math.round(seg.path("end").asDouble() * 1000);
            result.add(new RawSegment(start, end, seg.path("text").asText("")));
        }
        return result;
    }

    @Override
    public String name() {
        return "asr:" + config.model();
    }

    @Override
    public boolean isConfigured() {
        return config.configured();
    }
}
