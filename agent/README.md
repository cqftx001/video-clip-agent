# VCA Agent（Python，第 1 期）

用户说一句话，模型自己决定加载哪个 Skill、调哪些工具、什么时候结束。程序负责三件事：最晚什么时候停，当前有哪些工具可用，答案算不算数。

这一期只读素材库，直接用 Java 版已经入库的数据，不改表、不写库。上传、转写、入库、分析和剪辑仍由 Java 版完成。

## 运行

先用 Java 版把几个视频加入素材库，并保持 PostgreSQL 运行（`docker compose up -d`）。环境变量和 Java 版相同，用百炼的密钥（检索的向量模型也在百炼上）：

```bash
cd agent
export LLM_API_KEY=sk-...
export LLM_BASE_URL=https://dashscope.aliyuncs.com/compatible-mode   # 不带 /v1
export LLM_MODEL=kimi-k3.1-pro
export LLM_EXTRA_BODY='{"reasoning_effort": "low"}'                  # Kimi 默认 max，又慢又贵
uv run python -m vca.cli "这几个视频对高温杀菌的说法一致吗？"
uv run python -m vca.cli "有没有讲隔夜菜的" --videos 3,5              # 只用这两个视频
```

终端会打印每一步，完整过程存在 `data/runs/*.jsonl`。

## 代码怎么读

| 文件 | 内容 |
|---|---|
| `src/vca/loop.py` | Agent 循环，先读这个 |
| `src/vca/run.py` | 一次请求的状态：证据账本、预算、事件 |
| `src/vca/skills.py` | 扫描 `skills/`，读 SKILL.md 和工具 |
| `src/vca/tool.py` | `@tool`：Pydantic 参数模型同时用作函数定义和参数校验 |
| `src/vca/library.py` | 向量 + 关键词检索，SQL 和 Java 版相同 |
| `src/vca/llm.py` | OpenAI 兼容接口 |

## 加一个 Skill

新建目录 `skills/<名字>/`，写 `SKILL.md`（格式见 [Agent Skills 规范](https://agentskills.io/specification)）。需要新工具时再加 `tools.py`。不用改其他代码；`compare-claims` 就是一个没有代码的例子。

## 循环保证的事

- 到了步数或 token 上限，最后一次请求不允许调工具，模型只能用已有信息回答。
- 没加载的 Skill，它的工具不会执行。
- 完全相同的调用只执行一次。
- 答案里的片段编号必须是工具在本次请求里返回过的。编造的编号退回重写；没有步数可退时标成“出处无效”。这只保证出处存在，不保证原文真的支撑这句话。
- 参数错误和工具异常以文字返回给模型，不会让整个请求失败。

## 测试

```bash
uv run pytest      # 数据库测试需要 Docker；也可以用 TEST_DATABASE_URL 指向一个装了 pgvector 的空库
```

模型用按剧本回复的假实现，所以测试只证明程序的保证，不说明真实模型选 Skill 选得准不准。
