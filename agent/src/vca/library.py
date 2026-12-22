"""Read access to the library that the Java version fills (tables video_asset, library_chunk).

Same search as LibrarySearch.java: 20 by meaning + 20 by words, merged by reciprocal rank fusion.
"""
from collections.abc import Awaitable, Callable
from dataclasses import dataclass

import psycopg
import regex
from psycopg.rows import class_row

CANDIDATES = 20
RRF_K = 60
RUN = regex.compile(r"\p{Han}+|[\p{Latin}\p{Nd}]+")
HAN = regex.compile(r"\p{Han}")


@dataclass(frozen=True)
class Chunk:
    id: int
    video_id: int
    video_title: str
    seq: int
    start_ms: int
    end_ms: int
    kind: str
    summary: str
    text: str

    @property
    def key(self) -> str:
        return f"C{self.id}"

    def __str__(self) -> str:
        return f"{self.key}｜{self.video_title}｜{self.summary}\n{self.text}"


SELECT = """
    select c.id, c.video_id, v.title as video_title, c.seq, c.start_ms, c.end_ms, c.kind, c.summary, c.text
    from library_chunk c join video_asset v on v.id = c.video_id
"""

BY_MEANING = """
    select id from library_chunk
    where embedding is not null and (%(videos)s::bigint[] is null or video_id = any (%(videos)s::bigint[]))
    order by embedding <=> %(vector)s::vector, id limit %(limit)s
"""

# Each shared term counts ln(1 + chunks / chunks with this term): a rare term weighs more than a common one.
BY_TERMS = """
    with hit as (
        select c.id, t.term
        from library_chunk c cross join lateral unnest(c.terms) as t (term)
        where c.terms && %(terms)s::text[] and t.term = any (%(terms)s::text[])
        and (%(videos)s::bigint[] is null or c.video_id = any (%(videos)s::bigint[]))
    ), weight as (
        select term, ln(1 + (select count(*) from library_chunk where terms is not null)::float / count(*)) as w
        from hit group by term
    )
    select hit.id from hit join weight using (term)
    group by hit.id order by sum(w) desc, hit.id limit %(limit)s
"""


class Library:
    """video_ids limits every query to the videos the user picked. The model neither sees nor sets it."""

    def __init__(self, dsn: str, embed: Callable[[str], Awaitable[list[float]]], video_ids: list[int] | None = None):
        self.dsn = dsn
        self.embed = embed
        self.video_ids = video_ids

    async def search(self, query: str, limit: int) -> list[Chunk]:
        vector = "[" + ",".join(map(str, await self.embed(query))) + "]"
        params = {"videos": self.video_ids, "vector": vector, "terms": terms(query), "limit": CANDIDATES}
        async with await self._connect() as db:
            by_meaning = [r[0] for r in await (await db.execute(BY_MEANING, params)).fetchall()]
            by_terms = [r[0] for r in await (await db.execute(BY_TERMS, params)).fetchall()]
            ids = fuse(by_meaning, by_terms)[:limit]
            chunks = await self._chunks(db, "where c.id = any (%(ids)s)", {"ids": ids})
        return sorted(chunks, key=lambda c: ids.index(c.id))

    async def around(self, chunk: Chunk, distance: int) -> list[Chunk]:
        """The chunk itself and its neighbours in the same video, without intros, ads and the like."""
        async with await self._connect() as db:
            return await self._chunks(db, "where c.video_id = %(video)s and c.kind = '正文' "
                                          "and c.seq between %(first)s and %(last)s order by c.seq",
                                      {"video": chunk.video_id, "first": chunk.seq - distance, "last": chunk.seq + distance})

    async def _connect(self) -> psycopg.AsyncConnection:
        return await psycopg.AsyncConnection.connect(self.dsn)

    @staticmethod
    async def _chunks(db, where: str, params: dict) -> list[Chunk]:
        async with db.cursor(row_factory=class_row(Chunk)) as cursor:
            return await (await cursor.execute(SELECT + where, params)).fetchall()


def terms(text: str) -> list[str]:
    """Chinese as overlapping pairs of characters (寄生虫 → 寄生, 生虫); Latin words and numbers stay whole."""
    out: dict[str, None] = {}
    for run in RUN.findall(text.lower()):
        out.update(dict.fromkeys(run[i:i + 2] for i in range(len(run) - 1)) if HAN.match(run) else {run: None})
    return list(out)


def fuse(*rankings: list[int]) -> list[int]:
    score: dict[int, float] = {}
    for ranking in rankings:
        for rank, id in enumerate(ranking, 1):
            score[id] = score.get(id, 0) + 1 / (RRF_K + rank)
    return sorted(score, key=lambda id: (-score[id], id))
