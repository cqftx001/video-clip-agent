package com.videoagent.transcript;

public record SegmentDto(String id, int seq, long startMs, long endMs, String text) {

    public static SegmentDto from(TranscriptSegment s) {
        return new SegmentDto(s.getSegKey(), s.getSeq(), s.getStartMs(), s.getEndMs(), s.getText());
    }
}
