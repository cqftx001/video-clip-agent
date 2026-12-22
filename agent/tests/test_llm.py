"""Falling back to the next model, against the real OpenAI SDK with a fake transport."""
import json
from pathlib import Path

import httpx
import pytest
from openai import AsyncOpenAI, PermissionDeniedError
from pydantic import BaseModel

from vca.llm import Llm, Model, QuotaUsedUp, ask_json, load_models

TOOL = {"type": "function", "function": {"name": "search", "parameters": {"type": "object"}}}


class Server:
    def __init__(self, refuse=(), code="AllocationQuota.FreeTierOnly", replies=()):
        self.refuse, self.code, self.replies, self.requests = set(refuse), code, list(replies), []

    def __call__(self, request):
        body = json.loads(request.content)
        self.requests.append(body)
        if body["model"] in self.refuse:
            return httpx.Response(403, json={"error": {"message": "free tier exhausted", "code": self.code}})
        message = self.replies.pop(0) if self.replies else {"content": "好"}
        return httpx.Response(200, json={"id": "x", "object": "chat.completion", "created": 0, "model": body["model"],
                                         "choices": [{"index": 0, "finish_reason": "stop",
                                                      "message": {"role": "assistant", **message}}],
                                         "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}})


def llm(server, *names):
    client = AsyncOpenAI(api_key="x", base_url="http://test/v1", max_retries=0,
                         http_client=httpx.AsyncClient(transport=httpx.MockTransport(server)))
    return Llm([Model(n, {"reasoning_effort": "low"} if n == "a" else {}) for n in names], client)


USER = {"role": "user", "content": "问题"}
CALL = {"content": "", "reasoning_content": "想一想",
        "tool_calls": [{"id": "1", "type": "function", "function": {"name": "search", "arguments": '{"q": 1}'}}]}


async def test_a_model_without_quota_is_replaced_and_not_asked_again():
    server = Server(refuse={"a"})
    models = llm(server, "a", "b")
    assert (await models.chat([USER])).model == "b"
    await models.chat([USER])
    assert [r["model"] for r in server.requests] == ["a", "b", "b"]
    assert server.requests[0]["reasoning_effort"] == "low" and "reasoning_effort" not in server.requests[1]


async def test_other_refusals_do_not_switch():
    with pytest.raises(PermissionDeniedError):
        await llm(Server(refuse={"a"}, code="AccessDenied"), "a", "b").chat([USER])


async def test_all_models_used_up():
    with pytest.raises(QuotaUsedUp):
        await llm(Server(refuse={"a", "b"}), "a", "b").chat([USER])


async def test_the_same_model_gets_its_reasoning_back_and_the_next_one_gets_plain_text():
    server = Server(replies=[CALL])
    models = llm(server, "a", "b")
    reply = await models.chat([USER], [TOOL])
    history = [USER, reply.message(), {"role": "tool", "tool_call_id": "1", "content": "结果甲"}]

    await models.chat(history, [TOOL])
    sent = server.requests[-1]["messages"]
    assert sent[1]["reasoning_content"] == "想一想" and "model" not in sent[1]

    server.refuse = {"a"}
    await models.chat(history, [TOOL])
    sent = server.requests[-1]["messages"]
    assert [m["role"] for m in sent] == ["user", "user"]
    assert 'search({"q": 1}) 的结果：\n结果甲' in sent[1]["content"]


async def test_bad_json_gets_one_correction():
    class Number(BaseModel):
        n: int
    result, tokens = await ask_json(llm(Server(replies=[{"content": "不是"}, {"content": '{"n": 3}'}]), "a"), [USER], Number)
    assert result.n == 3 and tokens == 4


def test_the_model_list_in_the_repository_is_valid():
    assert len(load_models(Path(__file__).parents[1] / "models.toml")) >= 2
