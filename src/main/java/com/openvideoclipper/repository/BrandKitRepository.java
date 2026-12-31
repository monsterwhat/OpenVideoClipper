package com.openvideoclipper.repository;

import com.openvideoclipper.entity.BrandKit;
import io.quarkus.hibernate.orm.panache.PanacheRepositoryBase;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class BrandKitRepository implements PanacheRepositoryBase<BrandKit, UUID> {
    public List<BrandKit> findAllOrdered() {
        return list("ORDER BY updatedAt DESC, name");
    }
    public BrandKit findByName(String name) {
        return find("name", name).firstResult();
    }
}
