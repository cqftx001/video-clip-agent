package com.videoagent.library;

import com.videoagent.analysis.AnalysisStatus;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LibraryIndexRepository extends JpaRepository<LibraryIndex, Long> {

    List<LibraryIndex> findByStatus(AnalysisStatus status);

    List<LibraryIndex> findAllByOrderByVideoIdDesc();
}
