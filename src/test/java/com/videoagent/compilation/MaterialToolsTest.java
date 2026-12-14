package com.videoagent.compilation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.videoagent.library.ChunkStore;
import com.videoagent.library.ChunkStore.Row;
import com.videoagent.library.LibrarySearch;
import java.util.List;
import org.junit.jupiter.api.Test;

class MaterialToolsTest {

    private final LibrarySearch search = mock(LibrarySearch.class);
    private final ChunkStore store = mock(ChunkStore.class);
    private final MaterialTools tools = new MaterialTools(search, store, List.of(1L));

    private static Row row(long id, int seq, String kind) {
        return new Row(id, 1L, "v", seq, "S1", "S1", 0, 1000, kind, "总结" + id, "原文" + id);
    }

    @Test
    void searchesAreLimitedAndKnownPartsAreOnlyNamedAgain() {
        when(search.search(anyString(), any(), anyInt(), eq(List.of(1L)))).thenReturn(List.of(row(5, 5, "正文")));
        assertThat(tools.firstSearch("主题", 10)).contains("原文5");
        assertThat(tools.searchLibrary("换个说法")).contains("总结5", "前面出现过").doesNotContain("原文5");
        for (int i = 1; i < MaterialTools.MAX_SEARCHES; i++) tools.searchLibrary("再搜");
        assertThat(tools.searchLibrary("超了")).contains("次数已用完");
        verify(search, times(1 + MaterialTools.MAX_SEARCHES)).search(anyString(), any(), anyInt(), eq(List.of(1L)));
        assertThat(tools.calls()).hasSize(MaterialTools.MAX_SEARCHES + 1);
        assertThat(tools.seen()).hasSize(1);
    }

    @Test
    void contextShowsTheNeighboursOfAPartThatWasFound() {
        when(search.search(anyString(), any(), anyInt(), eq(List.of(1L)))).thenReturn(List.of(row(5, 5, "正文")));
        when(store.byVideo(1L)).thenReturn(List.of(row(3, 3, "正文"), row(4, 4, "广告"), row(5, 5, "正文"), row(6, 6, "正文")));
        assertThat(tools.getContext(5L)).contains("没有这个片段编号"); // not found yet
        tools.searchLibrary("主题");
        assertThat(tools.getContext(5L)).contains("总结6").doesNotContain("总结3", "总结4", "总结5");
        assertThat(tools.seen()).extracting(Row::id).containsExactly(5L, 6L); // a neighbour can be used, too
    }
}
