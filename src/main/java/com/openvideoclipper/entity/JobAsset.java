package com.openvideoclipper.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Uploaded per-job asset (music, b-roll, logo, sfx) stored under the job project directory. */
@Entity
@Table(name = "job_assets")
public class JobAsset {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "job_id", nullable = false)
    private VideoJob job;

    /** music | broll | logo | sfx */
    @Column(nullable = false, length = 24)
    private String kind;

    @Column(nullable = false, length = 255)
    private String filename;

    @Column(nullable = false, length = 1000)
    private String storedPath;

    @Column(length = 128)
    private String mime;

    private Long size;

    private Double durationSeconds;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public VideoJob getJob() { return job; }
    public void setJob(VideoJob job) { this.job = job; }

    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }

    public String getFilename() { return filename; }
    public void setFilename(String filename) { this.filename = filename; }

    public String getStoredPath() { return storedPath; }
    public void setStoredPath(String storedPath) { this.storedPath = storedPath; }

    public String getMime() { return mime; }
    public void setMime(String mime) { this.mime = mime; }

    public Long getSize() { return size; }
    public void setSize(Long size) { this.size = size; }

    public Double getDurationSeconds() { return durationSeconds; }
    public void setDurationSeconds(Double durationSeconds) { this.durationSeconds = durationSeconds; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
