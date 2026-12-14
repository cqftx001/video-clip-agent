#!/usr/bin/env python3
"""Library search: recall of the right parts, for each way of searching.

  python3 eval/library/search_eval.py                # the running app: HYBRID, MEANING, TERMS
  python3 eval/library/search_eval.py --variants     # also: what to index (text / summary / both), computed here

Recall@5 = relevant parts found in the first 5 results / min(5, number of relevant parts).
A result counts when it overlaps a relevant range of sentences, so the gold file survives a new split.
--variants needs LLM_API_KEY and LLM_BASE_URL (embeddings only, a fraction of a cent).
"""
import argparse, json, math, os, pathlib, re, sys, urllib.parse, urllib.request

HERE = pathlib.Path(__file__).parent
seq = lambda key: int(key[1:])


def get(url):
    with urllib.request.urlopen(url, timeout=60) as r:
        return json.load(r)


def found(results, gold):
    """Which relevant ranges are covered by these results."""
    return {i for i, g in enumerate(gold) for r in results
            if r["videoTitle"] == g["video"] and seq(r["fromKey"]) <= seq(g["to"]) and seq(g["from"]) <= seq(r["toKey"])}


def report(name, questions, run):
    by_kind, first, details = {}, 0, []
    for q in questions:
        top = run(q["query"])[:5]
        recall = min(1.0, len(found(top, q["relevant"])) / min(5, len(q["relevant"])))
        first += bool(found(top[:1], q["relevant"]))
        by_kind.setdefault(q["kind"], []).append(recall)
        details.append((q["id"], recall))
    every = [r for rs in by_kind.values() for r in rs]
    kinds = "  ".join(f"{k} {sum(v) / len(v):.0%}" for k, v in by_kind.items())
    misses = " ".join(f"{i}:{r:.0%}" for i, r in details if r < 1)
    print(f"{name:<18} Recall@5 {sum(every) / len(every):6.1%}   first result right {first}/{len(questions)}   {kinds}\n{'':<18} not complete: {misses or '-'}")


def terms(text):
    out = {}
    for run in re.findall(r"[㐀-鿿]+|[a-z0-9]+", text.lower()):
        for t in ([run] if run.isascii() else [run[i:i + 2] for i in range(len(run) - 1)]):
            out[t] = 1
    return set(out)


def embed(texts):
    vectors = []
    for i in range(0, len(texts), 10):
        req = urllib.request.Request(os.environ["LLM_BASE_URL"] + "/v1/embeddings",
            json.dumps({"model": os.environ.get("EMBEDDING_MODEL", "text-embedding-v4"), "input": texts[i:i + 10],
                        "dimensions": 1024, "encoding_format": "float"}).encode(),
            {"Authorization": "Bearer " + os.environ["LLM_API_KEY"], "Content-Type": "application/json"})
        vectors += [d["embedding"] for d in json.load(urllib.request.urlopen(req, timeout=60))["data"]]
    return vectors


def cosine(a, b):
    return sum(x * y for x, y in zip(a, b)) / math.sqrt(sum(x * x for x in a) * sum(y * y for y in b))


def fuse(*lists):
    score = {}
    for ids in lists:
        for rank, i in enumerate(ids[:20], 1):
            score[i] = score.get(i, 0) + 1 / (60 + rank)
    return sorted(score, key=lambda i: (-score[i], i))


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--base", default="http://127.0.0.1:8080")
    p.add_argument("--gold", default=HERE / "gold.json")
    p.add_argument("--variants", action="store_true")
    a = p.parse_args()
    gold = json.loads(pathlib.Path(a.gold).read_text(encoding="utf8"))
    asked = [q for q in gold if q["relevant"]]

    def api(mode):
        return lambda q: get(f"{a.base}/api/library/search?limit=5&mode={mode}&q={urllib.parse.quote(q)}")
    print(f"{len(asked)} questions with an answer in the library")
    for mode in ("MEANING", "TERMS", "HYBRID"):
        report(mode, asked, api(mode))
    if not a.variants:
        return

    chunks = [c for v in get(a.base + "/api/library") for c in get(f"{a.base}/api/videos/{v['videoId']}/library/chunks")
              if c["kind"] == "正文"]
    print(f"\nWhat to index ({len(chunks)} parts)")
    questions = {q["query"]: v for q, v in zip(gold, embed([q["query"] for q in gold]))}
    for name, text in (("text", lambda c: c["text"]), ("summary", lambda c: c["summary"] or c["text"]),
                       ("summary + text", lambda c: c["summary"] + "\n" + c["text"])):
        vectors = embed([text(c) for c in chunks])
        words = [terms(text(c)) for c in chunks]

        def by_meaning(q):
            return sorted(range(len(chunks)), key=lambda i: (-cosine(questions[q], vectors[i]), chunks[i]["id"]))

        def by_terms(q):
            score = {}
            for t in terms(q):
                hit = [i for i, w in enumerate(words) if t in w]
                for i in hit:
                    score[i] = score.get(i, 0) + math.log(1 + len(chunks) / len(hit))
            return sorted(score, key=lambda i: (-score[i], chunks[i]["id"]))
        pick = lambda ids: [chunks[i] for i in ids]
        report(name + " / M", asked, lambda q: pick(by_meaning(q)))
        report(name + " / T", asked, lambda q: pick(by_terms(q)))
        report(name + " / H", asked, lambda q: pick(fuse(by_meaning(q), by_terms(q))))
        if name == "summary + text":
            best = lambda q: max(cosine(questions[q], v) for v in vectors)
            print("\nHighest similarity, in the library:    ", " ".join(f"{best(q['query']):.2f}" for q in asked))
            print("Highest similarity, not in the library:", " ".join(f"{q['query']} {best(q['query']):.2f}" for q in gold if not q["relevant"]))


if __name__ == "__main__":
    sys.exit(main())
