package com.openvideoclipper.service;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.entity.JobStatus;
import com.openvideoclipper.entity.TranscriptionChunk;
import com.openvideoclipper.entity.VideoJob;
import com.openvideoclipper.processing.JobExecutionManager;
import com.openvideoclipper.repository.TranscriptionChunkRepository;
import com.openvideoclipper.repository.VideoJobRepository;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Imports SRT/VTT subtitles directly into transcript chunks (skipping
 * transcription), leaving the job in TRANSCRIPTION_REVIEW for the normal
 * review -> analysis flow.
 */
@ApplicationScoped
public class SubtitleImportService {

    @Inject VideoJobRepository jobRepo;
    @Inject TranscriptionChunkRepository chunkRepo;
    @Inject JobExecutionManager executionManager;

    private final ObjectMapper mapper = new ObjectMapper();

    @Transactional
    public int importSubtitles(UUID jobId, String filename, InputStream data) throws IOException {
        VideoJob job = jobRepo.findById(jobId);
        if (job == null) throw new IllegalArgumentException("Job not found");
        String content = new String(data.readAllBytes(), StandardCharsets.UTF_8);
        List<SubtitleParser.Cue> cues = SubtitleParser.parse(content);
        if (cues.isEmpty()) {
            throw new IllegalArgumentException("No subtitle cues found in " + (filename == null ? "file" : filename));
        }
        info("[SubtitleImportService] Importing " + cues.size() + " cues for job " + jobId + " from " + filename);

        // Clear any existing chunks and replace
        chunkRepo.deleteByJobId(jobId);
        StringBuilder fullText = new StringBuilder();
        List<WordTimestamp> words = new ArrayList<>();
        double maxEnd = 0;
        int idx = 0;
        for (SubtitleParser.Cue cue : cues) {
            TranscriptionChunk chunk = new TranscriptionChunk();
            chunk.setJob(job);
            chunk.setChunkIndex(idx);
            chunk.setText(cue.text());
            chunk.setStartTime(cue.start());
            chunk.setEndTime(cue.end());
            chunkRepo.persist(chunk);

            String[] parts = cue.text().trim().split("\\s+");
            double dur = Math.max(0.05, cue.end() - cue.start());
            double per = parts.length > 0 ? dur / parts.length : 0;
            for (int i = 0; i < parts.length; i++) {
                words.add(new WordTimestamp(parts[i], cue.start() + i * per, cue.start() + (i + 1) * per));
            }
            if (fullText.length() > 0) fullText.append(' ');
            fullText.append(cue.text());
            maxEnd = Math.max(maxEnd, cue.end());
            idx++;
        }
        job.setTranscriptionText(fullText.toString());
        try {
            job.setWordTimestampsJson(mapper.writeValueAsString(words));
        } catch (Exception e) {
            error("[SubtitleImportService] Failed to serialize words for job " + jobId + ": " + e.getMessage(), e);
            job.setWordTimestampsJson(null);
        }
        if (job.getDurationSeconds() == null || job.getDurationSeconds() < maxEnd) {
            job.setDurationSeconds(maxEnd);
        }
        job.setStatus(JobStatus.TRANSCRIPTION_REVIEW);
        job.setErrorMessage(null);
        jobRepo.persist(job);
        executionManager.clearProgress(jobId);
        return cues.size();
    }

    /** Convenience for upload flow: imports and leaves job at TRANSCRIPTION_REVIEW. */
    public int importSubtitlesFromText(UUID jobId, String filename, String content) {
        try {
            return importSubtitles(jobId, filename, new java.io.ByteArrayInputStream(
                content.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            warn("[SubtitleImportService] Import failed: " + e.getMessage());
            throw new RuntimeException("Subtitle import failed", e);
        }
    }
}
