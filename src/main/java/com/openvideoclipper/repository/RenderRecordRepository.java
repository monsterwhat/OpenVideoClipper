package com.openvideoclipper.repository;

import com.openvideoclipper.entity.RenderRecord;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class RenderRecordRepository implements PanacheRepositoryBase<RenderRecord, UUID> {
    public List<RenderRecord> findByJobId(UUID jobId) {
        return list("job.id = ?1 ORDER BY createdAt DESC", jobId);
    }
    public List<RenderRecord> findBySuggestionId(UUID suggestionId) {
        return list("suggestionId = ?1 ORDER BY createdAt DESC", suggestionId);
    }
    public void deleteByJobId(UUID jobId) {
        delete("job.id = ?1", jobId);
    }
}
