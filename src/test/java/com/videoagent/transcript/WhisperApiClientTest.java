package com.videoagent.transcript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class WhisperApiClientTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void convertsSecondsToMilliseconds() throws Exception {
        var body = mapper.readTree("""
                {"text":"你好 世界","segments":[
                  {"id":0,"start":0.0,"end":1.52,"text":"你好"},
                  {"id":1,"start":1.52,"end":3.0049,"text":"世界"}]}""");
        assertThat(WhisperApiClient.parseSegments(body)).containsExactly(
                new RawSegment(0, 1520, "你好"),
                new RawSegment(1520, 3005, "世界"));
    }

    @Test
    void failsClearlyWhenSegmentsMissing() throws Exception {
        var body = mapper.readTree("{\"text\":\"plain json response\"}");
        assertThatThrownBy(() -> WhisperApiClient.parseSegments(body))
                .hasMessageContaining("verbose_json");
    }

    @Test
    void hotwordsAreAddedToThePrompt() {
        assertThat(WhisperApiClient.buildPrompt("以下是普通话。", " Canal, binlog ")).isEqualTo("以下是普通话。 本段会提到：Canal, binlog。");
        assertThat(WhisperApiClient.buildPrompt("以下是普通话。", "")).isEqualTo("以下是普通话。");
    }

    @org.junit.jupiter.api.Test
    void languageOfTheVideoWinsAndAutoSendsNothing() {
        org.assertj.core.api.Assertions.assertThat(WhisperApiClient.effectiveLanguage(null, "zh")).isEqualTo("zh");
        org.assertj.core.api.Assertions.assertThat(WhisperApiClient.effectiveLanguage("en", "zh")).isEqualTo("en");
        org.assertj.core.api.Assertions.assertThat(WhisperApiClient.effectiveLanguage("auto", "zh")).isNull();
        org.assertj.core.api.Assertions.assertThat(WhisperApiClient.effectiveLanguage(null, "")).isNull();
    }
}
