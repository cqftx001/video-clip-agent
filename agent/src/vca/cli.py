"""python -m vca.cli "这几个视频对高温杀菌的说法一致吗？" [--videos 3,5] [--model glm-5.4]"""
import argparse
import asyncio
import json
import os
import time
from pathlib import Path

from vca.graph import Context, build
from vca.library import Library
from vca.llm import Llm, Model, load_models
from vca.skills import SkillRegistry

ROOT = Path(__file__).resolve().parents[2]


class Events:
    """Writes each event to the log at once, so a run that fails can still be read. Prints the short version."""

    def __init__(self, file: Path):
        file.parent.mkdir(parents=True, exist_ok=True)
        self.file = file
        self.seq = 0

    def __call__(self, kind: str, **data) -> None:
        self.seq += 1
        with self.file.open("a", encoding="utf8") as f:
            f.write(json.dumps({"seq": self.seq, "kind": kind, **data}, ensure_ascii=False) + "\n")
        if kind == "understand":
            print(f"理解：{data['goal']}\nSkill：{data['skill']}")
        elif kind == "model":
            print(f"  {data['step']}. {data['model']}  {data['tokens']} token  {data['millis']} ms")
        elif kind == "tool":
            print(f"     {data['name']} {data['args']} → {data['result'].splitlines()[0][:60]}")
        elif kind == "verify":
            print("验收：" + ("；".join(c["detail"] for c in data["failed"]) or "通过"))


async def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("request")
    parser.add_argument("--videos", help="只用这些视频，例如 3,5")
    parser.add_argument("--model", help="只用 models.toml 里的这个模型，额度用完就停；做对比评测时用")
    args = parser.parse_args()
    models: list[Model] = [m for m in load_models(ROOT / "models.toml") if args.model in (None, m.name)]
    if not models:
        parser.error(f"models.toml 里没有 {args.model}")
    llm = Llm(models)
    dsn = os.environ.get("AGENT_DB_URL", "postgresql://videoagent:videoagent-local@127.0.0.1:15437/videoagent")
    video_ids = [int(v) for v in args.videos.split(",")] if args.videos else None
    file = ROOT / "data" / "runs" / f"{time.strftime('%Y%m%d-%H%M%S')}.jsonl"
    context = Context(llm, SkillRegistry(ROOT / "skills"), Library(dsn, llm.embed, video_ids), log=Events(file))
    print(f"运行日志：{file}")
    state = await build().ainvoke({"request": args.request}, context=context)
    print(f"\n{state['answer']}\n\n共 {state['tokens']} token，重做 {state['redos']} 次")
    for key, c in state["evidence"].items():
        if f"[{key}]" in state["answer"]:
            print(f"  {key} {c.video_title} {c.start_ms // 60000:02}:{c.start_ms // 1000 % 60:02}")


if __name__ == "__main__":
    asyncio.run(main())
