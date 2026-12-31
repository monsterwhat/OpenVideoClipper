package com.openvideoclipper.service;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.config.OvcConfig;
import com.openvideoclipper.entity.BrandKit;
import com.openvideoclipper.entity.ClipSuggestion;
import com.openvideoclipper.entity.JobAsset;
import com.openvideoclipper.entity.TranscriptionChunk;
import com.openvideoclipper.entity.VideoJob;
import com.openvideoclipper.repository.BrandKitRepository;
import com.openvideoclipper.repository.ClipSuggestionRepository;
import com.openvideoclipper.repository.JobAssetRepository;
import com.openvideoclipper.repository.RenderRecordRepository;
import com.openvideoclipper.repository.TranscriptionChunkRepository;
import com.openvideoclipper.repository.VideoJobRepository;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Studio backend: boot JSON for the wrapped/native studios, edit-config
 * persistence, per-job asset storage and global brand kits.
 */
@ApplicationScoped
public class StudioService {

    @Inject VideoJobRepository jobRepo;
    @Inject ClipSuggestionRepository suggestionRepo;
    @Inject TranscriptionChunkRepository chunkRepo;
    @Inject JobAssetRepository assetRepo;
    @Inject BrandKitRepository brandRepo;
    @Inject RenderRecordRepository renderRepo;
    @Inject OvcConfig config;
    @Inject VideoClippingService clippingService;

    private final ObjectMapper mapper = new ObjectMapper();

    // ─── Boot JSON ─────────────────────────────────────────

    @Transactional
    public Map<String, Object> buildBootJson(UUID jobId) {
        VideoJob job = jobRepo.findById(jobId);
        if (job == null) {
            throw new IllegalArgumentException("Job not found: " + jobId);
        }
        Map<String, Object> media = mediaInfo(job);
        List<WordTimestamp> words = wordsForJob(job);
        List<Map<String, Object>> wordList = new ArrayList<>();
        for (WordTimestamp w : words) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("w", w.word());
            m.put("s", round3(w.start()));
            m.put("e", round3(w.end()));
            wordList.add(m);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> jobInfo = new LinkedHashMap<>();
        jobInfo.put("id", job.getId().toString());
        jobInfo.put("title", job.getOriginalFilename());
        jobInfo.put("status", job.getStatus().name());
        jobInfo.put("duration", media.get("duration"));
        jobInfo.put("width", media.get("width"));
        jobInfo.put("height", media.get("height"));
        jobInfo.put("fps", media.get("fps"));
        jobInfo.put("errorMessage", job.getErrorMessage());
        jobInfo.put("analysisPrompt", job.getAnalysisPrompt());
        result.put("job", jobInfo);
        result.put("videoUrl", "/job/" + job.getId() + "/video");
        result.put("words", wordList);
        result.put("segments", segmentsFromWords(words));

        List<Map<String, Object>> suggestions = new ArrayList<>();
        for (ClipSuggestion s : suggestionRepo.findByJobId(jobId)) {
            suggestions.add(suggestionJson(s));
        }
        result.put("suggestions", suggestions);

        List<Map<String, Object>> assets = new ArrayList<>();
        for (JobAsset a : assetRepo.findByJobId(jobId)) {
            assets.add(assetJson(a));
        }
        result.put("assets", assets);

        List<Map<String, Object>> brands = new ArrayList<>();
        for (BrandKit b : brandRepo.findAllOrdered()) {
            brands.add(brandKitJson(b));
        }
        result.put("brandKits", brands);
        result.put("analysisOptions", readJsonObject(job.getAnalysisOptionsJson()));
        result.put("templates", com.openvideoclipper.service.studio.AssSubtitleBuilder.templateNames());
        result.put("captionTemplates", com.openvideoclipper.service.studio.AssSubtitleBuilder.templateSpecs());
        result.put("lookPresets", com.openvideoclipper.service.studio.StudioEditConfig.LOOK_PRESETS);
        result.put("translationLanguages", com.openvideoclipper.service.AiStudioService.TRANSLATION_LANGUAGES);
        return result;
    }

    private Map<String, Object> suggestionJson(ClipSuggestion s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId().toString());
        m.put("start", s.getStartTimeSeconds());
        m.put("end", s.getEndTimeSeconds());
        m.put("title", s.getTitle());
        m.put("reason", s.getReason());
        m.put("confidence", s.getConfidenceScore());
        m.put("momentScore", s.getMomentScore());
        m.put("momentScorePercent", s.getMomentScorePercent());
        m.put("selected", Boolean.TRUE.equals(s.getIsSelected()));
        m.put("locked", Boolean.TRUE.equals(s.getIsLocked()));
        m.put("aiMeta", readJsonObject(s.getAiMeta()));
        m.put("editConfig", readJsonObject(s.getEditConfig()));
        m.put("scoreBreakdown", readJsonObject(s.getScoreBreakdown()));
        return m;
    }

    private Map<String, Object> assetJson(JobAsset a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId().toString());
        m.put("kind", a.getKind());
        m.put("filename", a.getFilename());
        m.put("mime", a.getMime());
        m.put("size", a.getSize());
        m.put("duration", a.getDurationSeconds());
        m.put("url", "/api/jobs/" + a.getJob().getId() + "/assets/" + a.getId());
        return m;
    }

    private Map<String, Object> brandKitJson(BrandKit b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.getId().toString());
        m.put("name", b.getName());
        m.put("logoAssetId", b.getLogoAssetId());
        m.put("logoUrl", b.getLogoAssetId() == null || b.getLogoAssetId().isBlank()
            ? null : "/api/brand-kits/logo/" + b.getLogoAssetId());
        m.put("config", readJsonObject(b.getConfigJson()));
        return m;
    }

    public Map<String, Object> mediaInfo(VideoJob job) {
        Map<String, Object> cached = readJsonObject(job.getMediaInfoJson());
        if (cached.get("width") != null && cached.get("height") != null && cached.get("duration") != null) {
            return cached;
        }
        Map<String, Object> probed = new LinkedHashMap<>();
        if (job.getFilePath() != null && !job.getFilePath().isBlank()
                && Files.exists(Path.of(job.getFilePath()))) {
            probed = clippingService.probeMediaInfo(Path.of(job.getFilePath()));
        }
        double duration = job.getDurationSeconds() != null ? job.getDurationSeconds() : 0;
        if (duration > 0 && !probed.containsKey("duration")) {
            probed.put("duration", duration);
        }
        if (probed.isEmpty()) {
            probed.put("width", 1280);
            probed.put("height", 720);
            probed.put("fps", 30.0);
            probed.put("duration", duration);
        } else if (job.getFilePath() != null && !job.getFilePath().isBlank()) {
            try {
                job.setMediaInfoJson(mapper.writeValueAsString(probed));
                jobRepo.persist(job);
            } catch (Exception e) {
                warn("[StudioService] Could not cache media info JSON: " + e.getMessage());
            }
        }
        return probed;
    }

    public List<WordTimestamp> wordsForJob(VideoJob job) {
        List<WordTimestamp> words = new ArrayList<>();
        String json = job.getWordTimestampsJson();
        if (json != null && !json.isBlank()) {
            try {
                words = mapper.readValue(json, new TypeReference<List<WordTimestamp>>() {});
            } catch (Exception e) {
                warn("[StudioService] Could not parse word timestamps: " + e.getMessage());
            }
        }
        if (!words.isEmpty()) return words;
        List<TranscriptionChunk> chunks = chunkRepo.findByJobIdOrderByChunkIndex(job.getId());
        for (TranscriptionChunk c : chunks) {
            if (c.getText() == null || c.getText().isBlank()) continue;
            String[] parts = c.getText().trim().split("\\s+");
            double dur = c.getEndTime() - c.getStartTime();
            double per = parts.length > 0 ? dur / parts.length : 0;
            for (int i = 0; i < parts.length; i++) {
                words.add(new WordTimestamp(parts[i], c.getStartTime() + i * per,
                    c.getStartTime() + (i + 1) * per));
            }
        }
        if (!words.isEmpty()) return words;
        String text = job.getTranscriptionText();
        if (text == null || text.isBlank()) return words;
        String[] parts = text.trim().split("\\s+");
        double dur = job.getDurationSeconds() != null && job.getDurationSeconds() > 0
            ? job.getDurationSeconds() : parts.length * 0.4;
        double per = parts.length > 0 ? dur / parts.length : 0;
        for (int i = 0; i < parts.length; i++) {
            words.add(new WordTimestamp(parts[i], i * per, (i + 1) * per));
        }
        return words;
    }

    public static List<Map<String, Object>> segmentsFromWords(List<WordTimestamp> words) {
        List<Map<String, Object>> segments = new ArrayList<>();
        if (words == null || words.isEmpty()) return segments;
        StringBuilder text = new StringBuilder();
        double segStart = words.get(0).start();
        double lastEnd = segStart;
        int count = 0;
        for (int i = 0; i < words.size(); i++) {
            WordTimestamp w = words.get(i);
            boolean gap = i > 0 && (w.start() - lastEnd) > 1.0 && text.length() > 0;
            boolean punctBreak = i > 0 && text.length() > 20 && count >= 4
                && endsSentence(words.get(i - 1).word());
            boolean hardBreak = count >= 14;
            if (gap || punctBreak || hardBreak) {
                segments.add(segment(segStart, lastEnd, text.toString().trim()));
                text.setLength(0);
                segStart = w.start();
                count = 0;
            }
            if (text.length() > 0) text.append(' ');
            text.append(w.word());
            lastEnd = w.end();
            count++;
        }
        if (text.length() > 0) {
            segments.add(segment(segStart, lastEnd, text.toString().trim()));
        }
        return segments;
    }

    private static boolean endsSentence(String word) {
        if (word == null) return false;
        return word.endsWith(".") || word.endsWith("!") || word.endsWith("?");
    }

    private static Map<String, Object> segment(double s, double e, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("s", round3(s));
        m.put("e", round3(e));
        m.put("text", text);
        return m;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    // ─── Edit config / aiMeta ──────────────────────────────

    /** Creates a manual suggestion (transcript studio passage -> clip). */
    @Transactional
    public Map<String, Object> createSuggestion(UUID jobId, double start, double end, String title) {
        VideoJob job = jobRepo.findById(jobId);
        if (job == null) throw new IllegalArgumentException("Job not found");
        double s = Math.max(0, start);
        double e = Math.max(s + 0.5, end);
        if (job.getDurationSeconds() != null && job.getDurationSeconds() > 0) e = Math.min(e, job.getDurationSeconds());
        ClipSuggestion cs = new ClipSuggestion();
        cs.setJob(job);
        cs.setStartTimeSeconds(s);
        cs.setEndTimeSeconds(e);
        String t = title == null || title.isBlank() ? "Manual clip" : title.trim();
        if (t.length() > 180) t = t.substring(0, 180);
        cs.setTitle(t);
        cs.setReason("Created manually from the transcript studio.");
        cs.setConfidenceScore(0.5);
        cs.setIsSelected(false);
        cs.setMomentScore(0.5);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("local", true);
        meta.put("virality", 50);
        meta.put("hook", 50);
        meta.put("flow", 50);
        meta.put("value", 50);
        meta.put("trend", 50);
        meta.put("hookText", t);
        meta.put("why", "Picked manually from the transcript.");
        meta.put("caption", t);
        meta.put("hashtags", List.of("#shorts"));
        try { cs.setAiMeta(mapper.writeValueAsString(meta)); }
        catch (Exception ex) { warn("[StudioService] Failed to serialize manual aiMeta: " + ex.getMessage()); }
        suggestionRepo.persist(cs);
        // force-load job for JSON conversion
        cs.setJob(job);
        return suggestionJson(cs);
    }

    @Transactional
    public Map<String, Object> saveEditConfig(UUID jobId, UUID suggestionId, String body) {
        VideoJob job = jobRepo.findById(jobId);
        ClipSuggestion s = suggestionRepo.findById(suggestionId);
        if (job == null || s == null || !s.getJob().getId().equals(jobId)) {
            throw new IllegalArgumentException("Suggestion not found for job");
        }
        String normalized = body == null || body.isBlank() ? "{}" : body.trim();
        // Validate it is a JSON object before persisting
        try {
            Map<String, Object> parsed = mapper.readValue(normalized, new TypeReference<>() {});
            normalized = mapper.writeValueAsString(parsed);
        } catch (Exception e) {
            throw new IllegalArgumentException("editConfig must be a JSON object: " + e.getMessage());
        }
        s.setEditConfig(normalized);
        suggestionRepo.persist(s);
        return Map.of("success", true, "suggestionId", suggestionId.toString());
    }

    @Transactional
    public void saveAiMeta(UUID jobId, UUID suggestionId, Map<String, Object> meta) {
        ClipSuggestion s = suggestionRepo.findById(suggestionId);
        if (s == null || !s.getJob().getId().equals(jobId)) {
            throw new IllegalArgumentException("Suggestion not found for job");
        }
        try {
            s.setAiMeta(mapper.writeValueAsString(meta));
            suggestionRepo.persist(s);
        } catch (Exception e) {
            error("[StudioService] Failed to persist aiMeta for " + suggestionId + ": " + e.getMessage(), e);
            throw new RuntimeException("Failed to persist AI metadata", e);
        }
    }

    public Map<String, Object> readJsonObject(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            Map<String, Object> m = mapper.readValue(json, new TypeReference<>() {});
            return m == null ? new LinkedHashMap<>() : m;
        } catch (Exception e) {
            warn("[StudioService] Ignoring invalid JSON object: " + e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    // ─── Assets ────────────────────────────────────────────

    @Transactional
    public JobAsset storeAsset(UUID jobId, String kind, String filename, String mime, InputStream data, long size) {
        VideoJob job = jobRepo.findById(jobId);
        if (job == null) throw new IllegalArgumentException("Job not found");
        String safeKind = normalizeAssetKind(kind);
        String safeName = sanitizeFilename(filename);
        JobAsset asset = new JobAsset();
        asset.setJob(job);
        asset.setKind(safeKind);
        asset.setFilename(safeName);
        asset.setStoredPath("");
        asset.setMime(mime);
        asset.setSize(size);
        assetRepo.persistAndFlush(asset);
        Path dir = config.getProjectAssetsPath(jobId);
        Path target = dir.resolve(asset.getId() + "_" + safeName);
        try {
            Files.createDirectories(dir);
            Files.copy(data, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            error("[StudioService] Failed to store asset " + safeName + " for job " + jobId + ": " + e.getMessage(), e);
            throw new RuntimeException("Failed to store asset: " + e.getMessage(), e);
        }
        asset.setStoredPath(target.toAbsolutePath().toString());
        try {
            if ("music".equals(safeKind) || "sfx".equals(safeKind)) {
                asset.setDurationSeconds(clippingService.getVideoDuration(target));
            }
        } catch (Exception e) {
            warn("[StudioService] Could not probe asset duration for " + safeName + ": " + e.getMessage());
        }
        assetRepo.persist(asset);
        info("[StudioService] Stored asset " + asset.getId() + " (" + safeKind + ", " + safeName + ") for job " + jobId);
        return asset;
    }

    public JobAsset findAsset(UUID jobId, UUID assetId) {
        JobAsset a = assetRepo.findById(assetId);
        if (a == null) return null;
        try {
            if (a.getJob() == null || !a.getJob().getId().equals(jobId)) return null;
        } catch (Exception e) {
            warn("[StudioService] Could not resolve asset job: " + e.getMessage());
            return null;
        }
        return a;
    }

    public List<JobAsset> assets(UUID jobId) {
        return assetRepo.findByJobId(jobId);
    }

    @Transactional
    public boolean deleteAsset(UUID jobId, UUID assetId) {
        JobAsset a = findAsset(jobId, assetId);
        if (a == null) return false;
        try {
            if (a.getStoredPath() != null) Files.deleteIfExists(Path.of(a.getStoredPath()));
        } catch (IOException e) {
            warn("[StudioService] Could not delete asset file " + a.getStoredPath() + ": " + e.getMessage());
        }
        assetRepo.delete(a);
        return true;
    }

    private static String normalizeAssetKind(String kind) {
        if (kind == null) return "broll";
        String k = kind.trim().toLowerCase(Locale.ROOT);
        return switch (k) {
            case "music", "broll", "logo", "sfx" -> k;
            default -> "broll";
        };
    }

    public static String sanitizeFilename(String filename) {
        if (filename == null || filename.isBlank()) return "asset";
        String name = Path.of(filename).getFileName().toString();
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (name.length() > 120) name = name.substring(name.length() - 120);
        return name.isBlank() ? "asset" : name;
    }

    // ─── Brand kits ────────────────────────────────────────

    public List<BrandKit> brandKits() {
        return brandRepo.findAllOrdered();
    }

    @Transactional
    public BrandKit saveBrandKit(UUID id, String name, String logoAssetId, Map<String, Object> configMap) {
        BrandKit kit = id != null ? brandRepo.findById(id) : null;
        if (kit == null) kit = new BrandKit();
        kit.setName(name == null || name.isBlank() ? "Brand" : name.trim());
        if (logoAssetId != null) kit.setLogoAssetId(logoAssetId);
        try {
            kit.setConfigJson(mapper.writeValueAsString(configMap == null ? Map.of() : configMap));
        } catch (Exception e) {
            error("[StudioService] Failed to serialize brand kit config: " + e.getMessage(), e);
            throw new RuntimeException("Invalid brand kit config", e);
        }
        brandRepo.persist(kit);
        return kit;
    }

    @Transactional
    public boolean deleteBrandKit(UUID id) {
        BrandKit kit = brandRepo.findById(id);
        if (kit == null) return false;
        brandRepo.delete(kit);
        return true;
    }

    @Transactional
    public String storeBrandLogo(String filename, InputStream data) {
        String safeName = sanitizeFilename(filename);
        String id = UUID.randomUUID().toString();
        Path dir = config.getBrandsPath();
        Path target = dir.resolve(id + "_" + safeName);
        try {
            Files.createDirectories(dir);
            Files.copy(data, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            error("[StudioService] Failed to store brand logo: " + e.getMessage(), e);
            throw new RuntimeException("Failed to store brand logo", e);
        }
        return id + "_" + safeName;
    }

    public Path findBrandLogo(String logoAssetId) {
        if (logoAssetId == null || logoAssetId.isBlank()) return null;
        Path p = config.getBrandsPath().resolve(sanitizeFilename(logoAssetId));
        return Files.exists(p) ? p : null;
    }

    public Map<String, Object> brandKitJsonPublic(BrandKit b) {
        return brandKitJson(b);
    }

    @Transactional
    public void deleteJobStudioData(UUID jobId) {
        renderRepo.deleteByJobId(jobId);
        assetRepo.deleteByJobId(jobId);
    }
}
