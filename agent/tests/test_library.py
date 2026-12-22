"""Search against a real PostgreSQL with the Java version's own schema."""
import os
from pathlib import Path

import psycopg
import pytest

from vca.library import Library, fuse, terms

MIGRATIONS = Path(__file__).parents[2] / "src/main/resources/db/migration"


def test_terms_and_fusion_match_the_java_version():     # the cases of LibrarySearchTest.java
    assert terms("寄生虫，Redis 7.0 的GDP") == ["寄生", "生虫", "redis", "7", "0", "gdp"]
    assert terms("？！") == []
    assert fuse([1, 2, 3], [4, 2]) == [2, 1, 4, 3]


@pytest.fixture(scope="module")
def dsn():
    """TEST_DATABASE_URL must be an empty database; without it Docker starts one."""
    if url := os.environ.get("TEST_DATABASE_URL"):
        yield url
        return
    from testcontainers.postgres import PostgresContainer
    with PostgresContainer("pgvector/pgvector:pg16", driver=None) as postgres:
        yield postgres.get_connection_url()


def vector(axis: int) -> list[float]:
    return [1.0 if i == axis else 0.0 for i in range(1024)]


@pytest.fixture(scope="module")
def filled(dsn):
    rows = [(1, 1, "正文", "寄生虫怕高温", 0), (1, 2, "广告", "寄生虫药打折", None), (1, 3, "正文", "煮熟再吃", 1),
            (2, 1, "正文", "寄生虫的一生", 2)]
    with psycopg.connect(dsn) as db:
        for file in sorted(MIGRATIONS.glob("V*.sql")):
            db.execute(file.read_text(encoding="utf8"))
        columns = db.execute("select column_name, data_type from information_schema.columns where table_name = "
                             "'video_asset' and is_nullable = 'NO' and is_identity = 'NO'").fetchall()
        for video in (1, 2):
            values = {c: "now" if "time" in t else 0 if "int" in t else f"视频{video}" for c, t in columns}
            names = ", ".join(values)
            db.execute(f"insert into video_asset (id, {names}) values ({video}, {', '.join(['%s'] * len(values))})",
                       list(values.values()))
            db.execute("insert into library_index (video_id, status, created_at) values (%s, 'DONE', now())", [video])
        for video, seq, kind, text, axis in rows:
            db.execute("insert into library_chunk (video_id, seq, from_key, to_key, start_ms, end_ms, kind, summary, text, "
                       "embedding, terms) values (%s, %s, 'S0001', 'S0001', 0, 1000, %s, '', %s, %s::vector, %s)",
                       [video, seq, kind, text, None if axis is None else str(vector(axis)),
                        None if axis is None else terms(text)])
    return dsn


async def test_search_merges_meaning_and_words_and_skips_ads(filled):
    async def embed(_):
        return vector(1)                                # closest in meaning: 煮熟再吃
    found = [c.text for c in await Library(filled, embed).search("寄生虫", 10)]
    assert sorted(found) == sorted(["寄生虫怕高温", "煮熟再吃", "寄生虫的一生"])
    assert [c.text for c in await Library(filled, embed).search("寄生虫的一生", 1)] == ["寄生虫的一生"]


async def test_the_scope_the_user_picked_holds(filled):
    async def embed(_):
        return vector(2)                                # closest in meaning is in video 2
    assert {c.video_id for c in await Library(filled, embed, [1]).search("寄生虫的一生", 10)} == {1}


async def test_neighbours_stay_in_the_video_and_skip_ads(filled):
    async def embed(_):
        return vector(0)
    library = Library(filled, embed)
    first = (await library.search("高温", 1))[0]
    assert [c.text for c in await library.around(first, 2)] == ["寄生虫怕高温", "煮熟再吃"]
