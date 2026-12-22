"""Chat and embeddings through Alibaba Bailian (OpenAI-compatible), with a list of models to fall back on."""
import json
import os
import tomllib
from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path

from openai import AsyncOpenAI, PermissionDeniedError

QUOTA_USED_UP = "AllocationQuota.FreeTierOnly"


@dataclass(frozen=True)
class Model:
    name: str
    extra: dict


def load_models(file: Path) -> list[Model]:
    return [Model(m["name"], m.get("extra", {})) for m in tomllib.loads(file.read_text(encoding="utf8"))["model"]]


@dataclass(frozen=True)
class ToolCall:
    id: str
    name: str
    args: str


@dataclass(frozen=True)
class Reply:
    text: str
    calls: tuple[ToolCall, ...] = ()
    tokens: int = 0
    model: str = ""
    # Kimi requires this back, unchanged, in every later request of the conversation.
    reasoning: str | None = None

    def message(self) -> dict:
        """"model" is our own note, removed again by history_for before the message is sent."""
        message = {"role": "assistant", "content": self.text, "model": self.model}
        if self.reasoning is not None:
            message["reasoning_content"] = self.reasoning
        if self.calls:
            message["tool_calls"] = [{"id": c.id, "type": "function", "function": {"name": c.name, "arguments": c.args}}
                                     for c in self.calls]
        return message


class QuotaUsedUp(Exception):
    pass


class Llm:
    def __init__(self, models: list[Model], client: AsyncOpenAI | None = None):
        self.models = list(models)
        # The SDK repeats dropped connections, 429 and 5xx by itself.
        self.client = client or AsyncOpenAI(
            api_key=os.environ["LLM_API_KEY"], timeout=120, max_retries=2,
            base_url=os.environ.get("LLM_BASE_URL", "https://dashscope.aliyuncs.com/compatible-mode").rstrip("/") + "/v1")
        self.embedding_model = os.environ.get("EMBEDDING_MODEL", "text-embedding-v4")

    async def chat(self, messages: list[dict], tools: Sequence[dict] = (), allow_tools: bool = True,
                   json_object: bool = False) -> Reply:
        # No temperature: kimi-k3.1-pro only accepts its own default.
        options = {}
        if tools:
            # The tool list stays in the request even when calls are not allowed: the history refers to it.
            options |= {"tools": list(tools), "tool_choice": "auto" if allow_tools else "none"}
        if json_object:
            options["response_format"] = {"type": "json_object"}
        while self.models:
            model = self.models[0]
            try:
                response = await self.client.chat.completions.create(
                    model=model.name, messages=history_for(model.name, messages), extra_body=model.extra, **options)
            except PermissionDeniedError as e:
                if QUOTA_USED_UP not in f"{e.code} {e.body}":
                    raise
                self.models.pop(0)
                continue
            message = response.choices[0].message
            calls = tuple(ToolCall(c.id, c.function.name, c.function.arguments) for c in message.tool_calls or ())
            return Reply(message.content or "", calls, response.usage.total_tokens if response.usage else 0, model.name,
                         getattr(message, "reasoning_content", None))
        raise QuotaUsedUp("models.toml 里所有模型的免费额度都用完了")

    async def embed(self, text: str) -> list[float]:
        """No fallback here: the stored vectors are only comparable with vectors of the same model."""
        response = await self.client.embeddings.create(model=self.embedding_model, input=text, dimensions=1024)
        return response.data[0].embedding


def history_for(model: str, messages: list[dict]) -> list[dict]:
    """The conversation as `model` can accept it.

    A model cannot continue another model's tool calls (Kimi refuses them without its own reasoning_content), so after
    a switch the steps so far are told as plain text.
    """
    if all(m.get("model", model) == model for m in messages):
        return [{k: v for k, v in m.items() if k != "model"} for m in messages]
    first = next(i for i, m in enumerate(messages) if m["role"] == "assistant")
    steps, names = [], {}
    for m in messages[first:]:
        if m["role"] == "tool":
            steps.append(f"{names[m['tool_call_id']]} 的结果：\n{m['content']}")
        elif m["role"] == "user":
            steps.append(m["content"])
        else:
            names |= {c["id"]: f"{c['function']['name']}({c['function']['arguments']})" for c in m.get("tool_calls", ())}
            if m["content"]:
                steps.append(m["content"])
    return messages[:first] + [{"role": "user", "content": "已经完成的步骤如下，请接着做：\n\n" + "\n\n".join(steps)}]


async def ask_json(llm, messages: list[dict], schema):
    """A reply that fits the Pydantic model `schema`, and the tokens it took. One chance to correct a bad reply."""
    messages = [*messages, {"role": "user", "content": "只输出一个 JSON 对象，符合这个 JSON Schema：\n"
                            + json.dumps(schema.model_json_schema(), ensure_ascii=False)}]
    reply = await llm.chat(messages, json_object=True)
    try:
        return schema.model_validate_json(reply.text), reply.tokens
    except ValueError as e:
        again = await llm.chat([*messages, reply.message(), {"role": "user", "content": f"格式不对，请重写：{e}"}],
                               json_object=True)
        return schema.model_validate_json(again.text), reply.tokens + again.tokens
