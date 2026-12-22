"""The loop with a scripted model: what the program guarantees whatever the model does."""
import json
from pathlib import Path

import pytest

from vca.library import Chunk
from vca.llm import Reply, ToolCall
from vca.loop import Agent, Stop
from vca.run import Budget, Run
from vca.skills import SkillRegistry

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
    """Plays the replies in order (the last one again and again) and records what the model was offered."""

    def __init__(self, *replies: Reply):
        self.replies = list(replies)
        self.offered, self.allowed, self.messages = [], [], []

    async def chat(self, messages, tools, allow_tools):
        self.messages = list(messages)
        self.offered.append([t["function"]["name"] for t in tools])
        self.allowed.append(allow_tools)
        return self.replies.pop(0) if len(self.replies) > 1 else self.replies[0]


def call(name: str, /, **args) -> Reply:
    return Reply("", (ToolCall("id", name, json.dumps(args)),), tokens=10)


LOAD = call("load_skill", name="library-search")
SEARCH = call("search_library", query="主题")


@pytest.fixture
def run():
    return Run(FakeLibrary())


async def ask(llm, run, budget=Budget()):
    return await Agent(llm, SkillRegistry(SKILLS), budget).answer("问题", run)


def results(run):
    return [e["result"] for e in run.events if e["kind"] == "tool"]


async def test_tools_appear_only_after_their_skill_is_loaded(run):
    llm = ScriptedLlm(LOAD, SEARCH, Reply("答案[C5]"))
    answer = await ask(llm, run)
    assert llm.offered[0] == ["load_skill"]
    assert llm.offered[1] == ["load_skill", "search_library", "read_chunk"]
    assert (answer.text, answer.stop, answer.steps) == ("答案[C5]", Stop.ANSWERED, 3)


async def test_a_tool_of_a_skill_that_is_not_loaded_does_not_run(run):
    await ask(ScriptedLlm(SEARCH, Reply("好")), run)
    assert "library-search" in results(run)[0]
    assert run.library.queries == []


async def test_a_model_that_never_stops_is_stopped(run):
    searches = [call("search_library", query=f"第{i}次") for i in range(20)]
    llm = ScriptedLlm(LOAD, *searches)
    answer = await ask(llm, run, Budget(max_steps=5))
    assert answer.stop == Stop.BUDGET and answer.steps == 5
    assert llm.allowed == [True, True, True, True, False]
    assert len(run.library.queries) == 3       # the call in the last reply is ignored
    assert answer.text


async def test_the_token_budget_ends_the_run_too(run):
    answer = await ask(ScriptedLlm(LOAD, SEARCH, Reply("答案")), run, Budget(max_tokens=15))
    assert answer.stop == Stop.BUDGET and answer.steps == 3


async def test_the_same_call_runs_once(run):
    again = Reply("", (ToolCall("id", "search_library", '{ "query":"主题" }'),))
    await ask(ScriptedLlm(LOAD, SEARCH, again, Reply("好")), run)
    assert run.library.queries == ["主题"]
    assert "完全一样" in results(run)[-1]


async def test_a_made_up_citation_is_sent_back(run):
    llm = ScriptedLlm(LOAD, SEARCH, Reply("甲[C5]，乙[C99]"), Reply("甲[C5]"))
    answer = await ask(llm, run)
    assert "C99" in llm.messages[-1]["content"] and "C5、" not in llm.messages[-1]["content"]
    assert answer.text == "甲[C5]"


async def test_a_made_up_citation_never_leaves_the_program(run):
    answer = await ask(ScriptedLlm(LOAD, SEARCH, Reply("甲[C5]，乙[C99]")), run, Budget(max_steps=4))
    assert answer.text == "甲[C5]，乙[出处无效]"


async def test_bad_arguments_and_crashes_come_back_as_text(run):
    async def broken(query, limit):
        raise ConnectionError("db down")
    run.library.search = broken
    llm = ScriptedLlm(LOAD, call("search_library"), Reply("", (ToolCall("id", "search_library", "{oops"),)),
                      SEARCH, Reply("查不到"))
    answer = await ask(llm, run)
    assert "query" in results(run)[1] and "参数不对" in results(run)[2] and "db down" in results(run)[3]
    assert answer.stop == Stop.ANSWERED


async def test_only_parts_that_were_shown_can_be_read(run):
    await ask(ScriptedLlm(LOAD, call("read_chunk", id="C5"), SEARCH, call("read_chunk", id="C5", around=1),
                          Reply("好[C6]")), run)
    assert "没有 C5" in results(run)[1]
    assert "原文4" in results(run)[3] and "原文6" in results(run)[3]
    assert run.unknown_citations("[C6]") == []      # a neighbour that was read can be cited


async def test_the_models_reasoning_is_sent_back_unchanged(run):
    llm = ScriptedLlm(Reply("", LOAD.calls, reasoning="先找素材"), Reply("好"))
    await ask(llm, run)
    assert llm.messages[2]["reasoning_content"] == "先找素材"
