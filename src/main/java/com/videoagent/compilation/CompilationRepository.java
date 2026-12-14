package com.videoagent.compilation;

import com.videoagent.analysis.AnalysisStatus;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CompilationRepository extends JpaRepository<Compilation, Long> {

    List<Compilation> findTop20ByOrderByIdDesc();

    List<Compilation> findByStatus(AnalysisStatus status);
}
