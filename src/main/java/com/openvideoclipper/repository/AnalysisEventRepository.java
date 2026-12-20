package com.openvideoclipper.repository;

import com.openvideoclipper.entity.AnalysisEvent;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class AnalysisEventRepository implements PanacheRepositoryBase<AnalysisEvent, UUID> {

    public List<AnalysisEvent> findByJobIdOrderByStart(UUID jobId) {
        return list("job.id = ?1 ORDER BY startTimeSeconds, endTimeSeconds", jobId);
    }

    public List<AnalysisEvent> findByJobIdAndTypeOrderByStart(UUID jobId, String type) {
        return list("job.id = ?1 AND type = ?2 ORDER BY startTimeSeconds, endTimeSeconds", jobId, type);
    }

    public void deleteByJobId(UUID jobId) {
        delete("job.id = ?1", jobId);
    }
}
