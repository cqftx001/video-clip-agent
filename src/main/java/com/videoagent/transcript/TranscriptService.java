package com.videoagent.transcript;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TranscriptService {

    private final TranscriptSegmentRepository repository;

    public TranscriptService(TranscriptSegmentRepository repository) {
        this.repository = repository;
    }

    /** Replaces the whole transcript of a video in one transaction (used on first run and on retry). */
    @Transactional
    public int replaceSegments(Long videoId, List<RawSegment> segments) {
        repository.deleteByVideoId(videoId);
        repository.flush();
        List<TranscriptSegment> rows = new ArrayList<>();
        int seq = 1;
        for (RawSegment s : segments) {
            rows.add(new TranscriptSegment(videoId, seq++, s.startMs(), s.endMs(), s.text()));
        }
        repository.saveAll(rows);
        return rows.size();
    }

    public List<SegmentDto> listSegments(Long videoId) {
        return repository.findByVideoIdOrderBySeq(videoId).stream().map(SegmentDto::from).toList();
    }
}
