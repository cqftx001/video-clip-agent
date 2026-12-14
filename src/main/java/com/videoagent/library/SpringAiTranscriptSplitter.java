package com.videoagent.library;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SpringAiTranscriptSplitter implements TranscriptSplitter {

    static final String SYSTEM_PROMPT = """
            你在为一个视频素材库做索引。用户会给你一段视频的逐字稿，每行是：句段ID或ID区间 [时长] 原文。
            请按话题把它切成连续的段落，以后有人会按主题搜索这些段落，并把搜到的段落剪进合集。

            规则：
            1. 一段只讲一个话题，单独拿出来能看懂；通常 15 到 60 秒。话题变了就另起一段，同一个话题不要切碎。
            2. 从第一行到最后一行，每一行都要属于某一段，按顺序排列，不重叠、不遗漏。
            3. from、to 照抄逐字稿里的句段 ID，例如 S0005。
            4. kind：有实际内容的写“正文”；完全没有内容的写“片头”“片尾”“广告”“歌词”或“闲聊”。
               求关注求点赞算“片尾”。开场白里提出了问题或点明了主题，算“正文”。拿不准就写“正文”。
            5. summary：一句话写清这段讲了什么，40 字以内，写出具体的对象、原因和结论，不要写“本段介绍了……”。
               逐字稿来自语音识别，有同音错字。能从上下文确定的专有名词，在 summary 里写正确的写法。
            """;

    private final ChatClient chatClient;
    private final String apiKey;

    public SpringAiTranscriptSplitter(ChatClient.Builder builder, @Value("${spring.ai.openai.api-key:}") String apiKey) {
        this.chatClient = builder.build();
        this.apiKey = apiKey;
    }

    @Override
    public SplitDraft split(String prompt) {
        return chatClient.prompt().system(SYSTEM_PROMPT).user(prompt).call().entity(SplitDraft.class);
    }

    @Override
    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.equals("not-set");
    }
}
