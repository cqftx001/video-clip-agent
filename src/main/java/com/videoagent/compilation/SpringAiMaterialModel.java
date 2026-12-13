package com.videoagent.compilation;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Searching and scoring are two calls: qwen-plus does not call tools when it is also asked for JSON. */
@Component
public class SpringAiMaterialModel implements MaterialModel {

    static final String SEARCH_PROMPT = """
            你在为一个视频合集找素材。素材库里有很多视频片段，用户给你一个主题，你要把库里和主题相关的片段尽量找全。
            系统已经用主题原话搜过一次，结果附在后面。

            你有两个工具：
            - searchLibrary(query)：用一句话搜索素材库。搜索只按字面和大意匹配，不会推理，
              所以主题比较概括时，要把它拆成具体的事物、做法或例子，分别去搜。
              例如主题是“省钱的办法”，可以分别搜“买菜怎么挑便宜的”“空调怎么省电”。
            - getContext(id)：看某个片段前面和后面各讲了什么。片段没头没尾、或者像是话题只讲了一半时用。

            步骤：
            1. 看已有结果，了解库里大概有哪些内容，想一想主题还可能包括哪些具体方面，逐个去搜。
               一次只搜一个方面，用短句。优先搜和已有结果同类的内容，不要去搜库里明显不会有的专业名词。
               已经搜到的内容不用重复搜。
            2. 新的搜索没有带来相关的新片段时，就停下来。次数有限，用完会告诉你。
            3. 主题本身就很具体、已有结果已经够了，可以不再搜索。
            最后用一两句中文告诉用户：找到了哪些方面，哪些方面库里没有。只说工具返回过的内容，不要写片段编号。
            """;

    static final String SCORE_PROMPT = """
            你在为一个视频合集挑选素材。用户会给你合集的主题和一批候选片段，每个片段有编号、来源视频、一句总结和原文。
            请给每个片段打分。想象合集的标题就是这个主题，观众单独看到这个片段：
            3 = 直接在讲这个主题；
            2 = 明确讲了主题的一个方面，或者是一个贴切的例子；
            1 = 提到了相同的词或同一个对象，但讲的是另一件事，观众会觉得跑题；
            0 = 无关。

            规则：
            1. 每个片段都要打分，id 照抄片段编号。先写 reason，再打分。
            2. reason 用不超过 20 个字写这个片段实际讲了什么，不要为了说它相关而解释。
               关系要靠“间接”“隐含”“作为背景”才说得通的，最多 1 分。
            3. 主题问的是一件具体的事，而片段没有回答这件事，最多 1 分，即使讲的是同一个对象。
            4. 主题是概括的说法时，符合它的具体例子算 2 分或 3 分，原文不需要出现主题里的词。
            5. 两个片段讲的是同一件事、放在一起会重复时，在后一个的 sameAs 里写前一个的编号；否则写 null。
               同一类的不同例子、同一个对象的不同方面都不算重复。
            原文来自语音识别，会有同音错字，按上下文理解即可。
            """;

    private final ChatClient chatClient;
    private final String apiKey;

    public SpringAiMaterialModel(ChatClient.Builder builder, @Value("${spring.ai.openai.api-key:}") String apiKey) {
        this.chatClient = builder.build();
        this.apiKey = apiKey;
    }

    @Override
    public String search(String prompt, MaterialTools tools) {
        return chatClient.prompt().system(SEARCH_PROMPT).user(prompt).tools(tools).call().content();
    }

    @Override
    public ScoreDraft score(String prompt) {
        return chatClient.prompt().system(SCORE_PROMPT).user(prompt).call().entity(ScoreDraft.class);
    }

    @Override
    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank() && !apiKey.equals("not-set");
    }
}
