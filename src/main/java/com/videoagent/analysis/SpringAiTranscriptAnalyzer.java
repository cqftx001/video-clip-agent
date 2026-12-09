package com.videoagent.analysis;

import com.videoagent.transcript.TranscriptSegment;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Baseline analyzer: one prompt that contains the whole transcript, no tools ("transcript-only").
 * M3 will add an agent with tools (context lookup, frames) and compare against this baseline.
 *
 * Spring AI's .entity(AnalysisDraft.class) adds a JSON schema to the prompt and parses the reply
 * into the record, so there is no hand-written JSON parsing here.
 */
@Component
public class SpringAiTranscriptAnalyzer implements TranscriptAnalyzer {

    static final String SYSTEM_PROMPT = """
            你是一名严谨的中文视频内容分析助手。用户会给你一段视频的逐字稿，每行格式是：
            句段ID [开始时间] 原文
            请只根据逐字稿内容分析，不要补充逐字稿里没有的事实。

            输出要求：
            1. oneLiner：一句话说清这段视频的核心主张（30 字以内）。
            2. summary：300–600 字的完整总结，让没看过视频的人能复述“主张是什么、依据是什么、在什么条件下成立”。
               每个关键事实后面用方括号标出出处句段，例如“成本下降了一半[S0012]”。
            3. claims：3–8 条核心观点，按视频中出现的顺序。每条包含：
               - claim：观点本身，一句话；
               - qualifier：成立的前提或限定条件，没有就留空字符串；
               - evidence：1–3 段证据。每段写 from 和 to 两个句段 ID（连续区间，单句时 to 与 from 相同），
                 以及 note（不超过 8 个字的说明，例如“实验前提”“结果演示”“反例”）。
                 如果结论和它的限定条件在视频的不同位置，两处都要作为证据列出。
            4. audiences：2–3 条受众推荐。who 写具体人群，reason 写他们的需求和看完能得到什么，
               evidence 列出能说明这一点的句段 ID。

            引用规则（非常重要）：
            - 只能使用逐字稿里出现过的句段 ID，格式必须是 S 加 4 位数字，例如 S0007。
            - 不要写任何时间戳，时间由程序根据 ID 查出来。
            - 每段证据尽量短，只覆盖真正支撑观点的几句话，不要超过 8 句。
            """;

    private final ChatClient chatClient;
    private final String apiKey;
    private final String model;

    public SpringAiTranscriptAnalyzer(ChatClient.Builder builder,
                                      @Value("${spring.ai.openai.api-key:}") String apiKey,
                                      @Value("${spring.ai.openai.chat.options.model:}") String model) {
        this.chatClient = builder.build();
        this.apiKey = apiKey;
        this.model = model;
    }

    @Override
    public AnalysisDraft analyze(String title, List<TranscriptSegment> segments) {
        return chatClient.prompt()
                .system(SYSTEM_PROMPT)
                .user(buildUserPrompt(title, segments))
                .call()
                .entity(AnalysisDraft.class);
    }

    /** "S0001 [00:12] 原文" per line. The time is only there to help the model; it must cite the ID. */
    static String buildUserPrompt(String title, List<TranscriptSegment> segments) {
        StringBuilder sb = new StringBuilder();
        sb.append("视频标题：").append(title).append("\n\n逐字稿：\n");
        for (TranscriptSegment s : segments) {
            sb.append(s.getSegKey()).append(" [").append(mmss(s.getStartMs())).append("] ")
                    .append(s.getText()).append('\n');
        }
        return sb.toString();
    }

    static String mmss(long ms) {
        long sec = ms / 1000;
        return String.format("%02d:%02d", sec / 60, sec % 60);
    }

    @Override
    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.equals("not-set");
    }

    @Override
    public String name() {
        return "openai-compatible:" + model;
    }
}
