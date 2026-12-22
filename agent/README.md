# VCA Agent（Python）

用户说一句话，模型选 Skill、查素材、写回答；代码验收，不合格就带着原因退回去重做。

```
理解 ──► 执行 ──► 验收 ──► 交付
          ▲        │
          └─ 修正 ◄┘
```

现在只读素材库，直接用 Java 版已经入库的数据，不改表、不写库。上传、转写、入库、分析和剪辑仍由 Java 版完成。整体设计见 [PLAN.md](../PLAN.md)。

## 运行

**先在百炼控制台给 [models.toml](models.toml) 里的每个模型打开“用完即停”。** 它默认是关的，超出免费额度会直接扣费，程序也不会自动换模型。

再用 Java 版把几个视频加入素材库，并保持 PostgreSQL 运行（`docker compose up -d`）。

```bash
cd agent
export LLM_API_KEY=sk-...        # 百炼的通用 API Key，北京地域
uv run python -m vca.cli "这几个视频对高温杀菌的说法一致吗？"
uv run python -m vca.cli "有没有讲隔夜菜的" --videos 3,5      # 只用这两个视频
uv run python -m vca.cli "肝吸虫" --model glm-5.4            # 只用这个模型，额度用完就停
```

终端会打印每一步，完整过程存在 `data/runs/*.jsonl`。

## 换模型

改 `models.toml`，按顺序使用。当前模型的免费额度用完时自动换下一个，一次请求进行到一半也可以换。

## 代码怎么读

| 文件 | 内容 |
|---|---|
| `src/vca/graph.py` | 顶层闭环（LangGraph），先读这个 |
| `src/vca/loop.py` | 执行节点里的工具循环 |
| `src/vca/run.py` | 预算、证据账本 |
| `src/vca/llm.py` | 模型列表、额度用完自动切换 |
| `src/vca/skills.py` | 扫描 `skills/`，读 SKILL.md 和工具 |
| `src/vca/tool.py` | `@tool`：Pydantic 参数模型同时用作函数定义和参数校验 |
| `src/vca/library.py` | 向量 + 关键词检索，SQL 和 Java 版相同 |

## 加一个 Skill

新建目录 `skills/<名字>/`，写 `SKILL.md`（格式见 [Agent Skills 规范](https://agentskills.io/specification)）。需要新工具时再加 `tools.py`。依赖别的 Skill 时写 `metadata: {requires: 名字}`。不用改其他代码；`compare-claims` 就是一个没有代码的例子。

## 代码保证的事

- 步数、token、重做次数到了上限就停，不依赖模型听话。
- 完全相同的工具调用只执行一次。
- 答案里的片段编号必须是工具在本次请求里返回过的，否则退回重做。重做没有变好就用原来那版，查不到的编号标成“出处无效”。这只保证出处存在，不保证原文真的支撑这句话。
- 参数错误和工具异常以文字返回给模型，不会让整个请求失败。

## 测试

```bash
uv run pytest      # 数据库测试需要 Docker；也可以用 TEST_DATABASE_URL 指向一个装了 pgvector 的空库
```

模型用按剧本回复的假实现，所以测试只证明程序的保证，不说明真实模型的效果。
