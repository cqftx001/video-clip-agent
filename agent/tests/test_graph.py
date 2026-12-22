"""The outer loop with a scripted model: understand → execute → verify → revise → execute …"""
import pytest
from fakes import SEARCH, SKILLS, FakeLibrary, ScriptedLlm, understood
from langgraph.checkpoint.memory import InMemorySaver

from vca.graph import Context, build
from vca.llm import Reply
from vca.run import Budget
from vca.skills import SkillRegistry


async def ask(llm, **options):
    context = Context(llm, SkillRegistry(SKILLS), FakeLibrary(), **options)
    return await build().ainvoke({"request": "问题"}, context=context)


async def test_a_draft_that_passes_is_delivered():
    llm = ScriptedLlm(understood(), SEARCH, Reply("答案[C5]"))
    state = await ask(llm)
    assert (state["answer"], state["redos"]) == ("答案[C5]", 0)
    assert llm.requests[0]["json"] and llm.requests[1]["tools"] == ["search_library", "read_chunk"]


async def test_a_skill_brings_the_tools_of_the_skill_it_requires():
    llm = ScriptedLlm(understood("compare-claims"), Reply("库里没有"))
    await ask(llm)
    assert llm.requests[1]["tools"] == ["search_library", "read_chunk"]
    system = llm.requests[1]["messages"][0]["content"]
    assert "# 对比说法" in system and "# 查找素材" in system


@pytest.mark.parametrize("skill", [None, "made-up"])
async def test_a_request_no_skill_fits_ends_at_once(skill):
    llm = ScriptedLlm(understood(skill, "做不了视频配音"))
    assert (await ask(llm))["answer"] == "做不了视频配音"
    assert len(llm.requests) == 1


async def test_a_failed_check_goes_back_to_execute_with_the_reason():
    llm = ScriptedLlm(understood(), SEARCH, Reply("甲[C5]，乙[C99]"), Reply("甲[C5]"))
    state = await ask(llm)
    assert (state["answer"], state["redos"]) == ("甲[C5]", 1)
    task = llm.requests[-1]["messages"][1]["content"]
    assert "乙[C99]" in task and "没有在工具结果里出现过：C99。" in task and "原文5" in task


async def test_it_stops_when_a_redo_is_not_better_and_marks_what_cannot_be_checked():
    llm = ScriptedLlm(understood(), SEARCH, Reply("甲[C5]，乙[C99]"), Reply("乙[C98]"))
    state = await ask(llm)
    assert state["redos"] == 1                              # a second redo was allowed, but the first did not help
    assert state["answer"] == "甲[C5]，乙[出处无效]"           # the first draft, not the last


@pytest.mark.parametrize("budget", [Budget(max_redos=0), Budget(max_tokens=20)])
async def test_no_redo_without_budget(budget):
    assert (await ask(ScriptedLlm(understood(), SEARCH, Reply("[C99]")), budget=budget))["redos"] == 0


async def test_an_interrupted_request_continues_after_the_last_finished_node():
    def crash(kind, **data):
        if kind == "verify":
            raise SystemError("killed")
    llm = ScriptedLlm(understood(), SEARCH, Reply("答案[C5]"))
    library, registry = FakeLibrary(), SkillRegistry(SKILLS)
    graph, config = build(InMemorySaver()), {"configurable": {"thread_id": "1"}}
    with pytest.raises(SystemError):
        await graph.ainvoke({"request": "问题"}, config, context=Context(llm, registry, library, log=crash))
    state = await graph.ainvoke(None, config, context=Context(llm, registry, library))
    assert state["answer"] == "答案[C5]" and state["evidence"]["C5"].text == "原文5"
    assert len(llm.requests) == 3 and library.queries == ["主题"]        # nothing was paid for twice
