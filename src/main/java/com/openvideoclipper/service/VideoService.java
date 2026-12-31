package com.openvideoclipper.service;

import com.openvideoclipper.config.OvcConfig;
import com.openvideoclipper.entity.*;
import com.openvideoclipper.processing.JobExecutionManager;
import com.openvideoclipper.processing.LLMProvider;
import com.openvideoclipper.processing.LLMProviderFactory;
import com.openvideoclipper.processing.TranscriptionProviderFactory;
import com.openvideoclipper.repository.AnalysisEventRepository;
import com.openvideoclipper.repository.ClipSuggestionRepository;
import com.openvideoclipper.repository.RenderRecordRepository;
import com.openvideoclipper.repository.SceneBoundaryRepository;
import com.openvideoclipper.repository.TranscriptionChunkRepository;
import com.openvideoclipper.repository.VideoJobRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.service.analysis.AnalysisProvider;
import com.openvideoclipper.service.analysis.AnalysisService;
import com.openvideoclipper.service.analysis.VisionAnalysisProvider;
import com.openvideoclipper.service.transcription.FasterWhisperTranscriptionProvider;
import com.openvideoclipper.service.transcription.ParakeetTranscriptionProvider;
import com.openvideoclipper.service.transcription.TranscriptionProvider;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;
import static com.openvideoclipper.utils.LogUtil.error;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import io.quarkus.arc.Arc;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.transaction.TransactionSynchronizationRegistry;
import jakarta.transaction.UserTransaction;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

@ApplicationScoped
public class VideoService {

    @Inject
    VideoJobRepository jobRepo;

    @Inject
    ClipSuggestionRepository suggestionRepo;

    @Inject
    TranscriptionChunkRepository chunkRepo;

    @Inject
    SceneBoundaryRepository sceneRepo;

    @Inject
    AnalysisEventRepository analysisEventRepo;

    @Inject
    RenderRecordRepository renderRecordRepo;

    @Inject
    StudioService studioService;

    @Inject
    MomentScoringService momentScoringService;

    @Inject
    TransactionSynchronizationRegistry txSync;

    @Inject
    JobExecutionManager executionManager;

    @Inject
    TranscriptionProviderFactory transcriptionFactory;

    @Inject
    LLMProviderFactory llmFactory;

    @Inject
    AnalysisService analysisService;

    @Inject
    VisionAnalysisProvider visionProvider;

    @Inject
    VideoClippingService clippingService;

    @Inject
    TranscriptionChunkBatchService chunkBatchService;

    @Inject
    OvcConfig config;

    @Inject
    UserTransaction transaction;

    private final ObjectMapper mapper = new ObjectMapper();

    void resetStuckJobs(@Observes StartupEvent ev) {
        boolean ownTx = false;
        try {
            if (transaction.getStatus() == jakarta.transaction.Status.STATUS_NO_TRANSACTION) {
                transaction.begin();
                ownTx = true;
            }
            List<VideoJob> stuck = jobRepo.findByStatusIn(List.of(
                JobStatus.TRANSCRIBING, JobStatus.ANALYZING, JobStatus.CLIPPING
            ));
            info("[VideoService] Startup: resetting " + stuck.size() + " stuck jobs");
            for (VideoJob job : stuck) {
                info("[VideoService]   -> " + job.getId() + " (" + job.getOriginalFilename() + ") was " + job.getStatus() + " -> FAILED");
                job.setStatus(JobStatus.FAILED);
                job.setErrorMessage("Processing interrupted by application restart");
            }
            if (ownTx) {
                transaction.commit();
                info("[VideoService] Startup: reset complete, tx committed");
            }
        } catch (Exception e) {
            try { if (ownTx) transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] Startup: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[VideoService] Startup: failed to reset stuck jobs: " + e.getMessage(), e);
        }
    }

    public VideoJob uploadVideo(String filename, InputStream data, long size) {
        info("[VideoService] uploadVideo: filename=" + filename + ", size=" + size);
        try {
            UUID jobId;
            transaction.begin();
            VideoJob job = new VideoJob();
            job.setOriginalFilename(filename);
            job.setStatus(JobStatus.UPLOADED);
            job.setFilePath("");
            jobRepo.persist(job);
            transaction.commit();
            jobId = job.getId();
            info("[VideoService] uploadVideo: job created, id=" + jobId);

            Path targetPath = config.getProjectVideoPath(jobId).resolve(filename);
            Files.copy(data, targetPath, StandardCopyOption.REPLACE_EXISTING);
            info("[VideoService] uploadVideo: file copied to " + targetPath);

            // Set file path immediately; duration is extracted async in continueProcessingImpl
            transaction.begin();
            VideoJob updated = jobRepo.findById(jobId);
            updated.setFilePath(targetPath.toAbsolutePath().toString());
            jobRepo.persist(updated);
            transaction.commit();
            info("[VideoService] uploadVideo: complete for job " + jobId);
            return updated;
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] uploadVideo: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[VideoService] uploadVideo: failed - " + e.getMessage(), e);
            throw new RuntimeException("Upload failed: " + e.getMessage(), e);
        }
    }

    public VideoJob createJobFromLocalFile(String filePath) {
        info("[VideoService] createJobFromLocalFile: filePath=" + filePath);
        VideoJob job = new VideoJob();
        Path videoPath = Path.of(filePath).toAbsolutePath().normalize();
        job.setOriginalFilename(videoPath.getFileName().toString());
        job.setStatus(JobStatus.UPLOADED);
        job.setFilePath(videoPath.toString());
        try {
            double duration = clippingService.getVideoDuration(videoPath);
            info("[VideoService] createJobFromLocalFile: duration=" + duration + "s");
            transaction.begin();
            job.setDurationSeconds(duration);
            jobRepo.persist(job);
            transaction.commit();
            info("[VideoService] createJobFromLocalFile: job created, id=" + job.getId());
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] createJobFromLocalFile: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[VideoService] createJobFromLocalFile: failed - " + e.getMessage(), e);
            job.setStatus(JobStatus.FAILED);
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            job.setErrorMessage("Failed to read video duration: " + message);
            try {
                transaction.begin();
                jobRepo.persist(job);
                transaction.commit();
            } catch (Exception persistErr) {
                try { transaction.rollback(); } catch (Exception rollbackErr) {
                    error("[VideoService] createJobFromLocalFile: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
                }
                error("[VideoService] createJobFromLocalFile: could not persist failed job: " + persistErr.getMessage(), persistErr);
                throw new RuntimeException("Failed to create job from local file: " + message, persistErr);
            }
        }
        return job;
    }

    public void processVideo(UUID jobId) {
        info("[VideoService] processVideo: submitting job " + jobId + " to executor");
        executionManager.trySubmit(jobId, () -> continueProcessingImpl(jobId));
    }

    public void deleteJob(UUID jobId) {
        info("[VideoService] deleteJob: deleting job " + jobId);
        executionManager.cancelActive(jobId);
        try {
            transaction.begin();
            VideoJob job = jobRepo.findById(jobId);
            if (job == null) { transaction.rollback(); info("[VideoService] deleteJob: job not found"); return; }
            sceneRepo.deleteByJobId(jobId);
            analysisEventRepo.deleteByJobId(jobId);
            renderRecordRepo.deleteByJobId(jobId);
            jobRepo.delete(job);
            transaction.commit();
            info("[VideoService] deleteJob: DB record deleted");
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] deleteJob: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[VideoService] deleteJob: DB delete failed - " + e.getMessage(), e);
            throw new RuntimeException("Failed to delete job: " + e.getMessage(), e);
        }
        try {
            Path projectDir = config.getStoragePath().resolve(jobId.toString());
            if (Files.exists(projectDir)) {
                try (Stream<Path> walk = Files.walk(projectDir)) {
                    walk.sorted(Comparator.reverseOrder())
                        .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
                }
                info("[VideoService] deleteJob: project directory deleted");
            } else {
                info("[VideoService] deleteJob: project directory not found on disk");
            }
        } catch (IOException e) {
            warn("[VideoService] deleteJob: failed to delete project directory - " + e.getMessage());
        }
    }

    public void retryJob(UUID jobId) {
        info("[VideoService] retryJob: resetting job " + jobId + " for retry");
        try {
            transaction.begin();
            VideoJob job = jobRepo.findById(jobId);
            if (job == null) { transaction.rollback(); throw new IllegalArgumentException("Job not found"); }

            Path videoPath = Path.of(job.getFilePath());
            if (!Files.exists(videoPath)) {
                transaction.rollback();
                info("[VideoService] retryJob: video file not found at " + job.getFilePath());
                throw new IllegalStateException("Video file not found at: " + job.getFilePath());
            }

            job.setStatus(JobStatus.UPLOADED);
            job.setErrorMessage(null);
            jobRepo.persist(job);
            transaction.commit();
            info("[VideoService] retryJob: job reset to UPLOADED");
        } catch (IllegalStateException e) {
            try { transaction.rollback(); } catch (Exception ignored) {}
            throw e;
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception ignored) {}
            info("[VideoService] retryJob: reset failed - " + e.getMessage());
            throw new RuntimeException("Failed to reset job for retry", e);
        }

        executionManager.cancelActive(jobId);
        info("[VideoService] retryJob: submitting continueProcessing for job " + jobId);
        executionManager.trySubmit(jobId, () -> continueProcessingImpl(jobId));
    }

    private void continueProcessingImpl(UUID jobId) {
        info("[VideoService] continueProcessingImpl: starting for job " + jobId);
        // Activate request context for background thread to use Panache/UserTransaction
        var ctx = Arc.container().requestContext().activate();
        try {
            transaction.begin();
            VideoJob job = jobRepo.findById(jobId);
            if (job == null) { transaction.rollback(); throw new IllegalArgumentException("Job not found"); }
            info("[VideoService] continueProcessingImpl: current status=" + job.getStatus() + ", audio=" + (job.getAudioFilePath() != null ? "exists" : "null") + ", transcription=" + (job.getTranscriptionText() != null ? job.getTranscriptionText().length() + " chars" : "null") + ", suggestions=" + (job.getSuggestions() != null ? job.getSuggestions().size() : "null"));

            // Extract duration if deferred from upload (file copied, async processing starts it now)
            if (job.getDurationSeconds() == null || job.getDurationSeconds() <= 0) {
                Path vp = Path.of(job.getFilePath());
                if (Files.exists(vp)) {
                    try {
                        double dur = clippingService.getVideoDuration(vp);
                        job.setDurationSeconds(dur);
                        jobRepo.persist(job);
                        transaction.commit();
                        info("[VideoService] continueProcessingImpl: extracted duration=" + dur + "s");
                        // Re-fetch so entity is managed in the new transaction
                        transaction.begin();
                        job = jobRepo.findById(jobId);
                    } catch (Exception ed) {
                        info("[VideoService] continueProcessingImpl: duration extract failed: " + ed.getMessage());
                    }
                }
            }

            boolean hasProvidedTranscript = job.getTranscriptionText() != null && !job.getTranscriptionText().isBlank()
                && job.getWordTimestampsJson() != null && !job.getWordTimestampsJson().isBlank();
            if (hasProvidedTranscript) {
                transaction.commit();
                info("[VideoService] continueProcessingImpl: transcription already provided (e.g. subtitle import), skipping audio extraction/transcription");
            } else if (job.getAudioFilePath() == null || !Files.exists(Path.of(job.getAudioFilePath()))) {
                    info("[VideoService] continueProcessingImpl: audio missing, extracting + transcribing from scratch");
                    job.setStatus(JobStatus.TRANSCRIBING);
                    job.setErrorMessage(null);
                    jobRepo.persist(job);
                    transaction.commit();

                    Path videoPath = Path.of(job.getFilePath());
                    info("[VideoService] continueProcessingImpl: extracting audio...");
                    executionManager.setPhase(jobId, "extracting_audio");
                    executionManager.updateProgress(jobId, 0);
                    double extractDuration = job.getDurationSeconds() != null ? job.getDurationSeconds() : 0;
                    Path audioPath = clippingService.extractAudio(
                        jobId,
                        videoPath,
                        config.getProjectTranscriptionPath(jobId),
                        extractDuration,
                        pct -> {
                            executionManager.updateProgress(jobId, pct);
                            info("[VideoService] audio extraction progress: " + pct + "%");
                        }
                    );
                    info("[VideoService] continueProcessingImpl: audio extracted to " + audioPath);

                    transaction.begin();
                    VideoJob j2 = jobRepo.findById(jobId);
                    j2.setAudioFilePath(audioPath.toAbsolutePath().toString());
                    jobRepo.persist(j2);
                    transaction.commit();
                    info("[VideoService] continueProcessingImpl: audio path saved");

                    executionManager.setPhase(jobId, "transcribing");
                    executionManager.updateProgress(jobId, 0);
                    TranscriptionProvider.TranscriptionResult transcription = runStreamingTranscription(jobId, audioPath, 0);
                    chunkBatchService.flush();
                    info("[VideoService] continueProcessingImpl: transcription complete (" + (transcription.fullText() != null ? transcription.fullText().length() : 0) + " chars)");

                    transaction.begin();
                    VideoJob j3 = jobRepo.findById(jobId);
                    j3.setTranscriptionText(transcription.fullText());
                    j3.setWordTimestampsJson(mapper.writeValueAsString(transcription.words()));
                    j3.setDurationSeconds(transcription.durationSeconds());
                    j3.setStatus(JobStatus.TRANSCRIPTION_REVIEW);
                    jobRepo.persist(j3);
                    transaction.commit();
                    executionManager.clearProgress(jobId);
                    info("[VideoService] continueProcessingImpl: transcription saved, status=TRANSCRIPTION_REVIEW for job " + jobId);
                } else {
                    transaction.commit();
                    info("[VideoService] continueProcessingImpl: audio exists at " + job.getAudioFilePath());
                    if (job.getTranscriptionText() == null || job.getTranscriptionText().isBlank()) {
                        info("[VideoService] continueProcessingImpl: transcription missing, transcribing...");
                    transaction.begin();
                    VideoJob j2 = jobRepo.findById(jobId);
                    j2.setStatus(JobStatus.TRANSCRIBING);
                    j2.setErrorMessage(null);
                    jobRepo.persist(j2);
                    transaction.commit();

                    executionManager.setPhase(jobId, "transcribing");
                    executionManager.updateProgress(jobId, 0);
                    Path audioPath = Path.of(job.getAudioFilePath());
                    
                    // Check for existing chunks to resume
                    List<TranscriptionChunk> existingChunks = chunkRepo.findByJobIdOrderByChunkIndex(jobId);
                    int startChunk = existingChunks.isEmpty() ? 0 :
                        existingChunks.stream().mapToInt(TranscriptionChunk::getChunkIndex).max().orElse(-1) + 1;
                    info("[VideoService] continueProcessingImpl: resuming from chunk " + startChunk + " (found " + existingChunks.size() + " existing chunks, max index: " + (existingChunks.isEmpty() ? -1 : existingChunks.stream().mapToInt(TranscriptionChunk::getChunkIndex).max().orElse(-1)) + ")");
                    
                    TranscriptionProvider.TranscriptionResult transcription = runStreamingTranscription(jobId, audioPath, startChunk);
                    chunkBatchService.flush();
                    info("[VideoService] continueProcessingImpl: transcription complete (" + (transcription.fullText() != null ? transcription.fullText().length() : 0) + " chars)");

                    transaction.begin();
                    VideoJob j3 = jobRepo.findById(jobId);
                    j3.setTranscriptionText(transcription.fullText());
                    j3.setWordTimestampsJson(mapper.writeValueAsString(transcription.words()));
                    j3.setDurationSeconds(transcription.durationSeconds());
                    j3.setStatus(JobStatus.TRANSCRIPTION_REVIEW);
                    jobRepo.persist(j3);
                    transaction.commit();
                    executionManager.clearProgress(jobId);
                    info("[VideoService] continueProcessingImpl: transcription saved, status=TRANSCRIPTION_REVIEW for job " + jobId);
                } else {
                    info("[VideoService] continueProcessingImpl: transcription already exists, skipping");
                }
            }

            // Start a new transaction for the read (previous one was committed)
            // Keep it open through the lazy suggestions load to avoid LazyInitializationException
            transaction.begin();
            VideoJob refreshed = jobRepo.findById(jobId);

            String transcriptionText = refreshed.getTranscriptionText();
            String wordTimestampsJson = refreshed.getWordTimestampsJson();
            Double durationSeconds = refreshed.getDurationSeconds();
            // Force-load lazy collections while the session is active
            int suggestionCount = refreshed.getSuggestions() != null ? refreshed.getSuggestions().size() : 0;
            boolean hasSuggestions = suggestionCount > 0;
            String analysisPrompt = refreshed.getAnalysisPrompt();
            String analysisOptionsJson = refreshed.getAnalysisOptionsJson();
            JobStatus statusBeforeAnalysis = refreshed.getStatus();
            String videoFilePath = refreshed.getFilePath();
            String audioFilePath = refreshed.getAudioFilePath();
            List<LLMProvider.Suggestion> lockedClips = new ArrayList<>();
            if (refreshed.getSuggestions() != null) {
                for (var cs : refreshed.getSuggestions()) {
                    if (Boolean.TRUE.equals(cs.getIsLocked())) {
                        lockedClips.add(new LLMProvider.Suggestion(
                            cs.getStartTimeSeconds(), cs.getEndTimeSeconds(),
                            cs.getTitle(), cs.getReason(), cs.getConfidenceScore()));
                    }
                }
            }

            // All reads done — close the read transaction
            transaction.commit();
            info("[VideoService] continueProcessingImpl: after transcription step - transcriptionText=" + (transcriptionText != null ? transcriptionText.length() + " chars" : "null") + ", suggestions=" + suggestionCount);

            if (transcriptionText != null && !transcriptionText.isBlank()) {
                // Always run LLM if status is ANALYZING (re-analysis requested),
                // even if locked suggestions exist from a previous run.
                if (!hasSuggestions || statusBeforeAnalysis == JobStatus.ANALYZING) {
                    info("[VideoService] continueProcessingImpl: running analysis pipeline...");
                    List<TranscriptionProvider.WordTimestamp> words = List.of();
                    if (wordTimestampsJson != null && !wordTimestampsJson.isBlank()) {
                        words = mapper.readValue(wordTimestampsJson,
                            mapper.getTypeFactory().constructCollectionType(List.class, TranscriptionProvider.WordTimestamp.class));
                    }
                    if (words.isEmpty()) {
                        words = buildWordsFromChunks(jobId);
                    }
                    if (words.isEmpty()) {
                        words = approximateWords(transcriptionText, durationSeconds != null ? durationSeconds : 0);
                    }
                    TranscriptionProvider.TranscriptionResult transcription =
                        new TranscriptionProvider.TranscriptionResult(transcriptionText, words,
                            durationSeconds != null ? durationSeconds : 0);

                    String effectivePrompt = analysisPrompt;
                    if (effectivePrompt == null || effectivePrompt.isBlank()) {
                        String defaultPrompt = config.getAnalysisPrompt();
                        if (defaultPrompt != null && !defaultPrompt.isBlank()) {
                            effectivePrompt = defaultPrompt;
                        }
                    }
                    LLMProvider.AnalysisOptions analysisOptions = parseAnalysisOptions(
                        analysisOptionsJson, effectivePrompt, durationSeconds);

                    // Update database status so progress steps render correctly
                    // (audio extraction and transcription were skipped since they already exist)
                    transaction.begin();
                    VideoJob statusJob = jobRepo.findById(jobId);
                    statusJob.setStatus(JobStatus.ANALYZING);
                    jobRepo.persist(statusJob);
                    transaction.commit();

                    executionManager.setPhase(jobId, "analyzing");
                    executionManager.updateProgress(jobId, 0);
                    initAnalysisSteps(jobId);

                    // Non-fatal: on any failure suggestions simply proceed unsnapped
                    runSceneDetection(jobId, videoFilePath);
                    runSpeakerDiarization(jobId, videoFilePath, audioFilePath);
                    List<AnalysisEvent> audioEvents = runAudioEventAnalysis(jobId, videoFilePath, audioFilePath);
                    List<LLMProvider.AudioEventInfo> llmAudioEvents = new ArrayList<>();
                    for (AnalysisEvent ae : audioEvents) {
                        llmAudioEvents.add(new LLMProvider.AudioEventInfo(
                            ae.getStartTimeSeconds() != null ? ae.getStartTimeSeconds() : 0,
                            ae.getEndTimeSeconds() != null ? ae.getEndTimeSeconds() : 0,
                            ae.getLabel() != null ? ae.getLabel() : "Audio event",
                            ae.getConfidence() != null ? ae.getConfidence() : 0.5));
                    }

                    info("[VideoService] continueProcessingImpl: calling LLM for highlights...");
                    executionManager.updateAnalysisStep(jobId, "llm", "LLM highlight extraction",
                        "running", 0, "Preparing transcript");
                    LLMProvider provider = llmFactory.getProvider();
                    provider.setJobContext(jobId);
                    List<LLMProvider.Suggestion> highlights = List.of();
                    try {
                        if (effectivePrompt != null) {
                            info("[VideoService] continueProcessingImpl: with prompt=" + effectivePrompt);
                            if (!lockedClips.isEmpty()) {
                                highlights = provider.extractHighlights(transcription, effectivePrompt, lockedClips, llmAudioEvents, analysisOptions);
                            } else {
                                highlights = provider.extractHighlights(transcription, effectivePrompt, List.of(), llmAudioEvents, analysisOptions);
                            }
                        } else {
                            highlights = provider.extractHighlights(transcription, null, List.of(), llmAudioEvents, analysisOptions);
                        }
                    } catch (Exception llmErr) {
                        error("[VideoService] continueProcessingImpl: LLM analysis failed, falling back to local scorer - "
                            + llmErr.getMessage(), llmErr);
                        highlights = List.of();
                    } finally {
                        provider.clearJobContext();
                    }
                    if (highlights == null || highlights.isEmpty()) {
                        info("[VideoService] continueProcessingImpl: LLM returned no suggestions, using offline local scorer fallback");
                        double dur = durationSeconds != null ? durationSeconds : 0;
                        double lo = analysisOptions.minLen() > 0 ? analysisOptions.minLen() : 15;
                        double hi = analysisOptions.maxLen() > lo ? analysisOptions.maxLen() : 90;
                        int wanted = analysisOptions.count() > 0 ? analysisOptions.count() : config.getAnalysisMaxSuggestions();
                        highlights = LocalClipScorer.localSuggestions(words, dur, lo, hi, wanted, analysisOptions.avoidRanges());
                    }
                    info("[VideoService] continueProcessingImpl: LLM returned " + highlights.size() + " suggestions");
                    executionManager.updateAnalysisStep(jobId, "llm", "LLM highlight extraction",
                        "completed", 100, highlights.size() + " candidate" + (highlights.size() == 1 ? "" : "s"));
                    executionManager.updateProgress(jobId, 60);

                    List<AnalysisEvent> visionAnalysisEvents = new ArrayList<>();
                    if (config.isVisionEnabled()) {
                        executionManager.updateAnalysisStep(jobId, "vision", "Vision analysis",
                            "running", 0, "Starting vision analysis");
                        List<AnalysisProvider.AnalysisEvent> visionEvents = new ArrayList<>();
                        visionProvider.setJobContext(jobId);
                        try {
                            List<AnalysisProvider.AnalysisResult> visionResults = analysisService.runAll(
                                Path.of(videoFilePath), null, List.of("vision"));
                            for (AnalysisProvider.AnalysisResult r : visionResults) {
                                if (r != null && "vision".equals(r.type())) visionEvents.addAll(r.events());
                            }
                            info("[VideoService] continueProcessingImpl: vision returned " + visionEvents.size() + " events");
                            if (!visionEvents.isEmpty() && config.isVisionRefineEnabled()) {
                                visionEvents = visionProvider.refineEvents(visionEvents, durationSeconds);
                                info("[VideoService] continueProcessingImpl: vision refine kept " + visionEvents.size() + " events");
                            }
                            executionManager.updateAnalysisStep(jobId, "vision", "Vision analysis",
                                "completed", 100, visionEvents.size() + " visual event" + (visionEvents.size() == 1 ? "" : "s"));
                        } catch (Exception e) {
                            error("[VideoService] continueProcessingImpl: vision analysis failed, continuing with LLM suggestions only - " + e.getMessage(), e);
                            visionEvents = List.of();
                            executionManager.updateAnalysisStep(jobId, "vision", "Vision analysis",
                                "failed", 0, "Vision analysis failed (check logs)");
                        } finally {
                            visionProvider.clearJobContext();
                        }
                        for (AnalysisProvider.AnalysisEvent ev : visionEvents) {
                            AnalysisEvent ae = new AnalysisEvent();
                            ae.setType("vision");
                            ae.setStartTimeSeconds(ev.start());
                            ae.setEndTimeSeconds(ev.end());
                            ae.setLabel(ev.label());
                            ae.setConfidence(ev.confidence());
                            String reason = "Visual moment detected by vision analysis";
                            if (ev.metadata() != null && ev.metadata().get("reason") instanceof String rs && !rs.isBlank()) {
                                reason = rs;
                            }
                            try {
                                Map<String, Object> meta = new LinkedHashMap<>();
                                meta.put("reason", reason);
                                if (ev.metadata() != null) meta.putAll(ev.metadata());
                                ae.setMetadataJson(mapper.writeValueAsString(meta));
                            } catch (Exception e) {
                                warn("[VideoService] Failed to serialize vision event metadata: " + e.getMessage());
                            }
                            visionAnalysisEvents.add(ae);
                        }
                        if (!visionEvents.isEmpty()) {
                            // ensure mutable
                            highlights = new ArrayList<>(highlights);
                            for (AnalysisProvider.AnalysisEvent ev : visionEvents) {
                                String reason = "Visual moment detected by vision analysis";
                                if (ev.metadata() != null && ev.metadata().get("reason") instanceof String rs && !rs.isBlank()) {
                                    reason = rs;
                                }
                                boolean overlaps = highlights.stream().anyMatch(h ->
                                    iou(h.start(), h.end(), ev.start(), ev.end()) >= 0.5);
                                if (!overlaps) {
                                    highlights.add(new LLMProvider.Suggestion(
                                        ev.start(), ev.end(), ev.label(), reason, ev.confidence()));
                                }
                            }
                            info("[VideoService] continueProcessingImpl: total suggestions after vision merge = " + highlights.size());
                        }
                    } else {
                        executionManager.updateAnalysisStep(jobId, "vision", "Vision analysis",
                            "skipped", 0, "Disabled in settings");
                    }

                    executionManager.updateAnalysisStep(jobId, "scoring", "Moment scoring",
                        "running", 10, "Combining confidence, transcript and event signals");
                    executionManager.setPhase(jobId, "scoring");
                    executionManager.updateProgress(jobId, 90);
                    transaction.begin();
                    VideoJob j4 = jobRepo.findById(jobId);
                    List<SceneBoundary> scenes = sceneRepo.findByJobIdOrderBySceneIndex(jobId);
                    List<AnalysisEvent> allEvents = new ArrayList<>(analysisEventRepo.findByJobIdOrderByStart(jobId));
                    for (AnalysisEvent ae : visionAnalysisEvents) {
                        ae.setJob(j4);
                        analysisEventRepo.persist(ae);
                        allEvents.add(ae);
                    }
                    for (LLMProvider.Suggestion s : highlights) {
                        ClipSuggestion cs = new ClipSuggestion();
                        cs.setJob(j4);
                        cs.setStartTimeSeconds(s.start());
                        cs.setEndTimeSeconds(s.end());
                        cs.setTitle(s.title());
                        cs.setReason(s.reason());
                        cs.setConfidenceScore(s.confidence());
                        cs.setIsSelected(false);
                        snapSuggestionToScenes(cs, scenes);
                        MomentScoringService.MomentScore score = momentScoringService.score(
                            cs, words, scenes, allEvents, effectivePrompt);
                        cs.setMomentScore(score.score());
                        cs.setScoreBreakdown(momentScoringService.serializeBreakdown(score.contributions()));
                        cs.setAiMeta(buildAiMeta(s, words));
                        suggestionRepo.persist(cs);
                        j4.getSuggestions().add(cs);
                    }
                    j4.setStatus(JobStatus.SUGGESTIONS_READY);
                    jobRepo.persist(j4);
                    transaction.commit();
                    executionManager.updateAnalysisStep(jobId, "scoring", "Moment scoring",
                        "completed", 100, "Scored " + highlights.size() + " highlight" + (highlights.size() == 1 ? "" : "s"));
                    info("[VideoService] continueProcessingImpl: suggestions saved, status=SUGGESTIONS_READY for job " + jobId);
                } else {
                    info("[VideoService] continueProcessingImpl: suggestions already exist (" + suggestionCount + "), setting SUGGESTIONS_READY");
                    transaction.begin();
                    VideoJob j5 = jobRepo.findById(jobId);
                    j5.setStatus(JobStatus.SUGGESTIONS_READY);
                    jobRepo.persist(j5);
                    transaction.commit();
                    info("[VideoService] continueProcessingImpl: status set to SUGGESTIONS_READY");
                }
            } else {
                info("[VideoService] continueProcessingImpl: no transcription text available, skipping suggestions");
            }
        } catch (Exception e) {
            error("[VideoService] continueProcessingImpl: failed - " + e.getMessage(), e);
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] continueProcessingImpl: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            markRunningAnalysisStepsFailed(jobId, "Analysis failed");
            try {
                transaction.begin();
                VideoJob job = jobRepo.findById(jobId);
                if (job != null) {
                    job.setStatus(JobStatus.FAILED);
                    StringBuilder errMsg = new StringBuilder();
                    Throwable cause = e;
                    while (cause != null) {
                        if (errMsg.length() > 0) errMsg.append(" | caused by: ");
                        errMsg.append(cause.getClass().getSimpleName()).append(": ").append(cause.getMessage());
                        cause = cause.getCause();
                    }
                    job.setErrorMessage(errMsg.toString());
                    jobRepo.persist(job);
                }
                transaction.commit();
                info("[VideoService] continueProcessingImpl: job set to FAILED");
            } catch (Exception ex) {
                try { transaction.rollback(); } catch (Exception rollbackErr) {
                    error("[VideoService] continueProcessingImpl: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
                }
                error("[VideoService] continueProcessingImpl: error marking job as FAILED - " + ex.getMessage(), ex);
            }
        }
    }

    /** Builds the persisted aiMeta JSON for a suggestion: LLM rubric fields + local scorer + auto-style fallback. */
    private String buildAiMeta(LLMProvider.Suggestion s, List<TranscriptionProvider.WordTimestamp> words) {
        Map<String, Object> meta = new LinkedHashMap<>();
        if (s.meta() != null) meta.putAll(s.meta());
        double start = s.start();
        double end = s.end();
        List<String> clipWords = new ArrayList<>();
        if (words != null) {
            for (TranscriptionProvider.WordTimestamp w : words) {
                double mid = (w.start() + w.end()) / 2.0;
                if (mid >= start && mid <= end) clipWords.add(w.word());
            }
        }
        String clipText = String.join(" ", clipWords);
        if (!meta.containsKey("why") || String.valueOf(meta.get("why")).isBlank()) {
            meta.put("why", s.reason() == null ? "" : s.reason());
        }
        String hookText = meta.get("hookText") != null ? String.valueOf(meta.get("hookText"))
            : (meta.get("hook_text") != null ? String.valueOf(meta.get("hook_text")) : s.title());
        meta.put("hookText", hookText);
        if (meta.get("caption") == null) meta.put("caption", s.title());
        if (!(meta.get("hashtags") instanceof List<?>)) {
            meta.put("hashtags", List.of("#shorts", "#viral", "#clips"));
        }
        LocalClipScorer.SubScore local = LocalClipScorer.scoreText(hookText, clipText, Math.max(0.1, end - start));
        Map<String, Object> localMap = new LinkedHashMap<>();
        localMap.put("hook", local.hook());
        localMap.put("flow", local.flow());
        localMap.put("value", local.value());
        localMap.put("trend", local.trend());
        localMap.put("score", local.score());
        meta.put("local", localMap);
        if (!(meta.get("virality") instanceof Number)) meta.put("virality", local.score());
        if (!(meta.get("hook") instanceof Number)) meta.put("hook", local.hook());
        if (!(meta.get("flow") instanceof Number)) meta.put("flow", local.flow());
        if (!(meta.get("value") instanceof Number)) meta.put("value", local.value());
        if (!(meta.get("trend") instanceof Number)) meta.put("trend", local.trend());

        // Auto-style keyword/emoji fallback when AI metadata is missing/empty (ported from Clipmint autoStyle)
        boolean hasKeywords = meta.get("keywords") instanceof List<?> kl && !kl.isEmpty();
        boolean hasEmojis = meta.get("emojis") instanceof List<?> el && !el.isEmpty();
        if (!hasKeywords || !hasEmojis) {
            ClipAutoStyle.StyleResult style = ClipAutoStyle.styleFor(clipWords);
            if (!hasKeywords) meta.put("keywords", style.keywords());
            if (!hasEmojis) meta.put("emojis", style.emojis());
        }
        try {
            return mapper.writeValueAsString(meta);
        } catch (Exception e) {
            warn("[VideoService] Failed to serialize aiMeta: " + e.getMessage());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private LLMProvider.AnalysisOptions parseAnalysisOptions(String json, String effectivePrompt, Double duration) {
        double minLen = 15, maxLen = 90;
        int count = 0;
        String genre = "";
        String focus = effectivePrompt == null ? "" : effectivePrompt;
        List<double[]> avoid = new ArrayList<>();
        if (json != null && !json.isBlank()) {
            try {
                Map<String, Object> m = mapper.readValue(json, Map.class);
                minLen = num(m.get("minLen"), minLen);
                maxLen = num(m.get("maxLen"), maxLen);
                count = (int) num(m.get("count"), count);
                genre = m.get("genre") == null ? "" : String.valueOf(m.get("genre"));
                if (m.get("focus") != null && !String.valueOf(m.get("focus")).isBlank()) {
                    focus = String.valueOf(m.get("focus"));
                }
                Object avoidList = m.get("avoidRanges");
                if (avoidList instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof List<?> pair && pair.size() >= 2) {
                            avoid.add(new double[]{num(pair.get(0), 0), num(pair.get(1), 0)});
                        }
                    }
                }
            } catch (Exception e) {
                warn("[VideoService] Ignoring invalid analysisOptionsJson: " + e.getMessage());
            }
        }
        if (minLen <= 0) minLen = 15;
        if (maxLen <= minLen) maxLen = Math.max(minLen + 5, 90);
        if (duration != null && duration > 0 && maxLen > duration) maxLen = Math.max(minLen, duration);
        return new LLMProvider.AnalysisOptions(minLen, maxLen, count, genre, focus, avoid);
    }

    private static double num(Object v, double def) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s.trim()); } catch (NumberFormatException ignored) { return def; }
        }
        return def;
    }

    private void initAnalysisSteps(UUID jobId) {
        executionManager.updateAnalysisStep(jobId, "scenes", "Scene detection", "pending", 0, "Waiting");
        executionManager.updateAnalysisStep(jobId, "speakers", "Speaker diarization", "pending", 0, "Waiting");
        executionManager.updateAnalysisStep(jobId, "audio_events", "Audio event analysis",
            config.isAudioEventsEnabled() ? "pending" : "skipped", 0,
            config.isAudioEventsEnabled() ? "Waiting" : "Disabled in settings");
        executionManager.updateAnalysisStep(jobId, "llm", "LLM highlight extraction", "pending", 0, "Waiting");
        if (config.isVisionEnabled()) {
            executionManager.updateAnalysisStep(jobId, "vision", "Vision analysis", "pending", 0, "Waiting");
        }
        executionManager.updateAnalysisStep(jobId, "scoring", "Moment scoring", "pending", 0, "Waiting");
    }

    private void markRunningAnalysisStepsFailed(UUID jobId, String detail) {
        for (JobExecutionManager.AnalysisStep step : executionManager.getAnalysisSteps(jobId)) {
            if ("running".equals(step.status()) || "pending".equals(step.status())) {
                executionManager.updateAnalysisStep(jobId, step.id(), step.label(),
                    "running".equals(step.status()) ? "failed" : "skipped", step.progress(), detail);
            }
        }
    }

    private void runSceneDetection(UUID jobId, String videoFilePath) {
        executionManager.updateAnalysisStep(jobId, "scenes", "Scene detection", "running", 5, "Starting PySceneDetect");
        executionManager.setPhase(jobId, "detecting_scenes");
        executionManager.updateProgress(jobId, 5);
        try {
            List<SceneBoundary> existing = loadSceneBoundaries(jobId);
            if (!existing.isEmpty()) {
                info("[VideoService] continueProcessingImpl: scene boundaries already exist, skipping scene detection");
                executionManager.updateAnalysisStep(jobId, "scenes", "Scene detection",
                    "completed", 100, existing.size() + " scene" + (existing.size() == 1 ? "" : "s") + " already detected");
                return;
            }
            info("[VideoService] continueProcessingImpl: running scene detection for job " + jobId);
            List<AnalysisProvider.AnalysisResult> results = analysisService.runAll(
                Path.of(videoFilePath), null, List.of("scenedetect")
            );
            if (results.isEmpty()) {
                executionManager.updateAnalysisStep(jobId, "scenes", "Scene detection",
                    "skipped", 0, "PySceneDetect not available");
                return;
            }
            List<SceneBoundary> scenes = new ArrayList<>();
            for (AnalysisProvider.AnalysisResult result : results) {
                if (result == null || !"scene_cut".equals(result.type())) {
                    continue;
                }
                int index = 0;
                for (AnalysisProvider.AnalysisEvent event : result.events()) {
                    SceneBoundary sb = new SceneBoundary();
                    sb.setStartTimeSeconds(event.start());
                    sb.setEndTimeSeconds(event.end());
                    sb.setSceneIndex(index);
                    scenes.add(sb);
                    index++;
                }
            }
            if (scenes.isEmpty()) {
                info("[VideoService] continueProcessingImpl: scene detection produced no boundaries, suggestions will not be snapped");
                executionManager.updateAnalysisStep(jobId, "scenes", "Scene detection",
                    "completed", 100, "No scene cuts detected");
                return;
            }
            transaction.begin();
            VideoJob job = jobRepo.findById(jobId);
            for (SceneBoundary sb : scenes) {
                sb.setJob(job);
                sceneRepo.persist(sb);
            }
            transaction.commit();
            executionManager.updateAnalysisStep(jobId, "scenes", "Scene detection",
                "completed", 100, scenes.size() + " scene" + (scenes.size() == 1 ? "" : "s") + " detected");
            info("[VideoService] continueProcessingImpl: saved " + scenes.size() + " scene boundaries for job " + jobId);
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] runSceneDetection: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            executionManager.updateAnalysisStep(jobId, "scenes", "Scene detection",
                "failed", 0, "Scene detection failed");
            error("[VideoService] continueProcessingImpl: scene detection failed, continuing without snapping - " + e.getMessage(), e);
        }
    }

    private void runSpeakerDiarization(UUID jobId, String videoFilePath, String audioFilePath) {
        executionManager.updateAnalysisStep(jobId, "speakers", "Speaker diarization", "running", 5, "Checking pyannote.audio");
        executionManager.setPhase(jobId, "diarizing_speakers");
        executionManager.updateProgress(jobId, 15);
        try {
            Path videoPath = videoFilePath != null ? Path.of(videoFilePath) : null;
            Path audioPath = audioFilePath != null && Files.exists(Path.of(audioFilePath))
                ? Path.of(audioFilePath) : null;
            if (audioPath == null && videoPath != null && Files.exists(videoPath)) {
                audioPath = videoPath;
            }
            List<AnalysisProvider.AnalysisResult> results = analysisService.runAll(
                videoPath, audioPath, List.of("diarization"));
            if (results.isEmpty()) {
                executionManager.updateAnalysisStep(jobId, "speakers", "Speaker diarization",
                    "skipped", 0, "pyannote.audio not installed");
                return;
            }
            List<AnalysisEvent> speakerEvents = new ArrayList<>();
            for (AnalysisProvider.AnalysisResult result : results) {
                if (result == null || !"speaker".equals(result.type())) continue;
                for (AnalysisProvider.AnalysisEvent event : result.events()) {
                    AnalysisEvent ae = new AnalysisEvent();
                    ae.setType("speaker");
                    ae.setStartTimeSeconds(event.start());
                    ae.setEndTimeSeconds(event.end());
                    ae.setLabel(event.label());
                    ae.setConfidence(event.confidence());
                    if (event.metadata() != null) {
                        try {
                            ae.setMetadataJson(mapper.writeValueAsString(event.metadata()));
                        } catch (Exception serErr) {
                            warn("[VideoService] Failed to serialize speaker metadata: " + serErr.getMessage());
                        }
                    }
                    speakerEvents.add(ae);
                }
            }
            if (speakerEvents.isEmpty()) {
                executionManager.updateAnalysisStep(jobId, "speakers", "Speaker diarization",
                    "completed", 100, "No speaker segments detected");
                return;
            }
            transaction.begin();
            VideoJob job = jobRepo.findById(jobId);
            for (AnalysisEvent ae : speakerEvents) {
                ae.setJob(job);
                analysisEventRepo.persist(ae);
            }
            transaction.commit();
            executionManager.updateAnalysisStep(jobId, "speakers", "Speaker diarization",
                "completed", 100, speakerEvents.size() + " speaker segment" + (speakerEvents.size() == 1 ? "" : "s"));
            info("[VideoService] continueProcessingImpl: saved " + speakerEvents.size() + " speaker segments for job " + jobId);
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] runSpeakerDiarization: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            executionManager.updateAnalysisStep(jobId, "speakers", "Speaker diarization",
                "failed", 0, "Speaker diarization failed");
            error("[VideoService] continueProcessingImpl: speaker diarization failed, continuing without speaker labels - " + e.getMessage(), e);
        }
    }

    private List<AnalysisEvent> runAudioEventAnalysis(UUID jobId, String videoFilePath, String audioFilePath) {
        List<AnalysisEvent> persisted = new ArrayList<>();
        if (!config.isAudioEventsEnabled()) {
            executionManager.updateAnalysisStep(jobId, "audio_events", "Audio event analysis",
                "skipped", 0, "Disabled in settings");
            return persisted;
        }
        executionManager.updateAnalysisStep(jobId, "audio_events", "Audio event analysis",
            "running", 5, "Checking audio event model...");
        executionManager.setPhase(jobId, "analyzing_audio_events");
        executionManager.updateProgress(jobId, 20);
        try {
            Path videoPath = videoFilePath != null ? Path.of(videoFilePath) : null;
            Path audioPath = audioFilePath != null && Files.exists(Path.of(audioFilePath))
                ? Path.of(audioFilePath) : null;
            if (audioPath == null && videoPath != null && Files.exists(videoPath)) {
                audioPath = videoPath;
            }
            List<AnalysisProvider.AnalysisResult> results = analysisService.runAll(
                videoPath, audioPath, List.of("audio_events"), jobId);
            if (results.isEmpty()) {
                warn("[VideoService] Audio event analysis unavailable or failed; continuing without audio event signals. "
                    + "Ensure torch/transformers/soundfile are installed and model '"
                    + config.getAudioEventsModel() + "' can be loaded.");
                executionManager.updateAnalysisStep(jobId, "audio_events", "Audio event analysis",
                    "skipped", 0, "Unavailable (see logs / prerequisites)");
                return persisted;
            }
            List<AnalysisEvent> audioEvents = new ArrayList<>();
            for (AnalysisProvider.AnalysisResult result : results) {
                if (result == null || !"audio".equals(result.type())) continue;
                for (AnalysisProvider.AnalysisEvent event : result.events()) {
                    AnalysisEvent ae = new AnalysisEvent();
                    ae.setType("audio");
                    ae.setStartTimeSeconds(event.start());
                    ae.setEndTimeSeconds(event.end());
                    ae.setLabel(event.label());
                    ae.setConfidence(event.confidence());
                    if (event.metadata() != null) {
                        try {
                            ae.setMetadataJson(mapper.writeValueAsString(event.metadata()));
                        } catch (Exception serErr) {
                            warn("[VideoService] Failed to serialize audio event metadata: " + serErr.getMessage());
                        }
                    }
                    audioEvents.add(ae);
                }
            }
            if (audioEvents.isEmpty()) {
                executionManager.updateAnalysisStep(jobId, "audio_events", "Audio event analysis",
                    "completed", 100, "No audio events detected");
                return persisted;
            }
            transaction.begin();
            VideoJob job = jobRepo.findById(jobId);
            for (AnalysisEvent ae : audioEvents) {
                ae.setJob(job);
                analysisEventRepo.persist(ae);
            }
            transaction.commit();
            persisted.addAll(audioEvents);
            executionManager.updateAnalysisStep(jobId, "audio_events", "Audio event analysis",
                "completed", 100, audioEvents.size() + " audio event" + (audioEvents.size() == 1 ? "" : "s") + " detected");
            info("[VideoService] continueProcessingImpl: saved " + audioEvents.size() + " audio events for job " + jobId);
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] runAudioEventAnalysis: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            executionManager.updateAnalysisStep(jobId, "audio_events", "Audio event analysis",
                "failed", 0, "Audio event analysis failed");
            error("[VideoService] continueProcessingImpl: audio event analysis failed, continuing without audio signals - "
                + e.getMessage(), e);
        }
        return persisted;
    }

    private List<TranscriptionProvider.WordTimestamp> buildWordsFromChunks(UUID jobId) {
        try {
            transaction.begin();
            List<TranscriptionChunk> chunks = chunkRepo.findByJobIdOrderByChunkIndex(jobId);
            transaction.commit();
            List<TranscriptionProvider.WordTimestamp> words = new ArrayList<>();
            for (TranscriptionChunk chunk : chunks) {
                String text = chunk.getText();
                if (text == null || text.isBlank()) continue;
                String[] parts = text.trim().split("\\s+");
                double duration = chunk.getEndTime() - chunk.getStartTime();
                double per = parts.length > 0 ? duration / parts.length : 0;
                for (int i = 0; i < parts.length; i++) {
                    words.add(new TranscriptionProvider.WordTimestamp(
                        parts[i], chunk.getStartTime() + i * per, chunk.getStartTime() + (i + 1) * per));
                }
            }
            return words;
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] buildWordsFromChunks: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[VideoService] buildWordsFromChunks: failed: " + e.getMessage(), e);
            return List.of();
        }
    }

    private List<TranscriptionProvider.WordTimestamp> approximateWords(String text, double duration) {
        if (text == null || text.isBlank()) return List.of();
        String[] parts = text.trim().split("\\s+");
        double total = duration > 0 ? duration : parts.length * 0.4;
        double per = parts.length > 0 ? total / parts.length : 0;
        List<TranscriptionProvider.WordTimestamp> words = new ArrayList<>();
        for (int i = 0; i < parts.length; i++) {
            words.add(new TranscriptionProvider.WordTimestamp(parts[i], i * per, (i + 1) * per));
        }
        return words;
    }

    private List<SceneBoundary> loadSceneBoundaries(UUID jobId) {
        try {
            transaction.begin();
            List<SceneBoundary> scenes = sceneRepo.findByJobIdOrderBySceneIndex(jobId);
            transaction.commit();
            return scenes;
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] loadSceneBoundaries: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[VideoService] loadSceneBoundaries: failed to load scene boundaries - " + e.getMessage(), e);
            return List.of();
        }
    }

    private void snapSuggestionToScenes(ClipSuggestion cs, List<SceneBoundary> scenes) {
        if (scenes == null || scenes.isEmpty()) {
            return;
        }
        Double start = cs.getStartTimeSeconds();
        Double end = cs.getEndTimeSeconds();
        if (start == null || end == null) {
            return;
        }
        double snappedStart = start;
        double snappedEnd = end;
        boolean startSnapped = false;
        boolean endSnapped = false;
        for (SceneBoundary sb : scenes) {
            double sceneStart = sb.getStartTimeSeconds();
            double sceneEnd = sb.getEndTimeSeconds();
            if (sceneStart <= start && (!startSnapped || sceneStart > snappedStart)) {
                snappedStart = sceneStart;
                startSnapped = true;
            }
            if (sceneEnd >= end && (!endSnapped || sceneEnd < snappedEnd)) {
                snappedEnd = sceneEnd;
                endSnapped = true;
            }
        }
        if (startSnapped && endSnapped && snappedStart < snappedEnd) {
            cs.setStartTimeSeconds(snappedStart);
            cs.setEndTimeSeconds(snappedEnd);
            info("[VideoService] snapped suggestion [" + start + ", " + end + "] to scene boundary [" + snappedStart + ", " + snappedEnd + "]");
        }
    }

    private double iou(double aStart, double aEnd, double bStart, double bEnd) {
        double inter = Math.min(aEnd, bEnd) - Math.max(aStart, bStart);
        if (inter <= 0) return 0;
        double union = (aEnd - aStart) + (bEnd - bStart) - inter;
        return union <= 0 ? 0 : inter / union;
    }

    private TranscriptionProvider.TranscriptionResult runStreamingTranscription(UUID jobId, Path audioPath, int startChunk) {
        TranscriptionProvider provider = transcriptionFactory.getProvider();
        Consumer<Integer> progress = pct -> executionManager.updateProgress(jobId, pct);
        Consumer<TranscriptionChunk> chunkConsumer = chunk -> chunkBatchService.addChunk(
            jobId,
            chunk.getChunkIndex(),
            chunk.getText(),
            chunk.getStartTime(),
            chunk.getEndTime()
        );
        if (provider instanceof ParakeetTranscriptionProvider parakeetProvider) {
            return parakeetProvider.transcribe(audioPath, progress, chunkConsumer, startChunk, jobId);
        }
        if (provider instanceof FasterWhisperTranscriptionProvider whisperProvider) {
            return whisperProvider.transcribe(audioPath, progress, chunkConsumer, startChunk, jobId);
        }
        return provider.transcribe(audioPath, progress);
    }

    public void relocateJobVideo(UUID jobId, String newFilePath) {
        info("[VideoService] relocateJobVideo: job=" + jobId + ", newFilePath=" + newFilePath);
        Path videoPath = Path.of(newFilePath).toAbsolutePath().normalize();
        if (!Files.exists(videoPath) || !Files.isRegularFile(videoPath)) {
            info("[VideoService] relocateJobVideo: file not found at " + newFilePath);
            throw new IllegalArgumentException("File not found: " + newFilePath);
        }
        double duration = clippingService.getVideoDuration(videoPath);
        info("[VideoService] relocateJobVideo: new file duration=" + duration + "s");

        try {
            transaction.begin();
            VideoJob job = jobRepo.findById(jobId);
            if (job == null) { transaction.rollback(); throw new IllegalArgumentException("Job not found"); }
            info("[VideoService] relocateJobVideo: relocating " + job.getOriginalFilename() + " from " + job.getFilePath() + " to " + videoPath);
            job.setFilePath(videoPath.toString());
            job.setDurationSeconds(duration);
            job.setAudioFilePath(null);
            job.setTranscriptionText(null);
            job.setWordTimestampsJson(null);
            job.setErrorMessage(null);
            if (job.getSuggestions() != null) job.getSuggestions().clear();
            if (job.getClips() != null) job.getClips().clear();
            if (job.getTranscriptionChunks() != null) job.getTranscriptionChunks().clear();
            sceneRepo.deleteByJobId(jobId);
            analysisEventRepo.deleteByJobId(jobId);
            renderRecordRepo.deleteByJobId(jobId);
            job.setStatus(JobStatus.UPLOADED);
            jobRepo.persist(job);
            transaction.commit();
            info("[VideoService] relocateJobVideo: complete, status reset to UPLOADED");
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[VideoService] relocateJobVideo: rollback failed: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[VideoService] relocateJobVideo: failed - " + e.getMessage(), e);
            throw new RuntimeException("Failed to relocate job video", e);
        }
    }

    @Transactional
    public void updateTranscription(UUID jobId, String text) {
        info("[VideoService] updateTranscription: job=" + jobId);
        VideoJob job = jobRepo.findById(jobId);
        if (job == null) {
            throw new IllegalArgumentException("Job not found");
        }
        job.setTranscriptionText(text);
        job.setWordTimestampsJson(null);
        if (job.getSuggestions() != null && !job.getSuggestions().isEmpty()) {
            int oldCount = job.getSuggestions().size();
            job.getSuggestions().clear();
            info("[VideoService] updateTranscription: cleared " + oldCount + " old suggestions");
        }
        job.setStatus(JobStatus.ANALYZING);
        jobRepo.persist(job);
        info("[VideoService] updateTranscription: job " + jobId + " updated and status set to ANALYZING");
        txSync.registerInterposedSynchronization(new jakarta.transaction.Synchronization() {
            @Override public void beforeCompletion() {}
            @Override public void afterCompletion(int status) {
                if (status == jakarta.transaction.Status.STATUS_COMMITTED) {
                    processVideo(jobId);
                }
            }
        });
    }

    @Transactional
    public void reanalyzeVideo(UUID jobId, String analysisPrompt) {
        reanalyzeVideo(jobId, analysisPrompt, null);
    }

    @Transactional
    public void reanalyzeVideo(UUID jobId, String analysisPrompt, Map<String, Object> options) {
        info("[VideoService] reanalyzeVideo: job=" + jobId + ", prompt=" + analysisPrompt + ", options=" + options);
        VideoJob job = jobRepo.findById(jobId);
        if (job == null) {
            throw new IllegalArgumentException("Job not found");
        }
        if (analysisPrompt != null && !analysisPrompt.isBlank()) {
            job.setAnalysisPrompt(analysisPrompt.trim());
        }
        // Collect avoid ranges from current suggestions before deleting them
        List<double[]> avoidRanges = new ArrayList<>();
        if (job.getSuggestions() != null) {
            for (var s : job.getSuggestions()) {
                if (s.getStartTimeSeconds() != null && s.getEndTimeSeconds() != null) {
                    avoidRanges.add(new double[]{s.getStartTimeSeconds(), s.getEndTimeSeconds()});
                }
            }
            // Explicitly delete from DB first, then clear the collection
            for (var it = job.getSuggestions().iterator(); it.hasNext();) {
                var s = it.next();
                if (!Boolean.TRUE.equals(s.getIsLocked())) {
                    it.remove();
                    suggestionRepo.delete(s);
                }
            }
        }
        if (job.getClips() != null) {
            job.getClips().clear();
        }
        // Persist re-analysis options (length range, count, genre, focus, avoid ranges)
        Map<String, Object> opt = new LinkedHashMap<>();
        boolean avoidShown = true;
        if (options != null) {
            opt.putAll(options);
            if (options.get("avoidShown") instanceof Boolean b) avoidShown = b;
        }
        if (avoidShown && !avoidRanges.isEmpty()) {
            List<List<Double>> ranges = new ArrayList<>();
            for (double[] r : avoidRanges) ranges.add(List.of(r[0], r[1]));
            opt.put("avoidRanges", ranges);
        } else if (!avoidShown) {
            opt.remove("avoidRanges");
        }
        try {
            job.setAnalysisOptionsJson(opt.isEmpty() ? null : mapper.writeValueAsString(opt));
        } catch (Exception e) {
            warn("[VideoService] Failed to serialize analysis options: " + e.getMessage());
        }
        renderRecordRepo.deleteByJobId(jobId);
        job.setStatus(JobStatus.ANALYZING);
        job.setErrorMessage(null);
        jobRepo.persist(job);
        info("[VideoService] reanalyzeVideo: job " + jobId + " set to ANALYZING for re-analysis");
        txSync.registerInterposedSynchronization(new jakarta.transaction.Synchronization() {
            @Override public void beforeCompletion() {}
            @Override public void afterCompletion(int status) {
                if (status == jakarta.transaction.Status.STATUS_COMMITTED) {
                    processVideo(jobId);
                }
            }
        });
    }

    @Transactional
    public void toggleSuggestionLock(UUID jobId, UUID suggestionId) {
        ClipSuggestion s = suggestionRepo.findById(suggestionId);
        if (s != null && s.getJob().getId().equals(jobId)) {
            s.setIsLocked(!Boolean.TRUE.equals(s.getIsLocked()));
            suggestionRepo.persist(s);
        }
    }

    @Transactional
    public void finalizeTranscription(UUID jobId) {
        finalizeTranscription(jobId, null);
    }

    @Transactional
    public void finalizeTranscription(UUID jobId, String analysisPrompt) {
        info("[VideoService] finalizeTranscription: job=" + jobId);
        rebuildTranscriptionFromChunks(jobId);
        VideoJob job = jobRepo.findById(jobId);
        if (job == null) {
            throw new IllegalArgumentException("Job not found");
        }
        if (analysisPrompt != null && !analysisPrompt.isBlank()) {
            job.setAnalysisPrompt(analysisPrompt.trim());
        }
        if (job.getSuggestions() != null && !job.getSuggestions().isEmpty()) {
            job.getSuggestions().clear();
            info("[VideoService] finalizeTranscription: cleared old suggestions");
        }
        renderRecordRepo.deleteByJobId(jobId);
        job.setStatus(JobStatus.ANALYZING);
        jobRepo.persist(job);
        info("[VideoService] finalizeTranscription: job " + jobId + " set to ANALYZING");
        txSync.registerInterposedSynchronization(new jakarta.transaction.Synchronization() {
            @Override public void beforeCompletion() {}
            @Override public void afterCompletion(int status) {
                if (status == jakarta.transaction.Status.STATUS_COMMITTED) {
                    processVideo(jobId);
                }
            }
        });
    }

    @Transactional
    public void toggleSuggestion(UUID jobId, UUID suggestionId) {
        ClipSuggestion s = suggestionRepo.findById(suggestionId);
        if (s != null && s.getJob().getId().equals(jobId)) {
            s.setIsSelected(!Boolean.TRUE.equals(s.getIsSelected()));
            suggestionRepo.persist(s);
        }
    }

    @Transactional
    public void updateSuggestionTime(UUID jobId, UUID suggestionId, double start, double end) {
        ClipSuggestion s = suggestionRepo.findById(suggestionId);
        if (s != null && s.getJob().getId().equals(jobId)) {
            s.setStartTimeSeconds(start);
            s.setEndTimeSeconds(end);
            suggestionRepo.persist(s);
        }
    }

    @Transactional
    public void selectAllSuggestions(UUID jobId) {
        for (ClipSuggestion s : suggestionRepo.findByJobId(jobId)) {
            s.setIsSelected(true);
            suggestionRepo.persist(s);
        }
    }

    public VideoJob getJob(UUID id) {
        return jobRepo.findById(id);
    }

    public List<VideoJob> getAllJobs() {
        return jobRepo.findAllOrdered();
    }

    public List<ClipSuggestion> getSuggestions(UUID jobId) {
        return suggestionRepo.findByJobId(jobId);
    }

    public List<Clip> getClips(UUID jobId) {
        VideoJob job = getJob(jobId);
        if (job == null) return List.of();
        return job.getClips();
    }

    public long countSelected(UUID jobId) {
        return suggestionRepo.countSelectedByJobId(jobId);
    }

    public int getTranscriptionProgress(UUID jobId) {
        return executionManager.getProgress(jobId);
    }

    @Transactional
    public void updateTranscriptionChunk(UUID jobId, int chunkIndex, String text) {
        TranscriptionChunk chunk = chunkRepo.findByJobIdAndChunkIndex(jobId, chunkIndex);
        if (chunk != null) {
            chunk.setText(text);
            chunkRepo.persist(chunk);
            rebuildTranscriptionFromChunks(jobId);
        }
    }

    @Transactional
    public void rebuildTranscriptionFromChunks(UUID jobId) {
        List<TranscriptionChunk> chunks = chunkRepo.findByJobIdOrderByChunkIndex(jobId);
        if (chunks.isEmpty()) {
            return;
        }

        StringBuilder fullTextBuilder = new StringBuilder();
        List<TranscriptionProvider.WordTimestamp> wordTimestamps = new ArrayList<>();

        for (TranscriptionChunk chunk : chunks) {
            String text = chunk.getText();
            if (text != null && !text.isBlank()) {
                if (fullTextBuilder.length() > 0) fullTextBuilder.append(" ");
                fullTextBuilder.append(text);

                String[] words = text.split("\\s+");
                double chunkDuration = chunk.getEndTime() - chunk.getStartTime();
                double timePerWord = words.length > 0 ? chunkDuration / words.length : 0;

                for (int i = 0; i < words.length; i++) {
                    double wordStart = chunk.getStartTime() + (i * timePerWord);
                    double wordEnd = chunk.getStartTime() + ((i + 1) * timePerWord);
                    wordTimestamps.add(new TranscriptionProvider.WordTimestamp(words[i], wordStart, wordEnd));
                }
            }
        }

        VideoJob job = jobRepo.findById(jobId);
        if (job != null) {
            job.setTranscriptionText(fullTextBuilder.toString());
            try {
                job.setWordTimestampsJson(mapper.writeValueAsString(wordTimestamps));
            } catch (Exception e) {
                error("[VideoService] Failed to serialize word timestamps: " + e.getMessage());
                job.setWordTimestampsJson(null);
            }
            job.setDurationSeconds(chunks.get(chunks.size() - 1).getEndTime());
            jobRepo.persist(job);
        }
    }
}
