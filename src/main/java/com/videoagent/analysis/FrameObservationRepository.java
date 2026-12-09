package com.videoagent.analysis;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FrameObservationRepository extends JpaRepository<FrameObservation, Long> {

    List<FrameObservation> findByAnalysisIdOrderById(Long analysisId);

    Optional<FrameObservation> findByAnalysisIdAndObsKey(Long analysisId, String obsKey);
}
