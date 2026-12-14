package com.videoagent.compilation;

import com.videoagent.analysis.AnalysisStatus;
import com.videoagent.analysis.VideoTools.ToolCall;
import com.videoagent.compilation.MaterialPicker.Found;
import java.time.Instant;
import java.util.List;

/** found is null while the search runs. URLs are only set once there is a video. */
public record CompilationDto(Long id, String topic, Compilation.Mode mode, Long targetMs, List<Long> videoIds, AnalysisStatus status,
                             List<Found> found, List<Piece> pieces, List<ToolCall> toolCalls, String note,
                             String errorMessage, long totalMs, long findMillis, long renderMillis,
                             String videoUrl, String vttUrl, String srtUrl, Instant createdAt) {

    /** cut… = where it is in the original video; clipStartMs = where it starts in the compilation. */
    public record Piece(Long videoId, String videoTitle, String from, String to, long cutStartMs, long cutEndMs,
                        long clipStartMs, String summary) {
    }
}
