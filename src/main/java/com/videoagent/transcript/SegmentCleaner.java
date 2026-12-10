package com.videoagent.transcript;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Sanity checks before saving: sort by start time, drop empty, punctuation-only (ASR sometimes returns a
 * lone "。") or zero-length segments, and clamp everything into [0, duration] so a click never seeks
 * outside the video.
 */
public final class SegmentCleaner {

    private static final java.util.regex.Pattern PUNCTUATION_ONLY = java.util.regex.Pattern.compile("[\\p{P}\\p{S}\\s]+");

    /**
     * Sentences Whisper is known to "hear" in music or silence (its training data had many videos ending
     * with these credits). In a real run it produced the first one over a 30 s music intro with high
     * confidence, so confidence thresholds cannot catch it. VAD in the ASR server is the real fix;
     * this list is the fallback for servers without VAD (e.g. OpenAI whisper-1).
     */
    static final List<String> KNOWN_HALLUCINATIONS = List.of(
            "请不吝点赞", "订阅转发打赏", "明镜与点点栏目", "字幕由Amara", "Amara.org社区",
            "字幕志愿者", "优优独播剧场", "YoYoTelevisionSeries");

    private SegmentCleaner() {
    }

    /** ASR only: drops whole segments that contain a known hallucination phrase (spaces/punctuation ignored). */
    public static List<RawSegment> dropKnownHallucinations(List<RawSegment> raw) {
        List<RawSegment> out = new ArrayList<>();
        for (RawSegment s : raw) {
            String t = s.text() == null ? "" : s.text().replaceAll("[\\p{P}\\p{Z}\\s]", "");
            if (KNOWN_HALLUCINATIONS.stream().noneMatch(h -> t.contains(h.replaceAll("[\\p{P}\\s]", "")))) out.add(s);
        }
        return out;
    }

    public static List<RawSegment> clean(List<RawSegment> raw, Long durationMs) {
        List<RawSegment> sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingLong(RawSegment::startMs));
        List<RawSegment> out = new ArrayList<>();
        for (RawSegment s : sorted) {
            String text = s.text() == null ? "" : s.text().strip();
            long start = Math.max(0, s.startMs());
            long end = s.endMs();
            if (durationMs != null) {
                if (start >= durationMs) continue; // starts after the video ends
                end = Math.min(end, durationMs);
            }
            if (text.isEmpty() || PUNCTUATION_ONLY.matcher(text).matches() || end <= start) continue;
            out.add(new RawSegment(start, end, text));
        }
        return out;
    }
}
