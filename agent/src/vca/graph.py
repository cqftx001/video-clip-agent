"""The outer loop, as a LangGraph graph:

    understand ─► execute ─► verify ─► deliver
                     ▲          │ failed, can be fixed, tries left
                     └─ revise ◄┘

The model works inside understand and execute. verify is plain code, and so are all the decisions on the edges.
"""
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import TypedDict

from langgraph.graph import END, START, StateGraph
from langgraph.runtime import Runtime
from pydantic import BaseModel, Field

from vca.llm import ask_json
from vca.loop import execute as execute_with_tools
from vca.run import CITATION, Budget, Run
from vca.skills import SkillRegistry

UNDERSTAND_PROMPT = """\
你负责理解用户对视频素材库的请求，并选一个 Skill 来完成。

可用的 Skill：
{catalog}

没有合适的 Skill，或者请求缺少必要信息时，不要硬选：skill 写 null，在 reply 里告诉用户做不到什么，或者还需要什么。"""


class Understanding(BaseModel):
    skill: str | None = Field(description="Skill 的名字，照抄列表里的；没有合适的写 null")
    goal: str = Field(description="把请求改写成一句完整、具体的任务，保留用户的所有要求")
    reply: str = Field("", description="只在 skill 为 null 时写，直接回复用户的话")


class Check(BaseModel):
    code: str
    ok: bool
    detail: str = ""
    fixable: bool = True


class State(TypedDict, total=False):
    request: str
    skill: str | None
    goal: str
    draft: str
    report: list[dict]              # the checks of `draft`
    best: tuple[str, list[dict]]    # the best draft so far and its checks
    improved: bool
    feedback: str
    redos: int
    evidence: dict
    tokens: int
    answer: str


@dataclass(frozen=True)
class Context:
    """What the nodes need but a checkpoint must not store."""
    llm: object
    registry: SkillRegistry
    library: object
    budget: Budget = field(default_factory=Budget)
    log: Callable[..., None] = lambda kind, **data: None


async def understand(state: State, runtime: Runtime[Context]) -> State:
    c = runtime.context
    result, tokens = await ask_json(c.llm, [
        {"role": "system", "content": UNDERSTAND_PROMPT.format(catalog=c.registry.catalog())},
        {"role": "user", "content": state["request"]}], Understanding)
    skill = result.skill if result.skill in c.registry.skills else None
    c.log("understand", skill=skill, goal=result.goal, reply=result.reply, tokens=tokens)
    out: State = {"skill": skill, "goal": result.goal, "tokens": tokens, "evidence": {}, "redos": 0}
    if skill is None:
        out["answer"] = result.reply or "现有的能力做不了这个请求。"
    return out


async def execute(state: State, runtime: Runtime[Context]) -> State:
    c = runtime.context
    run = Run(c.library, c.log, dict(state["evidence"]), state["tokens"])
    task = f"用户的原话：{state['request']}\n任务：{state['goal']}"
    if state.get("feedback"):
        seen = "\n".join(map(str, run.evidence.values())) or "（没有）"
        task += f"\n\n你上一次的回答：\n{state['draft']}\n\n没有通过验收：\n{state['feedback']}\n\n已经查到的片段：\n{seen}\n\n" \
                "请只改有问题的地方，给出完整的新回答。片段不够再用工具查。"
    draft = await execute_with_tools(c.llm, c.registry.with_required(state["skill"]), task, run, c.budget)
    return {"draft": draft, "evidence": run.evidence, "tokens": run.tokens}


async def verify(state: State, runtime: Runtime[Context]) -> State:
    unknown = sorted(set(CITATION.findall(state["draft"])) - state["evidence"].keys())
    report = [Check(code="ANSWER_EMPTY", ok=bool(state["draft"]), detail="没有写出回答"),
              Check(code="CITATION_UNKNOWN", ok=not unknown,
                    detail=f"这些编号没有在工具结果里出现过：{'、'.join(unknown)}。改用真实编号，或者删掉没有依据的说法")]
    checks = [r.model_dump() for r in report]
    improved = "best" not in state or _failures(checks) < _failures(state["best"][1])
    runtime.context.log("verify", failed=[r for r in checks if not r["ok"]], improved=improved)
    return {"report": checks, "improved": improved, "best": (state["draft"], checks) if improved else state["best"]}


async def revise(state: State, runtime: Runtime[Context]) -> State:
    """Answers in words need no model call here: the failed checks are the instruction."""
    failed = [r for r in state["report"] if not r["ok"] and r["fixable"]]
    return {"feedback": "\n".join(f"- {r['detail']}" for r in failed), "redos": state["redos"] + 1}


async def deliver(state: State, runtime: Runtime[Context]) -> State:
    """The best draft. Citations that nobody can check are marked, never passed on as evidence."""
    answer = state.get("answer")
    if answer is None:
        text = state["best"][0]
        answer = CITATION.sub(lambda m: m[0] if m[1] in state["evidence"] else "[出处无效]", text) \
            or "没有得到结果。请把请求拆小一点再试。"
    runtime.context.log("answer", text=answer, redos=state["redos"], tokens=state["tokens"])
    return {"answer": answer}


def after_understand(state: State) -> str:
    return "execute" if state["skill"] else "deliver"


def after_verify(state: State, runtime: Runtime[Context]) -> str:
    budget = runtime.context.budget
    can_fix = any(not r["ok"] and r["fixable"] for r in state["report"])
    stop = not can_fix or not state["improved"] \
        or state["redos"] >= budget.max_redos or state["tokens"] >= budget.max_tokens
    return "deliver" if stop else "revise"


def _failures(report: list[dict]) -> int:
    return sum(not r["ok"] for r in report)


def build(checkpointer=None):
    graph = StateGraph(State, context_schema=Context)
    for node in (understand, execute, verify, revise, deliver):
        graph.add_node(node.__name__, node)
    graph.add_edge(START, "understand")
    graph.add_conditional_edges("understand", after_understand, ["execute", "deliver"])
    graph.add_edge("execute", "verify")
    graph.add_conditional_edges("verify", after_verify, ["revise", "deliver"])
    graph.add_edge("revise", "execute")
    graph.add_edge("deliver", END)
    return graph.compile(checkpointer=checkpointer)
