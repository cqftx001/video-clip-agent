package com.videoagent.library;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Search terms of a text. PostgreSQL cannot split Chinese into words, so Chinese text becomes overlapping
 * pairs of characters (寄生虫 → 寄生, 生虫), like the CJK analyzer of Elasticsearch. Latin words and numbers stay whole.
 */
final class Terms {

    private static final Pattern RUN = Pattern.compile("\\p{IsHan}+|[\\p{IsLatin}\\p{Nd}]+");

    private Terms() {
    }

    static Set<String> of(String text) {
        Set<String> terms = new LinkedHashSet<>();
        Matcher m = RUN.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            String run = m.group();
            if (Character.UnicodeScript.of(run.codePointAt(0)) != Character.UnicodeScript.HAN) {
                terms.add(run);
                continue;
            }
            int[] chars = run.codePoints().toArray();
            for (int i = 0; i + 1 < chars.length; i++) terms.add(new String(chars, i, 2));
        }
        return terms;
    }
}
