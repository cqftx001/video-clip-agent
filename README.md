# 视频理解与精剪 Agent（video-clip-agent）

上传一段中文演讲 / 课程 / 技术分享视频，得到带时间戳的逐字稿；后续里程碑在此基础上生成可点击回看的总结、观点与证据，以及按时长的原声精剪。

技术栈：Java 21 · Spring Boot 3.3 · Spring Data JPA · H2（文件库）· FFmpeg · OpenAI 兼容语音转写接口 · 原生 HTML/JS 页面。
M2 用 Spring AI 1.1（OpenAI 兼容接口）做内容分析。

## 里程碑进度

| 阶段 | 内容 | 状态 |
|---|---|---|
| M1 转写与回跳 | 上传、后台处理、字幕导入或云端转写、播放器、可点击逐字稿、持久化 | ✅ 完成（见下方验证状态） |
| M2 可独立阅读的总结 | 观点 + 证据 ID、完整总结、受众分析、只读转写基线、程序校验引用 | ✅ 代码完成（真实模型尚未跑，见 M2 验证状态） |
| M3 链接与视觉补证 | 链接导入、上下文查询、按需抽帧看图、引用校验 | 待开始 |
| M4 原声精剪与局部改稿 | EditPlan → FFmpeg 裁剪 + 字幕重排、版本对比 | 待开始 |

## 本地运行

需要：JDK 21、Maven 3.9、ffmpeg / ffprobe（macOS：`brew install ffmpeg`）。

```bash
mvn spring-boot:run
# 打开 http://localhost:8080
```

不需要任何密钥就能演示：上传视频时同时选一个 `.srt` 字幕文件即可。

```bash
./samples/make_sample_video.sh      # 生成 90 秒测试视频，画面是秒数计时器，0s/45s/85s 有提示音
# 页面上传 samples/sample.mp4 + samples/sample.srt
```

要用云端语音转写（没有字幕时）：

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

数据存在 `./data/`（H2 数据库 + 视频文件），重启不丢。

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

### 数据表

- `video_asset`：素材 ID、来源、文件路径、时长、状态、转写来源、错误信息
- `transcript_segment`：视频 ID、序号、稳定 ID（`S0001`）、开始/结束毫秒、原文
- `analysis`：视频 ID、状态、模式（`transcript-only`）、模型名、一句话结论、总结、受众（JSON）、引用统计、错误信息
- `claim` + `claim_evidence`：观点、限定条件；每条证据存起止句段 ID 和**已换算好的**起止毫秒、短说明

## 设计取舍（面试时可以这样讲）

- **句段用稳定 ID，模型只引用 ID，不写时间。** 时间由程序从 ID 查出来，所以“引用是否存在、是否越界”可以用代码校验，模型编不出不存在的时间戳。
  *Segments get stable IDs; the LLM cites IDs and the program resolves them to time ranges, so citation validity is checked by code, not trusted from the model.*
- **@Async + 数据库状态字段，不引入 MQ / 独立 worker。** 单机演示足够；状态在 DB 里，重启时把卡住的任务标成 FAILED，用户点重试。
  *One machine is enough for a demo; the DB status column is the single source of truth, and jobs interrupted by a restart are marked FAILED so they can be retried.*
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
