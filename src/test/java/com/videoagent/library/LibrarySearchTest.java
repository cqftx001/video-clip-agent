package com.videoagent.library;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class LibrarySearchTest {

    @Test
    void chineseBecomesPairsAndLatinWordsStayWhole() {
        assertThat(Terms.of("寄生虫，Redis 7.0 的GDP")).containsExactly("寄生", "生虫", "redis", "7", "0", "gdp");
        assertThat(Terms.of("？！")).isEmpty();
    }

    @Test
    void aChunkInBothListsBeatsTheTopOfOneList() {
        assertThat(LibrarySearch.fuse(List.of(1L, 2L, 3L), List.of(4L, 2L))).containsExactly(2L, 1L, 4L, 3L);
    }
}
