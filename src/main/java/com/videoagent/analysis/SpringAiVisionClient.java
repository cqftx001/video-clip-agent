package com.videoagent.analysis;

import java.nio.file.Path;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.content.Media;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeTypeUtils;
import com.videoagent.AppProperties;

/**
 * Same OpenAI-compatible endpoint and key as the chat model, only the model name is switched per call
 * (e.g. qwen-plus for text, qwen3-vl-plus for images). Spring AI sends local images as base64 data URLs.
 */
@Component
public class SpringAiVisionClient implements VisionClient {

    private final ChatClient chatClient;
    private final String model;

    public SpringAiVisionClient(ChatClient.Builder builder, AppProperties props) {
        this.chatClient = builder.build();
        this.model = props.agent().visionModel();
    }

    @Override
    public String describe(List<Path> frames, String prompt) {
        Media[] images = frames.stream()
                .map(p -> new Media(MimeTypeUtils.IMAGE_JPEG, new FileSystemResource(p)))
                .toArray(Media[]::new);
        return chatClient.prompt()
                .user(u -> u.text(prompt).media(images))
                .options(OpenAiChatOptions.builder().model(model).build())
                .call()
                .content();
    }

    @Override
    public String model() {
        return model;
    }
}
