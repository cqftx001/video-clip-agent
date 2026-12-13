package com.videoagent.library;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Service;

/**
 * Finds chunks by meaning (vectors) and by words, and merges the two lists with reciprocal rank fusion:
 * a chunk scores 1 / (60 + rank) in each list it appears in. Only ranks are used, because a cosine distance
 * and a word score are not on the same scale.
 */
@Service
public class LibrarySearch {

    public enum Mode { HYBRID, MEANING, TERMS }

    private static final int CANDIDATES = 20;
    private static final int RRF_K = 60;

    private final ChunkStore store;
    private final EmbeddingModel embeddings;

    public LibrarySearch(ChunkStore store, EmbeddingModel embeddings) {
        this.store = store;
        this.embeddings = embeddings;
    }

    public List<ChunkStore.Row> search(String query, Mode mode, int limit) {
        return search(query, mode, limit, null);
    }

    /** videoIds = null searches the whole library. */
    public List<ChunkStore.Row> search(String query, Mode mode, int limit, List<Long> videoIds) {
        List<Long> byMeaning = mode == Mode.TERMS ? List.of() : store.byMeaning(embeddings.embed(query), videoIds, CANDIDATES);
        List<Long> byTerms = mode == Mode.MEANING ? List.of() : store.byTerms(query, videoIds, CANDIDATES);
        List<Long> ids = fuse(byMeaning, byTerms).stream().limit(limit).toList();
        return store.byIds(ids).stream().sorted(Comparator.comparingInt(r -> ids.indexOf(r.id()))).toList();
    }

    static List<Long> fuse(List<Long> a, List<Long> b) {
        Map<Long, Double> score = new HashMap<>();
        for (List<Long> list : List.of(a, b)) {
            for (int i = 0; i < list.size(); i++) score.merge(list.get(i), 1.0 / (RRF_K + i + 1), Double::sum);
        }
        return score.entrySet().stream()
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey).toList();
    }
}
