package com.videoagent.clip;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SpringAiClipPlanner implements ClipPlanner {

    /**
     * The model only scores lines. It does not add up durations (in real tests it got the sum wrong in
     * 2 of 3 runs); the program picks the best-scoring lines that fit the target.
     */
    static final String SYSTEM_PROMPT = """
            你是一名中文视频剪辑助手。用户会给你一段视频的逐字稿（每行一个完整句子：句段ID或ID区间 [开始时间 时长] 原文）、
            之前分析出的核心观点和非核心片段，以及剪辑目标。程序会按你的打分，在目标时长内挑出总分最高的句子拼成精简版。

            请给值得保留的行打分：
            3 = 必须保留：全片的核心结论（通常是讲者最后推荐的做法）、结论的限定条件，以及“提出的问题 + 它的回答”；
            2 = 重要：支撑结论的关键理由、对比、例子；
            1 = 可有可无：补充说明、过渡。
            核心观点的证据句段程序会自动算 3 分；没列出的行算 1 分（时间有富余时用来补足）；非核心片段不会被保留。

            规则：
            1. unit 照抄逐字稿那一行开头的标签，例如 "S0005-S0007" 或 "S0008"。
            2. 想让观众听懂一个结论，就把它依赖的前提也打上分：问题和答案打同样的分；以“就是”“所以”“这个方案的问题是”开头、
               接着上一行说的行，和上一行打同样的分。
            3. 打分要有区分度：3 分的行加起来最好不超过目标时长。
            4. reason 写这一行为什么保留，不超过 15 字，例如“核心结论”“例子”“限定条件”。
            """;

    private final ChatClient chatClient;
    private final String apiKey;

    public SpringAiClipPlanner(ChatClient.Builder builder, @Value("${spring.ai.openai.api-key:}") String apiKey) {
        this.chatClient = builder.build();
        this.apiKey = apiKey;
    }

    @Override
    public ClipDraft plan(String prompt) {
        return chatClient.prompt().system(SYSTEM_PROMPT).user(prompt).call().entity(ClipDraft.class);
    }

    @Override
    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.equals("not-set");
    }
}
