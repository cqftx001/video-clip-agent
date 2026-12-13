package com.videoagent.library;

import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** The library_chunk table. Plain SQL instead of JPA, because of the vector column and the two searches. */
@Repository
public class ChunkStore {

    /** A stored chunk. */
    public record Row(Long id, Long videoId, String videoTitle, int seq, String fromKey, String toKey, long startMs,
                      long endMs, String kind, String summary, String text) {

        public boolean searchable() {
            return Chunk.CONTENT.equals(kind);
        }
    }

    private static final String SELECT = """
            select c.id, c.video_id, v.title as video_title, c.seq, c.from_key, c.to_key, c.start_ms, c.end_ms,
                   c.kind, c.summary, c.text
            from library_chunk c join video_asset v on v.id = c.video_id
            """;

    private final JdbcClient jdbc;

    public ChunkStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** vectors has one entry per searchable chunk, in order. */
    @Transactional
    public void replace(Long videoId, List<Chunk> chunks, List<float[]> vectors) {
        deleteByVideo(videoId);
        int seq = 1;
        int v = 0;
        for (Chunk c : chunks) {
            jdbc.sql("""
                    insert into library_chunk (video_id, seq, from_key, to_key, start_ms, end_ms, kind, summary, text, embedding, terms)
                    values (:video, :seq, :from, :to, :start, :end, :kind, :summary, :text, cast(:embedding as vector), cast(:terms as text[]))
                    """)
                    .param("video", videoId).param("seq", seq++)
                    .param("from", c.fromKey()).param("to", c.toKey())
                    .param("start", c.startMs()).param("end", c.endMs())
                    .param("kind", c.kind()).param("summary", c.summary()).param("text", c.text())
                    .param("embedding", c.searchable() ? literal(vectors.get(v++)) : null)
                    .param("terms", c.searchable() ? Terms.of(c.searchText()).toArray(String[]::new) : null)
                    .update();
        }
    }

    public void deleteByVideo(Long videoId) {
        jdbc.sql("delete from library_chunk where video_id = :video").param("video", videoId).update();
    }

    public List<Row> byVideo(Long videoId) {
        return jdbc.sql(SELECT + "where c.video_id = :video order by c.seq").param("video", videoId).query(Row.class).list();
    }

    public List<Row> byIds(List<Long> ids) {
        if (ids.isEmpty()) return List.of();
        return jdbc.sql(SELECT + "where c.id in (:ids)").param("ids", ids).query(Row.class).list();
    }

    /** Closest in meaning first (cosine distance). videoIds = null searches the whole library. */
    public List<Long> byMeaning(float[] query, List<Long> videoIds, int limit) {
        return jdbc.sql("""
                select id from library_chunk where embedding is not null
                and (cast(:videos as bigint[]) is null or video_id = any (cast(:videos as bigint[])))
                order by embedding <=> cast(:query as vector), id limit :limit
                """).param("query", literal(query)).param("videos", array(videoIds)).param("limit", limit)
                .query(Long.class).list();
    }

    /**
     * Chunks that share terms with the query. Each shared term counts ln(1 + chunks / chunks with this term),
     * so a rare term (寄生) weighs more than one that is everywhere (一个).
     */
    public List<Long> byTerms(String query, List<Long> videoIds, int limit) {
        String[] terms = Terms.of(query).toArray(String[]::new);
        if (terms.length == 0) return List.of();
        return jdbc.sql("""
                with hit as (
                    select c.id, t.term
                    from library_chunk c cross join lateral unnest(c.terms) as t (term)
                    where c.terms && cast(:terms as text[]) and t.term = any (cast(:terms as text[]))
                    and (cast(:videos as bigint[]) is null or c.video_id = any (cast(:videos as bigint[])))
                ), weight as (
                    select term, ln(1 + (select count(*) from library_chunk where terms is not null)::float / count(*)) as w
                    from hit group by term
                )
                select hit.id from hit join weight using (term)
                group by hit.id order by sum(w) desc, hit.id limit :limit
                """).param("terms", terms).param("videos", array(videoIds)).param("limit", limit).query(Long.class).list();
    }

    private static Long[] array(List<Long> ids) {
        return ids == null ? null : ids.toArray(Long[]::new);
    }

    private static String literal(float[] vector) {
        List<String> parts = new ArrayList<>(vector.length);
        for (float f : vector) parts.add(Float.toString(f));
        return "[" + String.join(",", parts) + "]";
    }
}
