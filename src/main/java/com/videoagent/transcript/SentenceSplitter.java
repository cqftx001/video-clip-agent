package com.videoagent.transcript;

import java.util.ArrayList;
import java.util.List;

/**
 * Re-cuts ASR output into sentences.
 *
 * Whisper cuts audio into windows of roughly 10–30 s, so its segments often end in the middle of a word
 * ("高并" | "发"), and a segment may hold several sentences. A citation then points at half a sentence.
 * This class glues all ASR text together and cuts it again at sentence ends (。！？), or at a comma
 * once a sentence gets too long.
 *
 * Times: ASR only gives a start/end per segment, not per character. Each character gets an equal share
 * of its segment's time (a 10-character segment of 5 s → 0.5 s per character), so a new sentence starts
 * at the estimated time of its first character. Good enough to land within a second of the sentence.
 *
 * Only used for ASR. Subtitle files (.srt) were cut by a person and are kept as they are.
 */
public final class SentenceSplitter {

    /** After this many characters, cut at the next comma. */
    static final int SOFT_MAX = 60;
    /** After this many characters, cut anywhere (some ASR output has no punctuation at all). */
    static final int HARD_MAX = 120;

    private SentenceSplitter() {
    }

    public static List<RawSegment> resegment(List<RawSegment> input) {
        List<RawSegment> segments = new ArrayList<>(input);
        segments.sort(java.util.Comparator.comparingLong(RawSegment::startMs));
        // 1) Flatten to characters, each with its own estimated start and end time.
        StringBuilder text = new StringBuilder();
        List<long[]> times = new ArrayList<>();
        for (RawSegment s : segments) {
            String t = s.text() == null ? "" : toFullWidth(s.text().strip());
            if (t.isEmpty() || s.endMs() < s.startMs()) continue;
            if (!text.isEmpty() && isAsciiWord(text.charAt(text.length() - 1)) && isAsciiWord(t.charAt(0))) {
                text.append(' ');           // "Redis" + "is" must not become "Redisis"
                times.add(new long[] {s.startMs(), s.startMs()});
            }
            double perChar = (double) (s.endMs() - s.startMs()) / t.length();
            for (int i = 0; i < t.length(); i++) {
                text.append(t.charAt(i));
                times.add(new long[] {s.startMs() + Math.round(i * perChar), s.startMs() + Math.round((i + 1) * perChar)});
            }
        }

        // 2) Walk the characters and close a sentence at 。！？ (or a comma / anywhere when too long).
        List<RawSegment> out = new ArrayList<>();
        int from = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int len = i - from + 1;
            boolean end = c == '。' || c == '！' || c == '？'
                    || (len >= SOFT_MAX && (c == '，' || c == '；'))
                    || len >= HARD_MAX
                    || i == text.length() - 1;
            if (end) {
                add(out, text.substring(from, i + 1), times.get(from)[0], times.get(i)[1]);
                from = i + 1;
            }
        }
        return out;
    }

    /** Drops pieces that are only punctuation (e.g. a lone "。") and strips leading punctuation. */
    private static void add(List<RawSegment> out, String sentence, long startMs, long endMs) {
        String s = sentence.replaceFirst("^[\\p{P}\\s]+", "").strip();
        if (s.isEmpty() || endMs <= startMs) return;
        out.add(new RawSegment(startMs, endMs, s));
    }

    /**
     * Chinese text should use full-width punctuation. A comma or colon between two digits stays
     * as it is ("1,000", "12:30"); periods are never touched because of "3.5" and "v1.2".
     * Whisper sometimes writes a space instead of a comma between Chinese clauses ("大家好 今天");
     * a space between two Chinese characters becomes "，" (a space next to English, as in "用 Redis", stays).
     */
    static String toFullWidth(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean betweenDigits = i > 0 && i < s.length() - 1
                    && Character.isDigit(s.charAt(i - 1)) && Character.isDigit(s.charAt(i + 1));
            switch (c) {
                case ',' -> sb.append(betweenDigits ? ',' : '，');
                case ':' -> sb.append(betweenDigits ? ':' : '：');
                case '?' -> sb.append('？');
                case '!' -> sb.append('！');
                case ';' -> sb.append('；');
                case ' ' -> {
                    boolean cjkBoth = i > 0 && i < s.length() - 1 && isCjk(s.charAt(i - 1)) && isCjk(s.charAt(i + 1));
                    sb.append(cjkBoth ? '，' : ' ');
                }
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean isCjk(char c) {
        return Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
    }

    private static boolean isAsciiWord(char c) {
        return c < 128 && Character.isLetterOrDigit(c);
    }
}
