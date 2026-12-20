package com.openvideoclipper.repository;

import com.openvideoclipper.entity.Clip;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class ClipRepository implements PanacheRepositoryBase<Clip, UUID> {

    public List<Clip> findByJobId(UUID jobId) {
        return find("SELECT c FROM Clip c JOIN FETCH c.suggestion WHERE c.job.id = ?1 ORDER BY c.createdAt", jobId)
            .list();
    }
}
