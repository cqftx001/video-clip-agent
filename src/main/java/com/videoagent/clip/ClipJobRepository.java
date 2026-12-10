package com.videoagent.clip;

import com.videoagent.analysis.AnalysisStatus;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ClipJobRepository extends JpaRepository<ClipJob, Long> {

    List<ClipJob> findByVideoIdOrderByIdDesc(Long videoId);

    List<ClipJob> findByStatus(AnalysisStatus status);

    boolean existsByVideoIdAndStatus(Long videoId, AnalysisStatus status);
}
