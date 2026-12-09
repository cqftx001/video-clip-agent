package com.videoagent.analysis;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ClaimRepository extends JpaRepository<Claim, Long> {

    List<Claim> findByAnalysisIdOrderBySeq(Long analysisId);
}
