import json
from pathlib import Path

from vca.library import Chunk
from vca.llm import Reply, ToolCall

SKILLS = Path(__file__).parents[1] / "skills"


def chunk(id: int) -> Chunk:
    return Chunk(id, 1, "视频一", id, 0, 1000, "正文", f"总结{id}", f"原文{id}")


class FakeLibrary:
    def __init__(self):
        self.queries = []

    async def search(self, query, limit):
        self.queries.append(query)
        return [chunk(5)]

    async def around(self, center, distance):
        return [chunk(i) for i in range(center.id - distance, center.id + distance + 1)]


class ScriptedLlm:
    """Plays the replies in order (the last one again and again) and records what the model was sent."""

    def __init__(self, *replies: Reply):
        self.replies = list(replies)
        self.requests = []

    async def chat(self, messages, tools=(), allow_tools=True, json_object=False):
        self.requests.append({"messages": list(messages), "tools": [t["function"]["name"] for t in tools],
                              "allow_tools": allow_tools, "json": json_object})
        return self.replies.pop(0) if len(self.replies) > 1 else self.replies[0]


def call(name: str, /, **args) -> Reply:
    return Reply("", (ToolCall("id", name, json.dumps(args)),), tokens=10)


def understood(skill: str | None = "library-search", reply: str = "") -> Reply:
    return Reply(json.dumps({"skill": skill, "goal": "任务", "reply": reply}), tokens=10)


SEARCH = call("search_library", query="主题")
