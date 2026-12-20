package com.openvideoclipper.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * A timestamped analysis signal attached to a job (scene, vision, audio or speaker).
 * Stored generically so the timeline, scoring and moment explorer can consume all
 * analysis providers through one query path.
 */
@Entity
@Table(name = "analysis_events")
public class AnalysisEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "job_id", nullable = false)
    private VideoJob job;

    @Column(nullable = false, length = 64)
    private String type;

    @Column(nullable = false)
    private Double startTimeSeconds;

    @Column(nullable = false)
    private Double endTimeSeconds;

    @Column(nullable = false, length = 255)
    private String label;

    private Double confidence;

    @Column(columnDefinition = "TEXT")
    private String metadataJson;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public VideoJob getJob() { return job; }
    public void setJob(VideoJob job) { this.job = job; }

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }

    public Double getStartTimeSeconds() { return startTimeSeconds; }
    public void setStartTimeSeconds(Double startTimeSeconds) { this.startTimeSeconds = startTimeSeconds; }

    public Double getEndTimeSeconds() { return endTimeSeconds; }
    public void setEndTimeSeconds(Double endTimeSeconds) { this.endTimeSeconds = endTimeSeconds; }

    public String getLabel() { return label; }
    public void setLabel(String label) { this.label = label; }

    public Double getConfidence() { return confidence; }
    public void setConfidence(Double confidence) { this.confidence = confidence; }

    public String getMetadataJson() { return metadataJson; }
    public void setMetadataJson(String metadataJson) { this.metadataJson = metadataJson; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
