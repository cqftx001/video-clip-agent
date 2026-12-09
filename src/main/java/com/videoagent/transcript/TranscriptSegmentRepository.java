package com.videoagent.transcript;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

public interface TranscriptSegmentRepository extends JpaRepository<TranscriptSegment, Long> {

    List<TranscriptSegment> findByVideoIdOrderBySeq(Long videoId);

    @Transactional
    void deleteByVideoId(Long videoId);
}
