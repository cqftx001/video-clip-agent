package com.videoagent.video;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VideoAssetRepository extends JpaRepository<VideoAsset, Long> {

    List<VideoAsset> findAllByOrderByIdDesc();

    List<VideoAsset> findByStatusIn(List<VideoStatus> statuses);
}
