package com.videoagent.library;

import java.util.List;

/** What the model returns: the transcript split by topic. Only IDs, never times. */
public record SplitDraft(List<Part> parts) {

    public record Part(String from, String to, String kind, String summary) {
    }
}
