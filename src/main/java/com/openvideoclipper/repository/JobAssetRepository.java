package com.openvideoclipper.repository;

import com.openvideoclipper.entity.JobAsset;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class JobAssetRepository implements PanacheRepositoryBase<JobAsset, UUID> {
    public List<JobAsset> findByJobId(UUID jobId) {
        return list("job.id = ?1 ORDER BY createdAt", jobId);
    }
    public List<JobAsset> findByJobIdAndKind(UUID jobId, String kind) {
        return list("job.id = ?1 AND kind = ?2 ORDER BY createdAt", jobId, kind);
    }
    public void deleteByJobId(UUID jobId) {
        delete("job.id = ?1", jobId);
    }
}
