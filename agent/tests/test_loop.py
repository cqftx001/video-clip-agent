"""The inner loop with a scripted model: what the program guarantees whatever the model does."""
import pytest
from fakes import SEARCH, SKILLS, FakeLibrary, ScriptedLlm, call

from vca.llm import Reply, ToolCall
from vca.loop import execute
from vca.run import Budget, Run
from vca.skills import SkillRegistry


@pytest.fixture
def results():
    return []


@pytest.fixture
def run(results):
    return Run(FakeLibrary(), lambda kind, **data: results.append(data["result"]) if kind == "tool" else None)


async def draft(llm, run, budget=Budget()):
    return await execute(llm, SkillRegistry(SKILLS).with_required("library-search"), "问题", run, budget)


async def test_the_model_calls_tools_until_it_answers(run):
    assert await draft(ScriptedLlm(SEARCH, Reply("答案[C5]", tokens=10)), run) == "答案[C5]"
    assert run.library.queries == ["主题"] and list(run.evidence) == ["C5"] and run.tokens == 20


async def test_a_model_that_never_stops_is_stopped(run):
    llm = ScriptedLlm(*[call("search_library", query=f"第{i}次") for i in range(20)])
    await draft(llm, run, Budget(max_steps=5))
    assert [r["allow_tools"] for r in llm.requests] == [True, True, True, True, False]
    assert len(run.library.queries) == 4        # the call in the last reply is ignored


async def test_the_token_budget_stops_it_too(run):
    llm = ScriptedLlm(*[call("search_library", query=f"第{i}次") for i in range(20)])
    await draft(llm, run, Budget(max_tokens=15))
    assert len(llm.requests) == 3 and not llm.requests[-1]["allow_tools"]


async def test_the_same_call_runs_once(run, results):
    again = Reply("", (ToolCall("id", "search_library", '{ "query":"主题" }'),))
    await draft(ScriptedLlm(SEARCH, again, Reply("好")), run)
    assert run.library.queries == ["主题"] and "完全一样" in results[-1]


async def test_bad_calls_and_crashes_come_back_as_text(run, results):
    async def broken(query, limit):
        raise ConnectionError("db down")
    run.library.search = broken
    llm = ScriptedLlm(call("render"), call("search_library"), Reply("", (ToolCall("id", "search_library", "{oops"),)),
                      SEARCH, Reply("查不到"))
    assert await draft(llm, run) == "查不到"
    assert "没有这个工具" in results[0] and "query" in results[1] and "参数不对" in results[2] and "db down" in results[3]


async def test_only_parts_that_were_shown_can_be_read(run, results):
    await draft(ScriptedLlm(call("read_chunk", id="C5"), SEARCH, call("read_chunk", id="C5", around=1), Reply("好")), run)
    assert "没有 C5" in results[0]
    assert "原文4" in results[2] and "原文6" in results[2]
    assert set(run.evidence) == {"C4", "C5", "C6"}
