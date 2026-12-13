# 视频理解与精剪 Agent（video-clip-agent）

上传一段中文演讲 / 课程 / 技术分享视频，得到带时间戳的逐字稿；后续里程碑在此基础上生成可点击回看的总结、观点与证据，以及按时长的原声精剪。

技术栈：Java 21 · Spring Boot 3.3 · Spring Data JPA · PostgreSQL 16（pgvector 镜像）· Flyway · FFmpeg · OpenAI 兼容语音转写接口 · 原生 HTML/JS 页面。
M2 用 Spring AI 1.1（OpenAI 兼容接口）做内容分析；M3 加了链接导入，以及能查上下文、按需抽帧看图的 Agent 模式。

## 界面

| 分析：一句话结论、总结、带证据的观点 | 精剪：原片里保留了哪些部分、每段为什么留下 |
|---|---|
| ![分析：英文演讲](docs/screenshots/analysis.png) | ![精剪：英文演讲 60 秒](docs/screenshots/clip.png) |
| ![分析：中文新闻](docs/screenshots/analysis-news.png) | ![精剪：中文新闻 15 秒](docs/screenshots/clip-news.png) |

演示视频：一段英文演讲（按“自动识别”语言转写）、一段中文新闻。截图只截右侧结果面板。

## 里程碑进度

| 阶段 | 内容 | 状态 |
|---|---|---|
| M1 转写与回跳 | 上传、后台处理、字幕导入或云端转写、播放器、可点击逐字稿、持久化 | ✅ 完成（见下方验证状态） |
| M2 可独立阅读的总结 | 观点 + 证据 ID、完整总结、受众分析、只读转写基线、程序校验引用 | ✅ 代码完成（真实模型尚未跑，见 M2 验证状态） |
| M3 链接与视觉补证 | 链接导入、上下文查询、按需抽帧看图、引用校验 | ✅ 代码完成（真实视觉模型尚未跑，见 M3 验证状态） |
| M4 原声精剪 | 给目标时长 → 模型给整句打分 → 程序背包挑句 → 切点对齐停顿 → FFmpeg 拼接 + 新字幕 | ✅ 最小版本完成（局部改稿、版本对比未做） |

## 本地运行

需要：JDK 21、Maven 3.9、Docker、ffmpeg / ffprobe（macOS：`brew install ffmpeg`）。

```bash
docker compose up -d      # PostgreSQL，第一次启动时自动建表
mvn spring-boot:run
# 打开 http://localhost:8080
```

`mvn test` 会用 Testcontainers 自动启动临时的 PostgreSQL，只需要 Docker 在运行。

不需要任何密钥就能演示：上传视频时同时选一个 `.srt` 字幕文件即可。

```bash
./samples/make_sample_video.sh      # 生成 90 秒测试视频，画面是秒数计时器，0s/45s/85s 有提示音
# 页面上传 samples/sample.mp4 + samples/sample.srt
```

**适用范围**：以讲话为主的视频（演讲、课程、技术分享、访谈）。逐字稿来自语音；纯画面、纯音乐的视频不在范围内。

### 语音转写（推荐：本地 whisper.cpp + VAD，免费、不出网）

```bash
brew install whisper-cpp
# 模型放到 ./data/models/（data/ 不进 git）
#   ggml-large-v3-turbo.bin  (~1.6GB)  https://huggingface.co/ggerganov/whisper.cpp
#   ggml-silero-v5.1.2.bin   (~1MB, VAD) https://huggingface.co/ggml-org/whisper-vad
whisper-server -m data/models/ggml-large-v3-turbo.bin --host 127.0.0.1 --port 9000 \
  --inference-path /v1/audio/transcriptions -l auto --convert \
  --vad --vad-model data/models/ggml-silero-v5.1.2.bin

export ASR_BASE_URL=http://127.0.0.1:9000/v1 ASR_API_KEY=local ASR_MODEL=large-v3-turbo
export ASR_HOTWORDS="Redis, Canal, binlog"   # 可选：视频里会出现的专有名词，减少同音错字
# 精剪找停顿：用同一个 silero 模型做 VAD（有背景音乐也能找到人声之间的停顿）
export VAD_COMMAND=whisper-vad-speech-segments VAD_MODEL=data/models/ggml-silero-v5.1.2.bin
```

**语言**：上传时选“中文 / 英文 / 自动识别”，默认中文。程序每次请求都带上语言，所以 whisper-server 用 `-l auto` 启动，选“自动识别”时才由模型自己判断（实测：英文演讲被强制按中文转写，前后两分钟全是重复的乱码；中文提示词也只在中文时才发）。

**一定要开 VAD**：实测在 30 秒纯音乐片头上，Whisper 以很高的置信度“听出”了“请不吝点赞 订阅 转发 打赏支持明镜与点点栏目”，置信度阈值拦不住；开 VAD 后纯音乐段不送去转写，幻听消失，时间轴仍是原视频的。不支持 VAD 的服务（如 OpenAI whisper-1）由 `SegmentCleaner` 里的已知幻听短语黑名单兜底。

也可以用任何 OpenAI 兼容、返回 `verbose_json` 分段的云端转写服务：

```bash
export ASR_API_KEY=sk-...                       # 必填
export ASR_BASE_URL=https://api.openai.com/v1   # 可换成任何 OpenAI 兼容的转写服务
export ASR_MODEL=whisper-1                      # 需要支持 response_format=verbose_json
mvn spring-boot:run
```

要生成分析（M2），配置任意 OpenAI 兼容的对话接口：

```bash
export LLM_API_KEY=sk-...                       # 必填；本地 Ollama 随便填一个非空值
export LLM_BASE_URL=https://api.openai.com      # 不带 /v1。DeepSeek: https://api.deepseek.com；Ollama: http://localhost:11434
export LLM_MODEL=gpt-4o-mini                    # 或 deepseek-chat、qwen2.5:7b ……
mvn spring-boot:run
```

M3 的 Agent 模式还会调用一个能看图的模型（同一个地址和密钥，只换模型名）：

```bash
export VISION_MODEL=qwen3-vl-plus               # 默认值。百炼：qwen3-vl-plus；OpenAI：gpt-4o-mini
```

百炼（通义）示例：`LLM_BASE_URL=https://dashscope.aliyuncs.com/compatible-mode`，`LLM_MODEL=qwen-plus`，`VISION_MODEL=qwen3-vl-plus`。

数据库用 `docker compose up -d` 启动（本机 15437 端口，数据在 Docker 卷里）；视频文件和 Agent 截的画面存在 `./data/videos/`。重启不丢。

表结构由 Flyway 管理（`src/main/resources/db/migration`），Hibernate 只校验不建表；改表要新加一个 `V2__xxx.sql`，不要改已有的文件。

## 处理流程（M1）

```
POST /api/videos (视频 + 可选 .srt)
  → 存文件、写 video_asset(status=UPLOADED)，立即返回 202
  → @Async 后台任务：
      status=PROCESSING
      ffprobe 读时长
      有 .srt → SrtParser 解析
      没有    → ffmpeg 抽单声道 16kHz 32kbps mp3 → Whisper verbose_json → 句段
      SegmentCleaner：排序、去空、截到视频时长内
      写 transcript_segment（S0001, S0002 …），status=READY
  → 页面每 2 秒轮询 GET /api/videos/{id}，READY 后加载逐字稿
```

| 接口 | 说明 |
|---|---|
| `POST /api/videos` | multipart：`file`（必填）、`subtitle`（可选 .srt） |
| `GET /api/videos` / `GET /api/videos/{id}` | 列表 / 状态 |
| `GET /api/videos/{id}/segments` | 逐字稿，`[{id:"S0001", startMs, endMs, text}]` |
| `GET /api/videos/{id}/stream` | 视频文件，支持 Range（206），浏览器才能拖动和跳转 |
| `POST /api/videos/{id}/retry` | 失败后重试 |

## 处理流程（M2：只读转写基线）

```
POST /api/videos/{id}/analysis      （视频必须已 READY，且配置了 LLM_API_KEY）
  → 写 analysis(status=RUNNING, mode=transcript-only)，立即返回 202
  → @Async 后台任务：
      读逐字稿，拼成 "S0001 [00:12] 原文" 一行一句（超过 6 万字直接报错，长视频分段以后再做）
      一次 Spring AI 调用：ChatClient …call().entity(AnalysisDraft.class)
        模型输出 oneLiner / summary（正文里用 [S0012] 标出处）/ claims / audiences，只写句段 ID
      CitationValidator（纯代码）逐条检查引用 → 换算成毫秒
      claim + claim_evidence + analysis(DONE) 在一个事务里写入
  → 页面每 2 秒轮询 GET /api/videos/{id}/analysis
```

| 接口 | 说明 |
|---|---|
| `POST /api/videos/{id}/analysis` | 开始一次新分析（每次都是新的一行，旧结果保留，方便 M3 做对比） |
| `GET /api/videos/{id}/analysis` | 最新一次分析：总结、观点（证据已换算成毫秒）、受众、引用统计 |

**引用校验规则**（`CitationValidator`，不再调第二次模型）：
1. ID 必须存在于**这个视频**的逐字稿里。查找表只装了本视频的句段，所以别的视频的 ID 不可能通过。
2. `S12`、`s0012` 这种写法会规范成 `S0012`；`00:12` 这种时间戳直接判无效。
3. 区间倒着写（S0006→S0004）就交换；超过 8 句的区间判无效（太宽的区间等于没给证据）。
4. 区间终点不能超过视频时长。
5. 无效引用被删掉；一条观点如果一个有效证据都不剩，整条不展示（记为 claimsDropped）。
6. 每次分析都记录 `citationsTotal / citationsValid / rejectedCitations`，评测时“引用有效率”直接从库里取。

程序只能保证引用**存在且合法**；引用的那几句话**是否真的支撑**这个观点，要在评测时人工看原片判断。

## 处理流程（M3：链接导入 + Agent）

**链接导入**：首页“粘贴视频链接”，或 `POST /api/videos/import {"url": "...mp4", "subtitleUrl": "...srt"}`。
只支持 **https 直链**（打开就是视频文件本身）；B 站 / YouTube 这类网页分享链接要解析平台页面，没做。

```
POST /api/videos/import
  → 校验 URL（只收 https；解析域名，内网 / 本机 / 云元数据地址直接 400）
  → 写 video_asset(source=URL)，立即 202
  → @Async 后台任务：下载（手动跟随 ≤3 次跳转，每一跳重新校验；超 2GB 中止；先写 .part 再改名）
      → ffprobe 读不出时长 = 下到的不是视频（多半是网页），报错提示“请用直链”
      → 之后和上传完全一样（字幕 / ASR → 句段）
```

**Agent 分析**：页面上“Agent 分析”按钮，或 `POST /api/videos/{id}/analysis?mode=agent`。

```
和基线同一个提示词 + 两个工具（Spring AI @Tool），输出格式完全一样：
  getContext(segmentId, radius)          查某句前后原文，核对“提升三成”的比较对象和条件     每次分析 ≤10 次
  lookAtFrames(fromId, toId, question)   在区间 1/4、2/4、3/4 处 ffmpeg 截 3 张图（768px）
                                          → 视觉模型回答 question → 画面观察 V1、V2 …          每次分析 ≤4 次
Spring AI 负责工具循环：模型要调工具 → 执行 Java 方法 → 结果发回 → 直到模型给出最终 JSON
模型在观点的 visual 字段里引用 V1；CitationValidator 检查 V1 确实是本次分析里看过、且看成功的
保存：观点 + 画面证据（claim_evidence.visual_key）+ frame_observation + 工具调用日志（JSON）
```

| 接口 | 说明 |
|---|---|
| `POST /api/videos/import` | 链接导入 |
| `POST /api/videos/{id}/analysis?mode=agent` | Agent 分析（默认 `transcript-only` 基线） |
| `GET /api/videos/{id}/analyses` | 这个视频所有分析（模式、引用有效率、工具次数、抽帧张数、耗时），页面下拉框切换对比 |
| `GET /api/videos/{id}/analyses/{aid}` | 某一次分析的完整结果，含画面观察和工具日志 |
| `GET /api/videos/{id}/analyses/{aid}/frames/V1/2` | V1 的第 2 张截图 |

| `POST /api/videos/{id}/clips` | M4 精剪，body `{"targetSeconds":60,"goal":"只留结论"}`，返回 202 |
| `GET /api/videos/{id}/clips` / `/clips/{cid}` | 精剪列表 / 某一版：片段、原片与成片时间、是否改过、耗时 |
| `GET /api/videos/{id}/clips/{cid}/video`、`/subtitles.vtt`、`/subtitles.srt` | 成片、网页字幕、下载字幕 |

## 处理流程（M4：原声精剪）

1. **整句单元**：断句器在长句的“，”处也会切，所以先把句段合成“完整句子单元”（到下一个句末标点为止，最多 4 段）；以“这个/就是/所以/但是…”开头、靠上一句才能听懂的句子，和上一句并成一个单元（实测成片开头是“这个方案的问题是…”，却没有说是哪个方案）。给模型看的逐字稿每行就是一个单元：`S0005-S0007 [01:09 30.0s] 原文`，时长是整句的时长。
2. **打分（模型 + 分析结果）**：同时给最近一次分析的核心观点和证据 ID、非核心片段、目标秒数和用户要求。模型只返回 `[{unit, score, reason}]`（3 必须保留 / 2 重要 / 1 可有可无），**不算时长**。然后程序再定两条规则：
   - **被核心观点引用为证据的句子至少 3 分**（短于 1.5 秒的碎句除外：实测“这些话”“28了？”这种 0.7 秒的碎片被保底带进来，30 秒的精剪被切成 5 段）。实测里 prompt 写明“核心结论必须 3 分”，qwen-plus 还是给全片的结论只打了 2 分；而 M2 分析已经把它引用为证据，而且引用是程序校验过的，比模型这一次的打分稳定。
   - 非核心片段（片头、广告…）一律不选；其余没打分的句子算 1 分，时间有富余时用来补足。
3. **挑选（代码，`ClipPlanValidator`）**：ID 必须存在（写 `S0005-S0007`、`S0006`、`s5` 都能认到那一行）；对打了分的行做 **0/1 背包**：时长不超过目标的前提下，让“重要秒数”最多（3 分每秒算 16，2 分算 4，1 分算 1）。实测用“分数直接相加”时，两条 2 分的短句挤掉了 30 秒的核心结论，所以按秒加权。分数写进每段的理由（`[3] 核心结论`），日志里也打印模型的原始打分；按视频顺序排好，相邻的行合成一段。用不到目标 80% 时页面给提示。
4. **对齐停顿**：
   - 转写的句子时间是估计值（实测偏 0.6–1.4 秒）。用 `ffmpeg silencedetect` 找出静音区间：切点已在停顿里就不动；否则挪到最近的停顿边缘，但**往片段外最多 0.3 秒、往片段里最多 1.5 秒**；都没有就按转写时间切，页面对这段标 ⚠。往外不能多挪：实测开头往前挪 1.4 秒，把上一句的尾巴“而且会一直被读到”带进了成片。
   - 停顿从哪来：ffmpeg silencedetect（按音量）的结果，加上配置了 `VAD_COMMAND` / `VAD_MODEL` 时 silero VAD 找到的“人声之间的空隙”，两者取并集。实测抖音脱口秀全程有背景音乐：silencedetect 147 秒只找到 2 处停顿，VAD 找到 15 处；但只用 VAD 时，合成语音里一处 0.23 秒的停顿被 VAD 的补边吞掉了，切点从 2/2 落在停顿里退到 0/2，所以两者都要。
   - **实测局限**：脱口秀这种连着说的视频，句子边界上本来就没有停顿（VAD 找到的停顿离切点 2.4–6.8 秒，是笑声、换气处），所以“切点在停顿里”只从 0/10 提到 1/8。这种视频只能按句子边界切；转写边界核对过，没有切掉字。
5. **渲染（`MediaTools.renderClip`）**：一条 ffmpeg 命令，`trim/atrim` 截出每段、`setpts` 把每段时钟归零、`concat` 首尾相接，重新编码 H.264 + AAC。
6. **新字幕（`ClipTimeline`）**：成片里第 k 段的时间 = 前 k-1 段时长之和 + 段内偏移。把保留的句子换算到新时间轴，写 `.srt`（下载）和 `.vtt`（网页 `<track>` 直接显示）。

文件在 `data/videos/clips/{精剪ID}.mp4/.srt/.vtt`，表 `clip_job` 存目标、要求、片段（JSON：句段 ID、原句时间、对齐后切点、是否在停顿里、成片起点、理由）、警告、选片和渲染耗时。

### 数据表

- `video_asset`：素材 ID、来源、文件路径、时长、状态、转写来源、错误信息
- `transcript_segment`：视频 ID、序号、稳定 ID（`S0001`）、开始/结束毫秒、原文
- `analysis`：视频 ID、状态、模式（`transcript-only` / `agent`）、模型名、一句话结论、总结、非核心片段（JSON）、引用统计、错误信息
- `claim` + `claim_evidence`：观点、限定条件；每条证据存起止句段 ID 和**已换算好的**起止毫秒、短说明；M3 画面证据多一个 `visual_key`（V1）
- `frame_observation`（M3）：分析 ID、V 编号、句段区间、截图时间点、问题、视觉模型回答、是否成功。截图文件在 `data/videos/frames/{分析ID}/V1_1.jpg`
- `analysis` 在 M3 多了 `tool_call_count / frame_count / tool_log_json`，评测的“模型调用、抽帧次数”直接从库里取

## 设计取舍（面试时可以这样讲）

- **句段用稳定 ID，模型只引用 ID，不写时间。** 时间由程序从 ID 查出来，所以“引用是否存在、是否越界”可以用代码校验，模型编不出不存在的时间戳。
  *Segments get stable IDs; the LLM cites IDs and the program resolves them to time ranges, so citation validity is checked by code, not trusted from the model.*
- **两个有界线程池 + 数据库状态字段，不引入 MQ / 独立 worker。** 剪辑和转写用媒体池，分析用模型池，互不阻塞；队列满了返回 429。重启后没做完的任务自动续跑，最多启动 3 次。只支持单实例。实测见 [docs/measurements.md](docs/measurements.md)。
  *Two bounded pools keep analysis from waiting behind video work; a full queue answers 429. Jobs cut off by a restart are resumed (at most 3 starts). Single instance only.*
- **有字幕先用字幕，没有才调云端 ASR。** 省钱、可离线测试；转写服务藏在 `SpeechToText` 接口后面，换供应商只改一个类。
  *Subtitles first, cloud ASR only as fallback; the provider sits behind a small interface so it can be swapped or faked in tests.*
- **先抽小体积音频再上传。** Whisper 接口单文件上限 25 MB，单声道 32 kbps 一小时约 14 MB。
  *The ASR upload limit is 25 MB; mono 32 kbps audio is about 14 MB per hour.*
- **视频接口返回 `Resource`。** Spring MVC 会自动处理 Range 请求返回 206，浏览器跳转时只下载需要的部分。
  *Returning a Resource lets Spring answer Range requests with 206, which the browser needs to seek.*
- **结构化输出用 Spring AI 的 `.entity(Record.class)`。** 它把 JSON Schema 加进提示词并把回复解析成 Java record，不用手写 JSON 解析；接口换成 DeepSeek / 通义 / Ollama 只改环境变量。
  *Spring AI's `.entity()` adds the JSON schema to the prompt and maps the reply to a record; any OpenAI-compatible provider works by changing env vars.*
- **引用校验用代码，不用第二个模型。** “ID 存不存在、是否越界”是确定性问题，代码判断又快又可测；“是否真的支撑”才需要人工或模型评判，放到评测里做。
  *Existence/bounds checks are deterministic, so plain code does them (and is unit-tested); semantic support is left to the eval.*
- **观点单独建表，受众存 JSON 字符串。** 观点的证据 M4 精剪要复用、要按区间查；受众只展示不查询，一个 JSON 列就够。
  *Claims get tables because M4 reuses their evidence ranges; audience notes are display-only, so one JSON column is enough.*
- **每次分析新增一行，不覆盖。** M3 加了工具（上下文查询、抽帧）以后，可以拿同一视频的“只读转写基线”和 Agent 版本对比。
  *Each run is a new row, so the transcript-only baseline can be compared with the M3 agent on the same video.*
- **时间统一用毫秒存储**，只在播放器（秒）和 FFmpeg 边界换算。
- **（M3 后）转写后处理**：Whisper 按 10–30 秒的窗口切段，会把词从中间截断；`SentenceSplitter` 把文字拼起来按 。！？ 重新切句，每个字按所在段时长平均分时间来估算句子起止。字幕文件是人切的，保持原样。
  *ASR windows cut words in half, so the text is re-cut at sentence ends; times are estimated per character.*
- **（M3 后）总结只写核心内容**：模型先把片头、广告、歌词、闲聊等标成“非核心片段”（offTopic，句段区间 + 类型），总结 100–200 字、观点 3–5 条只基于核心内容。删掉了“适合谁看”：它是推测，没有可核对的原文依据，最容易幻觉。非核心片段以后给 M4 精剪当“可以剪掉”的候选。
  *The model marks intro/ads/lyrics as off-topic ranges; the summary is short and only uses core content. "Who should watch" was removed because it can't be checked against the source.*
- **（M3 后）Agent 拆成两次调用**：真实测试中，只要请求里同时有 `.entity()` 附加的“按这个 JSON 格式输出”，qwen-plus 就一次工具都不调；去掉格式说明后会调用。所以第一步带工具查证、只写查证记录，第二步不带工具、生成 JSON。
  *With the JSON-format instructions in the same request, qwen-plus never called a tool; splitting "check with tools" and "write JSON" fixed it.*
- **（M3）链接导入要防 SSRF。** 服务器替用户去请求一个用户给的 URL，如果不检查，别人可以让它去读内网或云服务器的元数据地址（169.254.169.254）。所以只收 https，先解析域名、拒绝内网/本机地址；跳转自己一跳一跳跟，每跳都重新检查。已知漏洞：检查和真正连接之间 DNS 可能被换（DNS rebinding），生产环境要在出口代理或连接时再校验。
  *The server fetches a user-supplied URL, so it checks every hop (https only, no private/loopback/link-local addresses). DNS rebinding between check and connect is a known gap.*
- **（M3）工具只有两个，且都有次数上限。** 工具越多模型越容易乱调；上限写在工具里面，超了就返回一句“次数已用完”，模型读到自然收尾，不需要在外面控制循环。工具出错（ID 不存在、看图失败）也是返回文字而不是抛异常，一次坏调用不会让整个分析失败。
  *Two tools, each with a hard budget enforced inside the tool; errors come back as text the model can read, so one bad call never kills the run.*
- **（M3）“按需”看画面，不是每秒截图。** 一小时视频每秒一帧是 3600 张图，太贵；只在模型判断“逐字稿说不清”时，对那几句截 3 张图。这也是 Agent 相对基线真正多出来的能力。
  *Frames are pulled only where the transcript is not enough, not sampled for the whole video.*
- **（M3）画面证据也要能校验。** 模型只能引用本次分析里真的看过、看成功的 V 编号；看图失败的观察存下来（方便复盘）但永远不能被引用。
  *A frame citation is valid only if that observation was really made in this run and succeeded.*
- **（M3）看图模型和对话模型共用一个 ChatClient，只按次覆盖模型名。** 百炼、OpenAI 都是“同一个地址 + 换 model”，不用再配一套密钥。
- **（M3）每次分析都存工具日志。** 失败的那次最需要复盘，所以失败时也保存日志。
- **（M4）模型判断重要性，代码做算术。** 这是试了三版才定下来的：
  1. 模型直接选句子、程序算总时长、超了退回改一次——实测 3 次里有超 14.7 秒、改了也没改对的；
  2. 再加“还超就在模型选的片段里做背包”——不超了，但模型只选了 32.5 + 42.2 秒两段，背包只能二选一，60 秒目标只剪出 42 秒，还丢了前面的铺垫；
  3. 现在：模型只给每句打 1–3 分，程序在**所有打分的句子**上做背包，目标是“重要秒数”最多。只调一次模型，不需要“退回重改”的循环。
  *The LLM scores sentences; a 0/1 knapsack picks the best-scoring set that fits the target. Earlier versions let the LLM add durations, and it got the sum wrong.*
- **（M4）切点挪进停顿，而不是相信句子时间。** 实测转写时间偏 0.6–1.4 秒：0.5 秒窗口时 6 个切点有 2 个切进话里；改成“往外先找 1.5 秒”后不切字了，但会带进上一句的尾巴；最后定为往外 0.3 秒、往里 1.5 秒，并在页面标出没找到停顿的切点。
- **（M4）删字段要考虑老库。** `ddl-auto: update` 只加列不删列，删掉实体里一个 NOT NULL 字段后老库插入直接报错，所以 `clip_job.revisions` 留着、恒为 0。正式项目应该用 Flyway 写迁移脚本。
  *ASR times are estimates, so each cut moves into the nearest pause found by silencedetect.*
- **（M4）重新编码而不是 `-c copy`。** 直接复制流只能在关键帧切，可能差好几秒；重新编码慢一些但切得准，一条 filter_complex 命令就能完成截取 + 拼接。
  *Stream copy can only cut on keyframes; re-encoding is slower but exact, and one filter_complex does trim + concat.*
- **（M4）字幕不重新转写，直接换算时间。** 成片里的每一句都来自原逐字稿，只需要把时间平移到新时间轴，又快又不会出新错字。
  *The clip's subtitles are the original sentences shifted to the new timeline, so no second ASR pass.*

## 验证状态（M1）

已验证：
- `mvn test`：10 个测试通过（SRT 解析、句段清洗、Whisper 响应解析、上传 → READY → 逐字稿 → Range 206 的集成测试、无字幕无密钥时给出明确错误）。
- 浏览器验收（Playwright，样例视频 + 样例字幕）：点击片头 S0001、片中、片尾 S0013 后，播放器分别跳到 0s、38.5s、85s，画面计时器数字与字幕时间一致；刷新页面后回到上次点的句子。
- 无字幕路径：用本地假的 OpenAI 兼容服务验证了请求格式（multipart 字段、Bearer 头、Content-Length）和解析流程。

尚未验证：
- **真实云端转写**（需要 API Key）。中文 Whisper 的句段长度、繁简体、标点效果需要用真视频跑一次再记录。
- 真实长视频（> 30 分钟）的处理耗时。

## 验证状态（M2）

已验证：
- `mvn test`：23 个测试通过（M1 的 10 个 + 引用校验 9 个 + 提示词格式 2 个 + 分析全流程集成测试 2 个，集成测试用假的 `TranscriptAnalyzer`）。
- Spring AI 真实调用链路：用本地假的 OpenAI 兼容服务（返回一份手写的固定 JSON，故意带 `S0042`、`S0099` 两个不存在的 ID）跑通了 `POST /v1/chat/completions`、Bearer 头、带 ```json 代码块的回复也能被 `.entity()` 解析；3 个坏引用被拒绝，无出处的观点被去掉。
- 浏览器验收（Playwright，样例视频 + 样例字幕 + 上面的假模型）：点观点旁的时间段，播放器跳到 9.8s / 16.0s / 38.5s / 60.0s，逐字稿里整段区间高亮，URL 记成 `#S0007-S0009`，刷新后恢复。

尚未验证（需要 API Key）：
- **真实模型的输出质量**：观点是否抓得准、引用是否真的支撑观点、受众判断是否有理由，都还没有用真模型跑过，也没有任何评测数字。
- 评测计划：3 段不同结构的中文视频手工标注 + 1 段留出视频；指标 = 观点召回、引用有效率（程序自动算）、引用支撑率（人工）。

## 验证状态（M3）

已验证（2026-12-09，云端开发环境）：
- `mvn test`：36 个测试通过（M2 的 23 个 + 链接校验 3 个 + 链接导入集成测试 3 个 + 工具 3 个 + 画面引用校验 2 个 + Agent 全流程 2 个）。
  - 链接导入集成测试用本地 HTTP 服务：短链 302 跳到 .mp4 + .srt 链接 → READY，和上传结果一致；链到网页 → FAILED 并提示“用直链”；ftp:// → 400。
  - 工具测试用真实 ffmpeg 截 tiny.mp4：区间 1–3 秒截在 1.5 / 2.0 / 2.5 秒；坏 ID、区间过长、看图失败、次数用完都返回文字不抛异常。
- 真实 HTTPS 链接下载：从 raw.githubusercontent.com 导入本仓库的测试视频和 `samples/sample.srt`，READY，逐字稿点击能跳转；`https://127.0.0.1/…`、`https://169.254.169.254/…` 返回 400。
- Spring AI 真实工具循环（本地假的 OpenAI 兼容服务）：请求里带上了 `getContext`、`lookAtFrames` 两个函数定义；模型要求调用后，程序执行并把结果作为 `tool` 消息发回；看图请求的模型名切成了 `qwen3-vl-plus`，3 张图以 `data:image/jpeg;base64,…` 发送；最终 JSON 被 `.entity()` 解析，引用不存在的 V7 被拒绝。
- 浏览器验收（Playwright，90 秒样例 + 上面的假模型）：点紫色“画面 V1”跳到 45.0s 并高亮对应观察卡片；3 张截图画面上的计时器是 46 / 48 / 50，和截图时间点一致；点截图跳到那一帧；下拉框能在 Agent 与基线两次分析之间切换。截图见 PR。

尚未验证（需要在本机用真实密钥跑）：
- **百炼 `qwen-plus` 的工具调用 + `qwen3-vl-plus` 看图的真实效果**：模型会不会在该看画面时调用、看图回答准不准，都还没有数据。
- 计划里的两个对照样例：一例“字幕缺关键信息、画面能补上”（例如“大家看这张图”后结果只在幻灯片上），一例“画面也不足以确认”（例如图太小看不清）。各跑一次基线、一次 Agent，记录引用有效率、工具次数、抽帧张数、耗时，人工判断画面证据是否真的支撑。
- 尚未做：校验失败后让模型有限次数修订（计划里的“有界修订”）；网页分享链接解析。
- `getContext` 对短视频是冗余的（整份逐字稿已经在提示词里），它的价值在长视频分段以后；评测时看模型是否真的调用、调用后结论是否更准。
