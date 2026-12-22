from pydantic import BaseModel, Field

from vca.library import Chunk
from vca.run import Run
from vca.tool import tool

RESULTS = 8
PREVIEW_CHARS = 120


class SearchArgs(BaseModel):
    query: str = Field(min_length=1, max_length=200, description="要找的内容，写具体，例如“空调怎么省电”")


class ReadArgs(BaseModel):
    id: str = Field(pattern=r"^C\d+$", description="片段编号，例如 C12")
    around: int = Field(0, ge=0, le=2, description="前后各多读几段")


@tool
async def search_library(args: SearchArgs, run: Run) -> str:
    """在素材库里搜索片段。每行是“片段编号｜来源视频｜总结｜原文开头”。"""
    chunks = await run.library.search(args.query, RESULTS)
    lines = []
    for c in chunks:
        # The model has read known parts already; naming them again keeps the conversation short.
        preview = "（前面出现过）" if c.key in run.evidence else c.text[:PREVIEW_CHARS]
        run.evidence[c.key] = c
        lines.append(f"{c.key}｜{c.video_title}｜{c.summary}｜{preview}")
    return "\n".join(lines) or "没有结果。"


@tool
async def read_chunk(args: ReadArgs, run: Run) -> str:
    """读一个片段的完整原文，也可以带上同一个视频里前后相邻的片段。"""
    center: Chunk | None = run.evidence.get(args.id)
    if center is None:
        return f"没有 {args.id}，只能读搜索结果里出现过的片段。"
    chunks = await run.library.around(center, args.around)
    run.evidence.update({c.key: c for c in chunks})
    return "\n\n".join(f"{c.key}｜{c.video_title}｜{c.summary}\n{c.text}" for c in chunks)
