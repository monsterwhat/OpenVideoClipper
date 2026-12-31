package com.openvideoclipper.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Server-side studio render job (native FFmpeg export) for one suggestion/clip. */
@Entity
@Table(name = "render_records")
public class RenderRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "job_id", nullable = false)
    private VideoJob job;

    private UUID suggestionId;

    /** QUEUED | RUNNING | COMPLETED | FAILED */
    @Column(nullable = false, length = 16)
    private String status = "QUEUED";

    @Column(length = 16)
    private String format = "mp4";

    @Column(length = 32)
    private String resolution = "1080p";

    @Column(length = 1000)
    private String outputPath;

    @Column(length = 1000)
    private String srtPath;

    @Column(length = 1000)
    private String coverPath;

    @Column(length = 2000)
    private String errorMessage;

    private Integer progress = 0;

    private Long fileSize;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    private Instant completedAt;

    @Column(updatable = false)
    private Instant startedAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public VideoJob getJob() { return job; }
    public void setJob(VideoJob job) { this.job = job; }

    public UUID getSuggestionId() { return suggestionId; }
    public void setSuggestionId(UUID suggestionId) { this.suggestionId = suggestionId; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getFormat() { return format; }
    public void setFormat(String format) { this.format = format; }

    public String getResolution() { return resolution; }
    public void setResolution(String resolution) { this.resolution = resolution; }

    public String getOutputPath() { return outputPath; }
    public void setOutputPath(String outputPath) { this.outputPath = outputPath; }

    public String getSrtPath() { return srtPath; }
    public void setSrtPath(String srtPath) { this.srtPath = srtPath; }

    public String getCoverPath() { return coverPath; }
    public void setCoverPath(String coverPath) { this.coverPath = coverPath; }

    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }

    public Integer getProgress() { return progress; }
    public void setProgress(Integer progress) { this.progress = progress; }

    public Long getFileSize() { return fileSize; }
    public void setFileSize(Long fileSize) { this.fileSize = fileSize; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
}
