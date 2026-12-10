package com.videoagent.transcript;

import java.nio.file.Path;
import java.util.List;

/** Speech recognition behind a small interface, so the provider can be swapped or faked in tests. */
public interface SpeechToText {

    /**
     * Returns timestamped segments for an audio file. Times are relative to the start of the file.
     * language: "zh", "en" …, "auto" to let the model detect it, or null for the configured default.
     */
    List<RawSegment> transcribe(Path audioFile, String language);

    /** Short label saved with the video, e.g. "asr:whisper-1". */
    String name();

    boolean isConfigured();
}
