#!/usr/bin/env python3
"""Finding material for a compilation: one search (ONCE) against the agent that searches again (AGENT).

  python3 eval/library/agent_eval.py --save runs.json     # asks the running app, no video is cut
  python3 eval/library/agent_eval.py --load runs.json     # only prints the numbers again

recall    = relevant ranges covered by the parts the app kept / all relevant ranges
precision = kept parts that overlap a relevant range / kept parts
refused   = questions without an answer in the library for which nothing was kept
"""
import argparse, concurrent.futures, json, pathlib, statistics, time, urllib.request
from search_eval import HERE, found, get, seq


def run(base, question, mode):
    req = urllib.request.Request(base + "/api/compilations", json.dumps({"topic": question["query"], "mode": mode}).encode(),
                                 {"Content-Type": "application/json"})
    job = json.load(urllib.request.urlopen(req, timeout=60))
    while job["status"] == "RUNNING":
        time.sleep(1)
        job = get(f"{base}/api/compilations/{job['id']}")
    return {"question": question["id"], "mode": mode, "job": job}


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--base", default="http://127.0.0.1:8080")
    p.add_argument("--gold", default=HERE / "gold.json")
    p.add_argument("--save")
    p.add_argument("--load")
    p.add_argument("--modes", default="ONCE,AGENT")
    p.add_argument("--only", help="question ids, e.g. Q17,Q18")
    a = p.parse_args()
    gold = {q["id"]: q for q in json.loads(pathlib.Path(a.gold).read_text(encoding="utf8"))
            if not a.only or q["id"] in a.only.split(",")}
    if a.load:
        runs = json.loads(pathlib.Path(a.load).read_text(encoding="utf8"))
    else:
        with concurrent.futures.ThreadPoolExecutor(3) as pool:
            runs = list(pool.map(lambda x: run(a.base, *x), [(q, m) for q in gold.values() for m in a.modes.split(",")]))
        if a.save:
            pathlib.Path(a.save).write_text(json.dumps(runs, ensure_ascii=False), encoding="utf8")

    broken = {r["question"] for r in runs if r["job"]["status"] != "DONE"}
    if broken:
        print("left out in every mode, because a run failed:", *sorted(broken))
    runs = [r for r in runs if r["question"] not in broken]
    for mode in dict.fromkeys(r["mode"] for r in runs):
        mine = [r for r in runs if r["mode"] == mode]
        print(f"\n== {mode}   time P50 {statistics.median(r['job']['findMillis'] for r in mine) / 1000:.1f} s   "
              f"tool calls {sum(len(r['job']['toolCalls']) for r in mine) / len(mine):.1f} per question")
        kinds = {}
        for r in mine:
            q, parts = gold[r["question"]], r["job"]["found"]
            kinds.setdefault(q["kind"], []).append((q, parts))
        for kind, items in kinds.items():
            if not items[0][0]["relevant"]:
                print(f"  {kind}: refused {sum(not parts for _, parts in items)}/{len(items)}   "
                      + " ".join(f"{q['id']}:{len(parts)}" for q, parts in items if parts))
                continue
            recalls, precisions = [], []
            for q, parts in items:
                right = sum(bool(found([x], q["relevant"])) for x in parts)
                recalls.append(len(found(parts, q["relevant"])) / len(q["relevant"]))
                precisions.append(right / len(parts) if parts else 0)
            print(f"  {kind}: recall {statistics.mean(recalls):.0%}   precision {statistics.mean(precisions):.0%}   "
                  + " ".join(f"{q['id']}:{r:.0%}/{p:.0%}" for (q, _), r, p in zip(items, recalls, precisions)))


if __name__ == "__main__":
    main()
