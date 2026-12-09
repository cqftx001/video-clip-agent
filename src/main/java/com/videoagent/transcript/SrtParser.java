package com.videoagent.transcript;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses SubRip (.srt) text. Each block looks like:
 * <pre>
 * 12
 * 00:01:02,500 --> 00:01:05,000
 * 第一行
 * 第二行
 * </pre>
 * Index lines are ignored; multi-line text is joined with a space.
 */
public final class SrtParser {

    private static final Pattern TIME_LINE = Pattern.compile(
            "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})");

    private SrtParser() {
    }

    public static List<RawSegment> parse(String srt) {
        String normalized = srt.replace("﻿", "").replace("\r\n", "\n").replace('\r', '\n');
        List<RawSegment> result = new ArrayList<>();
        // Blocks are separated by one or more blank lines.
        for (String block : normalized.split("\n\\s*\n")) {
            String[] lines = block.strip().split("\n");
            int timeLineIndex = -1;
            Matcher m = null;
            for (int i = 0; i < lines.length && i < 2; i++) {
                Matcher candidate = TIME_LINE.matcher(lines[i]);
                if (candidate.find()) {
                    timeLineIndex = i;
                    m = candidate;
                    break;
                }
            }
            if (m == null) {
                continue; // not a subtitle block
            }
            long start = toMs(m.group(1), m.group(2), m.group(3), m.group(4));
            long end = toMs(m.group(5), m.group(6), m.group(7), m.group(8));
            StringBuilder text = new StringBuilder();
            for (int i = timeLineIndex + 1; i < lines.length; i++) {
                String line = stripTags(lines[i]).strip();
                if (line.isEmpty()) continue;
                if (!text.isEmpty()) text.append(' ');
                text.append(line);
            }
            if (!text.isEmpty()) {
                result.add(new RawSegment(start, end, text.toString()));
            }
        }
        return result;
    }

    private static long toMs(String h, String m, String s, String frac) {
        // "5" -> 500 ms, "50" -> 500 ms, "500" -> 500 ms
        String ms = (frac + "00").substring(0, 3);
        return ((Long.parseLong(h) * 60 + Long.parseLong(m)) * 60 + Long.parseLong(s)) * 1000 + Long.parseLong(ms);
    }

    /** Removes simple formatting tags like <i>, </b>, {\an8}. */
    private static String stripTags(String line) {
        return line.replaceAll("<[^>]+>", "").replaceAll("\\{\\\\[^}]*}", "");
    }
}
