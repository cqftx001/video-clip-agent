package com.videoagent.clip;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SpringAiClipPlanner implements ClipPlanner {

    static final String SYSTEM_PROMPT = """
            你是一名中文视频剪辑助手。用户会给你一段视频的逐字稿（每行一个完整句子：句段ID或ID区间 [开始时间 时长] 原文）、
            之前分析出的核心观点和非核心片段，以及剪辑目标。请挑出要保留的原声片段，拼成一个精简版。

            规则：
            1. 每个片段是连续的若干整行 from..to：from 用某一行的第一个 ID，to 用某一行的最后一个 ID，不能只取半行。
            2. 片段按视频原来的顺序排列，互不重叠。
            3. 优先保留核心观点的证据句段，尤其是结论和它的限定条件；跳过非核心片段（片头、广告、闲聊等）。
            4. 所有片段的时长加起来不能超过目标时长。每行的时长已经写在逐字稿里，请自己加一下，宁可短一点。
            5. 宁可少选几句，也不要让一个观点只剩半截：选了结论，就把结论那几句选完整。
            6. reason 写这一段为什么保留，不超过 15 字，例如“核心结论”“例子”“限定条件”。
            只能使用逐字稿里出现过的句段 ID，不要写时间。
            """;

    private final ChatClient chatClient;
    private final String apiKey;

    public SpringAiClipPlanner(ChatClient.Builder builder, @Value("${spring.ai.openai.api-key:}") String apiKey) {
        this.chatClient = builder.build();
        this.apiKey = apiKey;
    }

    @Override
    public ClipDraft plan(String prompt, String feedback) {
        String user = feedback == null ? prompt : prompt + "\n\n上一版方案的问题（请修改后重新给出完整方案）：\n" + feedback;
        return chatClient.prompt().system(SYSTEM_PROMPT).user(user).call().entity(ClipDraft.class);
    }

    @Override
    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.equals("not-set");
    }
}
