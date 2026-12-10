package com.videoagent.analysis;

import com.videoagent.transcript.TranscriptSegment;
import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Two modes with the same output:
 *  - baseline ("transcript-only", M2): one prompt with the whole transcript, no tools;
 *  - agent (M3): the same prompt plus two tools (context lookup, look at frames) the model may call.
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
            逐字稿可能来自语音识别，会有同音错字（例如“重视”其实是“重试”）。能从上下文确定的错字可以按正确意思理解；
            意思不明的词不要猜测含义，更不要据此写成观点，可以在 qualifier 里写“转写不清，需回看”。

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
               - visual：画面观察编号列表（只有调用过看画面工具才会有），没有就写 []。
            4. audiences：2–3 条受众推荐。who 写具体人群，reason 写他们的需求和看完能得到什么，
               evidence 列出能说明这一点的句段 ID。

            引用规则（非常重要）：
            - 只能使用逐字稿里出现过的句段 ID，格式必须是 S 加 4 位数字，例如 S0007。
            - 不要写任何时间戳，时间由程序根据 ID 查出来。
            - 每段证据尽量短，只覆盖真正支撑观点的几句话，不要超过 8 句。
            """;

    /**
     * M3 agent mode = the baseline prompt + when to use the two tools. Same output format, so both modes
     * go through the same CitationValidator and can be compared on the same video.
     */
    static final String AGENT_EXTRA_PROMPT = """

            你还可以调用两个工具（先查证，再输出最终 JSON）：
            - getContext(segmentId, radius)：查看某句前后的原文。遇到“提升了三成”“比之前快”这类结论，
              先核对指标、比较对象和实验条件，把条件写进 qualifier。
            - lookAtFrames(fromId, toId, question)：截取该区间的画面，让视觉模型回答 question，返回画面观察 V1、V2…。
              在逐字稿说不清、画面可能有答案时使用，例如讲者说“看这张图”“大家看屏幕”“如图所示”“这里”，
              关键数字、结果只出现在画面上，或者某句话转写含糊、意思不明（画面上的字幕、幻灯片、场景常常能说明）。
              次数有限，不要为了凑证据去看画面。
            写结论前先检查：有没有意思不明、可能是错字的关键句？有的话先用 getContext 看上下文，仍不明白再用 lookAtFrames 看画面。
            画面观察的使用规则：
            - 观察能确认的内容，才能写进观点；观察说“看不清/无法确认”时，不要据此下结论，
              可以在 qualifier 里写“需回看画面确认”。
            - 某个观点用到了画面观察，就在这个观点的 visual 字段里写观察编号，例如 ["V1"]；evidence 仍然要写句段 ID。
              没用到画面就写空数组 []。summary 正文里只用 [S0012] 这种句段引用，不要写 V 编号。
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

    /**
     * Spring AI runs the tool loop for us: it sends the @Tool methods as function definitions, executes
     * the calls the model asks for, sends the results back, and stops when the model returns the final
     * answer, which .entity() then parses. Our tools enforce their own call budgets, so the loop ends.
     */
    @Override
    public AnalysisDraft analyzeWithTools(String title, List<TranscriptSegment> segments, VideoTools tools) {
        return chatClient.prompt()
                .system(SYSTEM_PROMPT + AGENT_EXTRA_PROMPT)
                .user(buildUserPrompt(title, segments))
                .tools(tools)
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
