package com.videoagent.transcript;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Sanity checks before saving: sort by start time, drop empty or zero-length segments,
 * and clamp everything into [0, duration] so a click never seeks outside the video.
 */
public final class SegmentCleaner {

    private SegmentCleaner() {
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
            if (text.isEmpty() || end <= start) continue;
            out.add(new RawSegment(start, end, text));
        }
        return out;
    }
}
