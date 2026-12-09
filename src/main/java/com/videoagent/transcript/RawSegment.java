package com.videoagent.transcript;

/** A segment as it comes out of a subtitle file or ASR, before it gets an ID and is saved. */
public record RawSegment(long startMs, long endMs, String text) {
}
