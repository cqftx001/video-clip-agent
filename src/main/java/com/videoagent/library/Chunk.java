package com.videoagent.library;

/** One topic of a video: segments fromKey..toKey on the original timeline. */
public record Chunk(String fromKey, String toKey, long startMs, long endMs, String kind, String summary, String text) {

    public static final String CONTENT = "正文";

    /** Intros, ads and the like stay in the table (the model may be wrong) but are never found. */
    public boolean searchable() {
        return CONTENT.equals(kind);
    }

    /** The summary names things correctly where speech recognition did not; the text has the details. */
    public String searchText() {
        return summary.isBlank() ? text : summary + "\n" + text;
    }
}
