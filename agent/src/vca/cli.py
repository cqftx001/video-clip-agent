"""python -m vca.cli "这几个视频对高温杀菌的说法一致吗？" [--videos 3,5]"""
import argparse
import asyncio
import json
import os
import time
from pathlib import Path

from vca.library import Library
from vca.llm import Llm
from vca.loop import Agent
from vca.run import Run
from vca.skills import SkillRegistry

ROOT = Path(__file__).resolve().parents[2]


def show(event: dict) -> None:
    if event["kind"] == "tool":
        print(f"  {event['step']}. {event['name']} {event['args']}  ({event['millis']} ms)")
    elif event["kind"] == "rejected":
        print(f"  引用校验没通过：{'、'.join(event['citations'])}，已退回重写")


async def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("request")
    parser.add_argument("--videos", help="只用这些视频，例如 3,5")
    args = parser.parse_args()
    llm = Llm()
    dsn = os.environ.get("AGENT_DB_URL", "postgresql://videoagent:videoagent-local@127.0.0.1:15437/videoagent")
    video_ids = [int(v) for v in args.videos.split(",")] if args.videos else None
    run = Run(Library(dsn, llm.embed, video_ids), on_event=show)
    try:
        answer = await Agent(llm, SkillRegistry(ROOT / "skills")).answer(args.request, run)
        print(f"\n{answer.text}\n\n{answer.steps} 步，{run.tokens} token，结束原因：{answer.stop}")
        for key in dict.fromkeys(k for k in run.evidence if f"[{k}]" in answer.text):
            c = run.evidence[key]
            print(f"  {key} {c.video_title} {c.start_ms // 60000:02}:{c.start_ms // 1000 % 60:02}")
    finally:
        # A failed run is the one worth reading, so the log is written either way.
        log = ROOT / "data" / "runs" / f"{time.strftime('%Y%m%d-%H%M%S')}.jsonl"
        log.parent.mkdir(parents=True, exist_ok=True)
        log.write_text("".join(json.dumps(e, ensure_ascii=False) + "\n" for e in run.events), encoding="utf8")
        print(f"运行日志：{log}")


if __name__ == "__main__":
    asyncio.run(main())
