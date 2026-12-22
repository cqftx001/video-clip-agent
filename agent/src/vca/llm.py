"""Chat and embeddings through any OpenAI-compatible endpoint. Same environment variables as the Java version."""
import json
import os
from dataclasses import dataclass

from openai import AsyncOpenAI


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
    # Kimi's thinking models require this back, unchanged, in every later request of the conversation.
    reasoning: str | None = None

    def message(self) -> dict:
        message = {"role": "assistant", "content": self.text}
        if self.reasoning is not None:
            message["reasoning_content"] = self.reasoning
        if self.calls:
            message["tool_calls"] = [{"id": c.id, "type": "function", "function": {"name": c.name, "arguments": c.args}}
                                     for c in self.calls]
        return message


class Llm:
    def __init__(self):
        # The SDK repeats dropped connections, 429 and 5xx by itself.
        self.client = AsyncOpenAI(api_key=os.environ["LLM_API_KEY"], timeout=120, max_retries=2,
                                  base_url=os.environ.get("LLM_BASE_URL", "https://api.openai.com").rstrip("/") + "/v1")
        self.model = os.environ.get("LLM_MODEL", "gpt-4o-mini")
        self.embedding_model = os.environ.get("EMBEDDING_MODEL", "text-embedding-v4")
        # Provider-specific switches, e.g. {"reasoning_effort": "low"} for Kimi.
        self.extra_body = json.loads(os.environ.get("LLM_EXTRA_BODY", "{}"))

    async def chat(self, messages: list[dict], tools: list[dict], allow_tools: bool) -> Reply:
        # No temperature: kimi-k3.1-pro only accepts its own default.
        # The tool list stays in the request even when calls are not allowed: the history refers to it.
        response = await self.client.chat.completions.create(
            model=self.model, messages=messages, tools=tools, tool_choice="auto" if allow_tools else "none",
            extra_body=self.extra_body)
        message = response.choices[0].message
        calls = tuple(ToolCall(c.id, c.function.name, c.function.arguments) for c in message.tool_calls or ())
        return Reply(message.content or "", calls, response.usage.total_tokens if response.usage else 0,
                     getattr(message, "reasoning_content", None))

    async def embed(self, text: str) -> list[float]:
        response = await self.client.embeddings.create(model=self.embedding_model, input=text, dimensions=1024)
        return response.data[0].embedding
