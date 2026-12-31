package com.openvideoclipper.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Saved brand kit (logo watermark, CTA text and style defaults) shared across jobs. */
@Entity
@Table(name = "brand_kits")
public class BrandKit {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 120)
    private String name;

    /** Asset id (JobAsset or global brand logo stored under storage/brands) for the logo image. */
    @Column(length = 64)
    private String logoAssetId;

    /** JSON with style defaults + logoPos, logoSize, logoOp, cta, ctaOn, etc. */
    @Column(columnDefinition = "TEXT")
    private String configJson;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    private Instant updatedAt = Instant.now();

    @PreUpdate
    void onUpdate() { this.updatedAt = Instant.now(); }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getLogoAssetId() { return logoAssetId; }
    public void setLogoAssetId(String logoAssetId) { this.logoAssetId = logoAssetId; }

    public String getConfigJson() { return configJson; }
    public void setConfigJson(String configJson) { this.configJson = configJson; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
