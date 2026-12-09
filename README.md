# 视频理解与精剪 Agent（video-clip-agent）

上传一段中文演讲 / 课程 / 技术分享视频，得到带时间戳的逐字稿；后续里程碑在此基础上生成可点击回看的总结、观点与证据，以及按时长的原声精剪。

技术栈：Java 21 · Spring Boot 3.3 · Spring Data JPA · H2（文件库）· FFmpeg · OpenAI 兼容语音转写接口 · 原生 HTML/JS 页面。
M2 起接入 Spring AI 做内容分析。

## 里程碑进度

| 阶段 | 内容 | 状态 |
|---|---|---|
| M1 转写与回跳 | 上传、后台处理、字幕导入或云端转写、播放器、可点击逐字稿、持久化 | ✅ 完成（见下方验证状态） |
| M2 可独立阅读的总结 | 观点 + 证据 ID、完整总结、受众分析、只读转写基线 | 待开始 |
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

### 数据表

- `video_asset`：素材 ID、来源、文件路径、时长、状态、转写来源、错误信息
- `transcript_segment`：视频 ID、序号、稳定 ID（`S0001`）、开始/结束毫秒、原文

M2 会再加 `claim`（观点 + 引用的句段 ID）和 `analysis`（一句话结论、总结、受众），一共 4 张表。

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
- **时间统一用毫秒存储**，只在播放器（秒）和 FFmpeg 边界换算。

## 验证状态（M1）

已验证：
- `mvn test`：10 个测试通过（SRT 解析、句段清洗、Whisper 响应解析、上传 → READY → 逐字稿 → Range 206 的集成测试、无字幕无密钥时给出明确错误）。
- 浏览器验收（Playwright，样例视频 + 样例字幕）：点击片头 S0001、片中、片尾 S0013 后，播放器分别跳到 0s、38.5s、85s，画面计时器数字与字幕时间一致；刷新页面后回到上次点的句子。
- 无字幕路径：用本地假的 OpenAI 兼容服务验证了请求格式（multipart 字段、Bearer 头、Content-Length）和解析流程。

尚未验证：
- **真实云端转写**（需要 API Key）。中文 Whisper 的句段长度、繁简体、标点效果需要用真视频跑一次再记录。
- 真实长视频（> 30 分钟）的处理耗时。
