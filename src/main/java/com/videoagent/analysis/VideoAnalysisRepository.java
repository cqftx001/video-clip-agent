package com.videoagent.analysis;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VideoAnalysisRepository extends JpaRepository<VideoAnalysis, Long> {

    Optional<VideoAnalysis> findFirstByVideoIdOrderByIdDesc(Long videoId);

    boolean existsByVideoIdAndStatus(Long videoId, AnalysisStatus status);

    /** M4 clipping uses the newest finished analysis (its claims and off-topic parts). */
    Optional<VideoAnalysis> findFirstByVideoIdAndStatusOrderByIdDesc(Long videoId, AnalysisStatus status);

    List<VideoAnalysis> findByStatus(AnalysisStatus status);

    List<VideoAnalysis> findByVideoIdOrderByIdDesc(Long videoId);
}
