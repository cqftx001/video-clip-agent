package com.videoagent.transcript;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SrtParserTest {

    @Test
    void parsesBlocksWithMultiLineTextAndBom() {
        String srt = "﻿1\r\n00:00:01,500 --> 00:00:03,000\r\n第一句\r\n\r\n"
                + "2\n00:01:02,050 --> 00:01:05,000\n<i>第二句</i>\n第二行\n\n";
        List<RawSegment> segs = SrtParser.parse(srt);
        assertThat(segs).containsExactly(
                new RawSegment(1500, 3000, "第一句"),
                new RawSegment(62050, 65000, "第二句 第二行"));
    }

    @Test
    void acceptsDotSeparatorAndShortFractions() {
        List<RawSegment> segs = SrtParser.parse("00:00:02.5 --> 00:00:04.25\nhello\n");
        assertThat(segs).containsExactly(new RawSegment(2500, 4250, "hello"));
    }

    @Test
    void skipsBlocksWithoutTimeLineOrText() {
        String srt = "garbage\n\n1\n00:00:01,000 --> 00:00:02,000\n\n\n2\n00:00:03,000 --> 00:00:04,000\nok\n";
        assertThat(SrtParser.parse(srt)).containsExactly(new RawSegment(3000, 4000, "ok"));
    }
}
