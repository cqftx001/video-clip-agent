#!/usr/bin/env python3
"""
Eval for video-clip-agent. Talks to a running app (default http://localhost:8090) and compares its
output with hand-made gold files in eval/gold/*.json (one per video, see gold/example.json).

For every gold video it starts one baseline analysis, one agent analysis and one clip, waits for them,
and prints a Markdown table. Only standard library, so `python3 eval/run_eval.py` is all you need.

Metrics (all computed by code except "support", which needs a person):
  claim recall      gold claims matched by a system claim / gold claims.
                    A gold claim is matched when a system claim's evidence covers at least one of its segments.
  citation validity valid citations / all citations (the app's own CitationValidator counts).
  clip core kept    gold claims whose segments are at least half inside the clip / gold claims.
  clip fill         clip length / target.
  cuts in pause     clip cut points that landed in a detected pause / all cut points.
  support (manual)  support_check.csv lists every system claim with its evidence text: mark y/n.

Usage:
  python3 eval/run_eval.py                      # all gold files with split=dev
  python3 eval/run_eval.py --split holdout      # the held-out video, run once at the very end
  python3 eval/run_eval.py --reuse              # use the newest finished runs instead of starting new ones
"""
import argparse
import csv
import glob
import json
import os
import time
import urllib.request

BASE = os.environ.get("APP_URL", "http://localhost:8090")


def call(method, path, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method,
                                 headers={"Content-Type": "application/json"} if data else {})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.loads(r.read().decode())


def wait(path, timeout_s=900):
    start = time.time()
    while time.time() - start < timeout_s:
        x = call("GET", path)
        if x["status"] != "RUNNING":
            return x
        time.sleep(3)
    raise TimeoutError(path)


def keys_between(order, a, b):
    """All segment keys from a to b (inclusive), using the transcript order."""
    i, j = order.index(a), order.index(b)
    return set(order[min(i, j):max(i, j) + 1])


def analysis_run(video_id, mode, reuse):
    if reuse:
        for r in call("GET", f"/api/videos/{video_id}/analyses"):
            if r["mode"] == mode and r["status"] == "DONE":
                return call("GET", f"/api/videos/{video_id}/analyses/{r['id']}")
    a = call("POST", f"/api/videos/{video_id}/analysis?mode={mode}")
    return wait(f"/api/videos/{video_id}/analyses/{a['id']}")


def clip_run(video_id, target, reuse):
    if reuse:
        for c in call("GET", f"/api/videos/{video_id}/clips"):
            if c["status"] == "DONE" and c["targetMs"] == target * 1000:
                return c
    c = call("POST", f"/api/videos/{video_id}/clips", {"targetSeconds": target})
    return wait(f"/api/videos/{video_id}/clips/{c['id']}")


def claim_recall(gold, analysis, order):
    covered = []
    for c in analysis.get("claims", []):
        keys = set()
        for e in c["evidence"]:
            if e.get("visualKey") is None:
                keys |= keys_between(order, e["from"], e["to"])
        covered.append(keys)
    hit = sum(1 for g in gold["claims"] if any(set(g["segments"]) & k for k in covered))
    return hit, len(gold["claims"])


def clip_scores(gold, clip, order):
    kept = set()
    for p in clip["pieces"]:
        kept |= keys_between(order, p["from"], p["to"])
    core = sum(1 for g in gold["claims"] if len(set(g["segments"]) & kept) * 2 >= len(g["segments"]))
    cuts = [p["startInPause"] for p in clip["pieces"]] + [p["endInPause"] for p in clip["pieces"]]
    return core, clip["totalMs"] / clip["targetMs"], sum(cuts), len(cuts)


def pct(a, b):
    return f"{a}/{b} ({a * 100 // b}%)" if b else "-"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--split", default="dev")
    ap.add_argument("--reuse", action="store_true")
    args = ap.parse_args()

    here = os.path.dirname(os.path.abspath(__file__))
    golds = [json.load(open(f, encoding="utf-8")) for f in sorted(glob.glob(os.path.join(here, "gold", "*.json")))
             if not f.endswith("example.json")]
    golds = [g for g in golds if g.get("split", "dev") == args.split]
    if not golds:
        print(f"no gold files with split={args.split} in eval/gold/ (example.json is ignored)")
        return

    rows, support = [], []
    for g in golds:
        vid = g["videoId"]
        segs = call("GET", f"/api/videos/{vid}/segments")
        order = [s["id"] for s in segs]
        text = {s["id"]: s["text"] for s in segs}
        row = {"video": vid}
        for mode in ("transcript-only", "agent"):
            a = analysis_run(vid, mode, args.reuse)
            hit, n = claim_recall(g, a, order)
            row[mode] = (hit, n, a["citationsValid"], a["citationsTotal"], a["llmMillis"], a.get("toolCallCount", 0))
            for c in a.get("claims", []):
                ev = " / ".join(f"{e['from']}-{e['to']}: " + "".join(
                    text[k] for k in order if k in keys_between(order, e["from"], e["to"]))
                    for e in c["evidence"] if e.get("visualKey") is None)
                support.append([vid, mode, a["id"], c["text"], ev, ""])
        c = clip_run(vid, g.get("targetSeconds", 60), args.reuse)
        row["clip"] = clip_scores(g, c, order) + (len(g["claims"]),)
        rows.append(row)

    print(f"\n## Eval ({args.split}, {len(rows)} videos, {time.strftime('%Y-%m-%d %H:%M')})\n")
    print("| video | mode | claim recall | citation validity | LLM s | tool calls |")
    print("|---|---|---|---|---|---|")
    tot = {m: [0, 0, 0, 0] for m in ("transcript-only", "agent")}
    for r in rows:
        for m in ("transcript-only", "agent"):
            hit, n, v, t, ms, tools = r[m]
            print(f"| {r['video']} | {m} | {pct(hit, n)} | {pct(v, t)} | {ms / 1000:.1f} | {tools} |")
            for k, x in enumerate((hit, n, v, t)):
                tot[m][k] += x
    for m, (hit, n, v, t) in tot.items():
        print(f"| **all** | {m} | {pct(hit, n)} | {pct(v, t)} | | |")

    print("\n| video | clip core kept | fill | cuts in pause |")
    print("|---|---|---|---|")
    for r in rows:
        core, fill, inp, cuts, n = r["clip"]
        print(f"| {r['video']} | {pct(core, n)} | {fill * 100:.0f}% | {pct(inp, cuts)} |")

    out = os.path.join(here, "support_check.csv")
    with open(out, "w", newline="", encoding="utf-8-sig") as f:
        w = csv.writer(f)
        w.writerow(["video", "mode", "analysis", "claim", "evidence text", "supported (y/n)"])
        w.writerows(support)
    print(f"\nManual step: open {out} and fill the last column (does the evidence text support the claim?).")


if __name__ == "__main__":
    main()
