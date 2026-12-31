package com.openvideoclipper.service.studio;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.config.OvcConfig;
import com.openvideoclipper.entity.ClipSuggestion;
import com.openvideoclipper.entity.JobAsset;
import com.openvideoclipper.entity.RenderRecord;
import com.openvideoclipper.entity.VideoJob;
import com.openvideoclipper.repository.ClipSuggestionRepository;
import com.openvideoclipper.repository.RenderRecordRepository;
import com.openvideoclipper.repository.VideoJobRepository;
import com.openvideoclipper.service.StudioService;
import com.openvideoclipper.service.VideoClippingService;
import com.openvideoclipper.service.studio.StudioEditConfig.Piece;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;
import io.quarkus.arc.Arc;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Server-side native renderer (Track N): builds a plan with RenderCommandBuilder,
 * writes ASS captions + filter script, runs FFmpeg asynchronously, tracks
 * RenderRecord status/progress and exports MP4/WebM + SRT + cover PNG.
 */
@ApplicationScoped
public class RenderService {

    @Inject VideoJobRepository jobRepo;
    @Inject ClipSuggestionRepository suggestionRepo;
    @Inject RenderRecordRepository renderRepo;
    @Inject StudioService studioService;
    @Inject FaceTrackService faceTrackService;
    @Inject EmojiRenderService emojiRenderService;
    @Inject SfxLibrary sfxLibrary;
    @Inject HwAccelService hwAccelService;
    @Inject OvcConfig config;
    @Inject VideoClippingService clippingService;
    @Inject UserTransaction transaction;

    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<UUID, Integer> progressByRender = new ConcurrentHashMap<>();
    private final Map<UUID, String> stageByRender = new ConcurrentHashMap<>();
    private final Map<UUID, String> encoderByRender = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "ovc-render-worker");
        t.setDaemon(true);
        return t;
    });

    private static final Pattern FILLER = Pattern.compile("^(um+|uh+|uhm+|erm+|ah+|hmm+|mm+)[.,!?]*$",
        Pattern.CASE_INSENSITIVE);

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    // ─── Public API ────────────────────────────────────────

    public Map<String, Object> startRender(UUID jobId, UUID suggestionId, Map<String, Object> options) {
        UUID renderId;
        try {
            transaction.begin();
            VideoJob job = jobRepo.findById(jobId);
            ClipSuggestion sug = suggestionRepo.findById(suggestionId);
            if (job == null || sug == null || !sug.getJob().getId().equals(jobId)) {
                transaction.rollback();
                throw new IllegalArgumentException("Job or suggestion not found");
            }
            RenderRecord rec = new RenderRecord();
            rec.setJob(job);
            rec.setSuggestionId(suggestionId);
            rec.setStatus("QUEUED");
            rec.setProgress(0);
            rec.setFormat("mp4");
            rec.setResolution("1080p");
            renderRepo.persist(rec);
            transaction.commit();
            renderId = rec.getId();
            progressByRender.put(renderId, 0);
            stageByRender.put(renderId, "Queued");
            final UUID rid = renderId;
            executor.submit(() -> runRender(jobId, suggestionId, rid, options));
            return Map.of("renderId", rid.toString(), "status", "QUEUED", "suggestionId", suggestionId.toString());
        } catch (Exception e) {
            try {
                if (transaction.getStatus() != Status.STATUS_NO_TRANSACTION) transaction.rollback();
            } catch (Exception rollbackErr) {
                error("[RenderService] Rollback failed while starting render: " + rollbackErr.getMessage(), rollbackErr);
            }
            if (e instanceof IllegalArgumentException iae) throw iae;
            error("[RenderService] Failed to start render for job " + jobId + ": " + e.getMessage(), e);
            throw new RuntimeException("Failed to start render", e);
        }
    }

    public Map<String, Object> renderStatus(UUID renderId) {
        try {
            transaction.begin();
            RenderRecord rec = renderRepo.findById(renderId);
            Map<String, Object> out = rec == null ? null : recordMap(rec);
            transaction.commit();
            if (out == null) return null;
            Integer p = progressByRender.get(renderId);
            if (p != null) out.put("progress", p);
            String stage = stageByRender.get(renderId);
            if (stage != null) out.put("stage", stage);
            return out;
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[RenderService] Rollback failed in renderStatus: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[RenderService] renderStatus failed: " + e.getMessage(), e);
            return null;
        }
    }

    public List<Map<String, Object>> listRenders(UUID jobId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            transaction.begin();
            for (RenderRecord rec : renderRepo.findByJobId(jobId)) {
                Map<String, Object> m = recordMap(rec);
                Integer p = progressByRender.get(rec.getId());
                if (p != null) m.put("progress", p);
                out.add(m);
            }
            transaction.commit();
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[RenderService] Rollback failed in listRenders: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[RenderService] listRenders failed: " + e.getMessage(), e);
        }
        return out;
    }

    /** Loads a render record and returns a detached copy of its path fields; null if not found. */
    public RenderRecord findRenderDetached(UUID renderId) {
        try {
            transaction.begin();
            RenderRecord rec = renderRepo.findById(renderId);
            RenderRecord copy = null;
            if (rec != null) {
                copy = new RenderRecord();
                copy.setId(rec.getId());
                copy.setStatus(rec.getStatus());
                copy.setFormat(rec.getFormat());
                copy.setResolution(rec.getResolution());
                copy.setOutputPath(rec.getOutputPath());
                copy.setSrtPath(rec.getSrtPath());
                copy.setCoverPath(rec.getCoverPath());
                copy.setErrorMessage(rec.getErrorMessage());
                copy.setProgress(rec.getProgress());
                copy.setFileSize(rec.getFileSize());
            }
            transaction.commit();
            return copy;
        } catch (Exception e) {
            try { transaction.rollback(); } catch (Exception rollbackErr) {
                error("[RenderService] Rollback failed in findRenderDetached: " + rollbackErr.getMessage(), rollbackErr);
            }
            error("[RenderService] findRenderDetached failed: " + e.getMessage(), e);
            return null;
        }
    }

    private Map<String, Object> recordMap(RenderRecord rec) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rec.getId().toString());
        UUID jobId = null;
        try { if (rec.getJob() != null) jobId = rec.getJob().getId(); } catch (Exception e) { warn("[RenderService] job id read: " + e.getMessage()); }
        m.put("jobId", jobId == null ? null : jobId.toString());
        m.put("suggestionId", rec.getSuggestionId() == null ? null : rec.getSuggestionId().toString());
        m.put("status", rec.getStatus());
        m.put("progress", rec.getProgress());
        m.put("format", rec.getFormat());
        m.put("resolution", rec.getResolution());
        m.put("error", rec.getErrorMessage());
        m.put("fileSize", rec.getFileSize());
        boolean done = "COMPLETED".equals(rec.getStatus());
        m.put("downloadUrl", done ? "/api/renders/" + rec.getId() + "/download" : null);
        m.put("srtUrl", done && rec.getSrtPath() != null ? "/api/renders/" + rec.getId() + "/srt" : null);
        m.put("coverUrl", done && rec.getCoverPath() != null ? "/api/renders/" + rec.getId() + "/cover" : null);
        m.put("createdAt", rec.getCreatedAt() == null ? null : rec.getCreatedAt().toString());
        m.put("completedAt", rec.getCompletedAt() == null ? null : rec.getCompletedAt().toString());
        String encoder = encoderByRender.get(rec.getId());
        if (encoder != null) m.put("encoder", encoder);
        return m;
    }

    // ─── Render execution ──────────────────────────────────

    private void runRender(UUID jobId, UUID suggestionId, UUID renderId, Map<String, Object> options) {
        var rc = Arc.container().requestContext();
        rc.activate();
        Path workDir = null;
        try {
            progressByRender.put(renderId, 1);
            stageByRender.put(renderId, "Preparing");
            // Gather job data
            Map<String, Object> data = new HashMap<>();
            try {
                transaction.begin();
                VideoJob job = jobRepo.findById(jobId);
                ClipSuggestion sug = suggestionRepo.findById(suggestionId);
                if (job == null || sug == null) throw new IllegalStateException("Job or suggestion disappeared");
                RenderRecord rec = renderRepo.findById(renderId);
                rec.setStatus("RUNNING");
                rec.setStartedAt(Instant.now());
                renderRepo.persist(rec);

                String sourcePath = job.getFilePath();
                double jobDuration = job.getDurationSeconds() != null ? job.getDurationSeconds() : 0;
                Map<String, Object> media = studioService.mediaInfo(job);
                double sourceW = toDouble(media.get("width"), 1280);
                double sourceH = toDouble(media.get("height"), 720);
                List<WordTimestamp> words = studioService.wordsForJob(job);
                Map<String, Object> editMap = parseJsonMap(sug.getEditConfig());
                Map<String, Object> aiMap = parseJsonMap(sug.getAiMeta());
                double sugStart = sug.getStartTimeSeconds() != null ? sug.getStartTimeSeconds() : 0;
                double sugEnd = sug.getEndTimeSeconds() != null ? sug.getEndTimeSeconds() : Math.max(1, jobDuration);
                String title = sug.getTitle();

                Map<String, JobAsset> assetsById = new HashMap<>();
                JobAsset firstMusic = null;
                JobAsset firstLogo = null;
                for (JobAsset a : studioService.assets(jobId)) {
                    assetsById.put(a.getId().toString(), a);
                    if ("music".equals(a.getKind()) && firstMusic == null) firstMusic = a;
                    if ("logo".equals(a.getKind()) && firstLogo == null) firstLogo = a;
                }
                data.put("sourcePath", sourcePath);
                data.put("jobDuration", jobDuration);
                data.put("sourceW", sourceW);
                data.put("sourceH", sourceH);
                data.put("words", words);
                data.put("editMap", editMap);
                data.put("aiMap", aiMap);
                data.put("sugStart", sugStart);
                data.put("sugEnd", sugEnd);
                data.put("title", title);
                data.put("assets", assetsById);
                data.put("firstMusic", firstMusic);
                data.put("firstLogo", firstLogo);
                data.put("formatOverride", options != null ? options.get("format") : null);
                data.put("resolutionOverride", options != null ? options.get("resolution") : null);
                transaction.commit();
            } catch (Exception e) {
                try { transaction.rollback(); } catch (Exception rollbackErr) {
                    error("[RenderService] rollback failed: " + rollbackErr.getMessage(), rollbackErr);
                }
                throw e;
            }

            String sourcePathStr = (String) data.get("sourcePath");
            if (sourcePathStr == null || sourcePathStr.isBlank() || !Files.exists(Path.of(sourcePathStr))) {
                throw new IllegalStateException("Source video file not found for job " + jobId);
            }
            Path sourcePath = Path.of(sourcePathStr);
            double jobDuration = (Double) data.get("jobDuration");
            double sourceW = (Double) data.get("sourceW");
            double sourceH = (Double) data.get("sourceH");
            @SuppressWarnings("unchecked")
            List<WordTimestamp> words = (List<WordTimestamp>) data.get("words");
            @SuppressWarnings("unchecked")
            Map<String, Object> editMap = (Map<String, Object>) data.get("editMap");
            @SuppressWarnings("unchecked")
            Map<String, Object> aiMap = (Map<String, Object>) data.get("aiMap");
            double sugStart = (Double) data.get("sugStart");
            double sugEnd = (Double) data.get("sugEnd");
            String title = (String) data.get("title");
            @SuppressWarnings("unchecked")
            Map<String, JobAsset> assetsById = (Map<String, JobAsset>) data.get("assets");
            JobAsset firstMusic = (JobAsset) data.get("firstMusic");
            JobAsset firstLogo = (JobAsset) data.get("firstLogo");

            StudioEditConfig cfg = StudioEditConfig.fromMap(editMap);
            if (data.get("formatOverride") != null && !String.valueOf(data.get("formatOverride")).isBlank()) {
                String f = String.valueOf(data.get("formatOverride")).toLowerCase(Locale.ROOT);
                if (f.equals("mp4") || f.equals("webm")) cfg.format = f;
            }
            if (data.get("resolutionOverride") != null && !String.valueOf(data.get("resolutionOverride")).isBlank()) {
                String r = String.valueOf(data.get("resolutionOverride"));
                if (r.equals("1080p") || r.equals("720p")) cfg.resolution = r;
            }

            double clipStart = cfg.start >= 0 ? cfg.start : sugStart;
            double clipEnd = cfg.end > clipStart ? cfg.end : sugEnd;
            if (jobDuration > 0) {
                clipStart = Math.max(0, Math.min(clipStart, jobDuration - 0.2));
                clipEnd = Math.max(clipStart + 0.2, Math.min(clipEnd, jobDuration));
            }
            if (clipEnd <= clipStart) clipEnd = clipStart + 1.0;

            progressByRender.put(renderId, 5);
            stageByRender.put(renderId, "Building timeline");
            List<Piece> effectivePieces = buildEffectivePieces(cfg, clipStart, clipEnd, words);
            double totalOut = 0;
            for (Piece p : effectivePieces) totalOut += (p.end - p.start) / p.speed;
            if (totalOut <= 0.05) throw new IllegalStateException("Timeline has zero duration");

            int[] dims = cfg.targetSize();
            int W = dims[0], H = dims[1];

            // Map words onto output timeline
            List<AssSubtitleBuilder.Word> mappedWords = mapWordsToOutput(words, effectivePieces);

            // Face tracking (optional): continuous per-frame crop track for reframe,
            // plus split-screen boxes (manual > corner webcam > two-speaker clusters).
            String hookText = firstNonBlank(cfg.hookText, str(aiMap.get("hookText"), str(aiMap.get("hook_text"), title)));
            double cropLeft = 0.5;
            double cropTop = 0.5;
            List<AutoReframe.CropKeyframe> cropKeyframes = List.of();
            boolean splitLayout = "split".equals(cfg.layout);
            double sourceAspect = sourceW / Math.max(1, sourceH);
            double targetAspect = (double) W / Math.max(1, H);
            boolean needsCrop = Math.abs(sourceAspect - targetAspect) > 0.01;
            if (!config.isFaceTrackingEnabled()) {
                if (splitLayout) stageByRender.put(renderId, "Split layout (face tracking disabled)");
            } else if (splitLayout || (("auto".equals(cfg.layout) || "fill".equals(cfg.layout)) && needsCrop)) {
                progressByRender.put(renderId, 8);
                stageByRender.put(renderId, "Tracking faces");
                FaceTrackService.TrackResult track = faceTrackService.track(jobId, sourcePath);
                if ("center".equals(track.source()) || track.source() == null) {
                    stageByRender.put(renderId, "Center crop (face tracking unavailable)");
                }
                if (splitLayout) {
                    AutoReframe.SplitBoxes boxes = AutoReframe.splitBoxes(track, cfg);
                    cfg.camBox = boxes.cam();
                    cfg.gameBox = boxes.game();
                    info("[RenderService] Split layout boxes source=" + boxes.source()
                        + " cam=" + boxes.cam().x() + "," + boxes.cam().y() + "," + boxes.cam().w() + "," + boxes.cam().h()
                        + " game=" + boxes.game().x() + "," + boxes.game().y() + "," + boxes.game().w() + "," + boxes.game().h());
                } else if (track.hasSamples()) {
                    List<AutoReframe.CropKeyframe> kf = AutoReframe.cropKeyframes(
                        track.samples(), effectivePieces, sourceW, sourceH, W, H, 24);
                    if (!kf.isEmpty()) {
                        cropKeyframes = kf;
                        // fallback static center = average of keyframes (used only if expr unsupported)
                        double sl = 0, st = 0;
                        for (AutoReframe.CropKeyframe k : kf) { sl += k.left(); st += k.top(); }
                        cropLeft = clamp01(sl / kf.size());
                        cropTop = clamp01(st / kf.size());
                        stageByRender.put(renderId, "Tracked auto-reframe (" + kf.size() + " keyframes)");
                    }
                }
            }

            // Assets
            Path musicFile = null;
            if (cfg.music) {
                JobAsset musicAsset = cfg.musicAssetId != null && !cfg.musicAssetId.isBlank()
                    ? assetsById.get(cfg.musicAssetId) : firstMusic;
                if (musicAsset != null && musicAsset.getStoredPath() != null) {
                    Path mp = Path.of(musicAsset.getStoredPath());
                    if (Files.exists(mp)) musicFile = mp;
                }
            }
            Path logoFile = null;
            if (cfg.logoAssetId != null && !cfg.logoAssetId.isBlank()) {
                JobAsset la = assetsById.get(cfg.logoAssetId);
                if (la != null && la.getStoredPath() != null && Files.exists(Path.of(la.getStoredPath()))) {
                    logoFile = Path.of(la.getStoredPath());
                } else {
                    Path brandLogo = studioService.findBrandLogo(cfg.logoAssetId);
                    if (brandLogo != null) logoFile = brandLogo;
                }
            } else if (firstLogo != null && firstLogo.getStoredPath() != null) {
                Path lp = Path.of(firstLogo.getStoredPath());
                if (Files.exists(lp)) logoFile = lp;
            }
            Map<String, Path> overlayAssets = new HashMap<>();
            for (Map.Entry<String, JobAsset> e : assetsById.entrySet()) {
                if (e.getValue().getStoredPath() != null) {
                    Path p = Path.of(e.getValue().getStoredPath());
                    if (Files.exists(p)) overlayAssets.put(e.getKey(), p);
                }
            }

            progressByRender.put(renderId, 12);
            stageByRender.put(renderId, "Generating captions");
            workDir = config.getProjectRendersPath(jobId).resolve(renderId.toString());
            Files.createDirectories(workDir);

            // Extract bundled OFL fonts for libass fontsdir + drawtext fontfile.
            Map<String, Path> extractedFonts = NativeFonts.extractAll(workDir.resolve("fonts"));
            Map<String, String> bundledFontFiles = new HashMap<>();
            for (Map.Entry<String, Path> fe : extractedFonts.entrySet()) {
                bundledFontFiles.put(fe.getKey(),
                    workDir.relativize(fe.getValue()).toString().replace('\\', '/'));
            }
            if (extractedFonts.isEmpty()) {
                warn("[RenderService] No bundled caption fonts extracted; falling back to system fonts");
            }
            // Runtime self-calibration of libass font scale factors for this OS/font (cached).
            Map<String, Double> calibratedFontScales = FontCalibrator.calibrate(
                extractedFonts, workDir.resolve("fonts"), workDir, null);

            // ASS + SRT
            AssSubtitleBuilder.Options opt = new AssSubtitleBuilder.Options();
            opt.template = cfg.template;
            opt.hi = cfg.hi;
            opt.hi2 = cfg.hi2;
            opt.fg = cfg.fg;
            opt.pos = cfg.pos;
            opt.size = cfg.size;
            opt.upper = cfg.upper;
            opt.keywords = cfg.keywords;
            opt.emojis = cfg.emojis;
            opt.keywordList = !cfg.keywordList.isEmpty() ? cfg.keywordList : keywordListFromMeta(aiMap);
            opt.emojiMap = !cfg.emojiMap.isEmpty() ? cfg.emojiMap : emojiMapFromMeta(aiMap);
            opt.wordEdits = cfg.wordEdits;
            opt.hook = cfg.hook;
            opt.hookText = hookText;
            opt.cta = cfg.ctaOn;
            opt.ctaText = cfg.cta;
            opt.ctaColor = cfg.hi;
            opt.emojiAsOverlay = true;
            opt.fontScales = calibratedFontScales;
            AssSubtitleBuilder.Result ass = AssSubtitleBuilder.build(W, H, 0, totalOut, mappedWords, opt);
            List<RenderCommandBuilder.EmojiOverlay> emojiOverlays = new ArrayList<>();
            if (!ass.emojiCues().isEmpty()) {
                List<EmojiRenderService.RenderedEmoji> rendered =
                    emojiRenderService.render(ass.emojiCues(), workDir);
                if (rendered.size() == ass.emojiCues().size()) {
                    for (EmojiRenderService.RenderedEmoji r : rendered) {
                        emojiOverlays.add(new RenderCommandBuilder.EmojiOverlay(
                            r.png(), r.framePattern(), r.frameCount(), r.fps(),
                            r.start(), r.end(), r.centerX(), r.centerY(), r.width(), r.height()));
                    }
                } else {
                    // Pillow/color emoji unavailable: rebuild ASS with glyph emoji fallback.
                    opt.emojiAsOverlay = false;
                    ass = AssSubtitleBuilder.build(W, H, 0, totalOut, mappedWords, opt);
                }
            }
            Files.writeString(workDir.resolve("captions.ass"), ass.ass(), StandardCharsets.UTF_8);
            Files.writeString(workDir.resolve("captions.srt"), ass.srt(), StandardCharsets.UTF_8);

            // Scheduled SFX patterns (pop/ding/whoosh/impact)
            Map<String, Path> sfxFiles = new HashMap<>();
            Path pop = sfxLibrary.popFile();
            Path ding = sfxLibrary.dingFile();
            Path whoosh = sfxLibrary.whooshFile();
            Path impact = sfxLibrary.impactFile();
            if (pop != null) sfxFiles.put("pop", pop);
            if (ding != null) sfxFiles.put("ding", ding);
            if (whoosh != null) sfxFiles.put("whoosh", whoosh);
            if (impact != null) sfxFiles.put("impact", impact);
            List<SfxScheduler.Cue> sfxCues = SfxScheduler.plan(words, effectivePieces,
                opt.keywordList, cfg.sfxLevel, cfg.hook, totalOut);

            // Smart zoom: punch-ins on keyword lines + stepped zoom cuts on jump cuts.
            List<SmartZoom.ZoomEvent> zoomEvents = SmartZoom.plan(mappedWords, opt.keywordList, cfg.keywords,
                cfg.zoomStyle, cfg.zoomIntensity, totalOut, SmartZoom.cutTimes(effectivePieces),
                AssSubtitleBuilder.templateWordLimit(cfg.template));
            if (!zoomEvents.isEmpty()) {
                info("[RenderService] Smart zoom events for render " + renderId + ": style=" + cfg.zoomStyle
                    + " intensity=" + cfg.zoomIntensity + "% count=" + zoomEvents.size());
            }

            // B-roll image dimensions for aspect ratio / Ken Burns sizing
            Map<String, int[]> assetDims = new HashMap<>();
            for (Map.Entry<String, Path> e : overlayAssets.entrySet()) {
                String name = e.getValue().getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg")
                        || name.endsWith(".webp") || name.endsWith(".gif") || name.endsWith(".bmp")) {
                    try {
                        java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(e.getValue().toFile());
                        if (img != null) assetDims.put(e.getKey(), new int[]{img.getWidth(), img.getHeight()});
                    } catch (Exception imgErr) {
                        warn("[RenderService] Could not read image dimensions for " + name + ": " + imgErr.getMessage());
                    }
                }
            }

            RenderCommandBuilder.Input in = new RenderCommandBuilder.Input();
            in.cfg = cfg;
            in.sourceVideo = sourcePath;
            String ext = "webm".equalsIgnoreCase(cfg.format) ? "webm" : "mp4";
            Path output = workDir.resolve("render." + ext);
            in.output = output;
            in.musicFile = musicFile;
            in.logoFile = logoFile;
            in.assets = overlayAssets;
            in.assetDimensions = assetDims;
            in.sfxFiles = sfxFiles;
            in.sfxCues = sfxCues;
            in.pieces = effectivePieces;
            in.totalDuration = totalOut;
            in.hasAudio = hasAudioStream(sourcePath);
            in.sourceWidth = sourceW;
            in.sourceHeight = sourceH;
            in.cropLeftFraction = cropLeft;
            in.cropTopFraction = cropTop;
            in.cropKeyframes = cropKeyframes;
            in.assFileName = "captions.ass";
            in.assFontsDir = extractedFonts.isEmpty() ? "" : "fonts";
            in.fontFiles = bundledFontFiles;
            in.emojiOverlays = emojiOverlays;
            in.filterFileName = "filter.txt";
            in.hookText = hookText;
            in.ctaText = cfg.cta;
            in.progressColor = cfg.hi != null ? cfg.hi : "#ffd600";
            in.zoomEvents = zoomEvents;

            // Hardware acceleration selection + runtime fallback chain (MP4/H.264 only).
            List<HwAccelProvider> renderChain = List.of(HwAccelProvider.NONE);
            if ("webm".equalsIgnoreCase(cfg.format)) {
                info("[RenderService] Render " + renderId + ": WebM/VP9 output uses software encoding; hardware H.264 skipped");
            } else {
                HwAccelProvider.Selection sel = hwAccelService.select(config.getRenderHwAccel());
                renderChain = sel.chain();
                info("[RenderService] Render " + renderId + " hardware acceleration config=" + sel.requestedMode()
                    + " os=" + hwAccelService.osName() + " active=" + sel.active().configValue()
                    + " chain=" + sel.chain().stream().map(HwAccelProvider::configValue).toList());
            }
            List<HwAccelProvider.Attempt> attempts = HwAccelProvider.attempts(renderChain);

            progressByRender.put(renderId, 15);
            boolean ok = false;
            HwAccelProvider.Attempt usedAttempt = null;
            String finalErr = "FFmpeg render failed";
            int attemptNo = 0;
            for (HwAccelProvider.Attempt attempt : attempts) {
                HwAccelProvider provider = attempt.provider();
                in.hwAccelProvider = provider;
                in.useHwDecode = attempt.useHwDecode();
                in.vaapiDevice = hwAccelService.vaapiDevice();
                RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
                Files.writeString(workDir.resolve("filter.txt"), plan.filterScript(), StandardCharsets.UTF_8);
                String label = provider == HwAccelProvider.NONE
                    ? "libx264"
                    : provider.encoder() + (attempt.useHwDecode() ? " + hardware decode" : " + software decode");
                String encoderTag = provider == HwAccelProvider.NONE
                    ? "libx264"
                    : provider.encoder() + (attempt.useHwDecode() ? "+hwdecode" : "");
                encoderByRender.put(renderId, encoderTag);
                stageByRender.put(renderId, "Rendering video · " + label);
                info("[RenderService] Render " + renderId + " encode attempt " + (++attemptNo) + ": " + label);
                if (runFfmpeg(renderId, workDir, plan, totalOut)) {
                    ok = true;
                    usedAttempt = attempt;
                    break;
                }
                String err = lastError.getOrDefault(renderId, "FFmpeg render failed");
                if (provider != HwAccelProvider.NONE) {
                    if (attempt.useHwDecode()) {
                        warn("[RenderService] Hardware decode failed for " + provider.encoder() + " on render "
                            + renderId + " — retrying software decode: " + abbreviate(err, 300));
                    } else {
                        warn("[RenderService] Hardware encode failed for " + provider.encoder() + " on render "
                            + renderId + " — trying next fallback: " + abbreviate(err, 300));
                    }
                } else {
                    finalErr = err;
                }
            }
            if (!ok || usedAttempt == null) {
                throw new IllegalStateException(finalErr);
            }
            String usedTag = usedAttempt.provider() == HwAccelProvider.NONE
                ? "libx264"
                : usedAttempt.provider().encoder() + (usedAttempt.useHwDecode() ? "+hwdecode" : "");
            encoderByRender.put(renderId, usedTag);
            if (usedAttempt.provider() != renderChain.get(0)) {
                warn("[RenderService] Render " + renderId + " fell back to " + usedTag
                    + " (preferred " + renderChain.get(0).configValue() + " failed)");
            } else {
                info("[RenderService] Render " + renderId + " encoded with " + usedTag);
            }

            // Cover PNG
            progressByRender.put(renderId, 96);
            stageByRender.put(renderId, "Writing cover");
            Path cover = workDir.resolve("cover.png");
            createCover(output, cover, Math.min(1.0, totalOut / 2.0));

            long size = Files.exists(output) ? Files.size(output) : 0;
            // Mark completed
            try {
                transaction.begin();
                RenderRecord rec = renderRepo.findById(renderId);
                if (rec != null) {
                    rec.setStatus("COMPLETED");
                    rec.setProgress(100);
                    rec.setOutputPath(output.toAbsolutePath().toString());
                    rec.setSrtPath(Files.exists(workDir.resolve("captions.srt"))
                        ? workDir.resolve("captions.srt").toAbsolutePath().toString() : null);
                    rec.setCoverPath(Files.exists(cover) ? cover.toAbsolutePath().toString() : null);
                    rec.setFileSize(size);
                    rec.setFormat(ext);
                    rec.setResolution(cfg.resolution);
                    rec.setCompletedAt(Instant.now());
                    renderRepo.persist(rec);
                }
                transaction.commit();
            } catch (Exception e) {
                try { transaction.rollback(); } catch (Exception rollbackErr) {
                    error("[RenderService] rollback failed: " + rollbackErr.getMessage(), rollbackErr);
                }
                error("[RenderService] Failed to persist completed render " + renderId + ": " + e.getMessage(), e);
            }
            progressByRender.put(renderId, 100);
            stageByRender.put(renderId, "Done");
            info("[RenderService] Render " + renderId + " completed (" + size + " bytes, " + ext + ")");
        } catch (Exception e) {
            error("[RenderService] Render " + renderId + " failed: " + e.getMessage(), e);
            progressByRender.put(renderId, 0);
            stageByRender.put(renderId, "Failed");
            try {
                transaction.begin();
                RenderRecord rec = renderRepo.findById(renderId);
                if (rec != null) {
                    rec.setStatus("FAILED");
                    rec.setErrorMessage(abbreviate(e.getMessage() == null ? e.toString() : e.getMessage(), 1900));
                    rec.setCompletedAt(Instant.now());
                    renderRepo.persist(rec);
                }
                transaction.commit();
            } catch (Exception ex) {
                try { transaction.rollback(); } catch (Exception rollbackErr) {
                    error("[RenderService] rollback failed: " + rollbackErr.getMessage(), rollbackErr);
                }
                error("[RenderService] Failed to mark render FAILED: " + ex.getMessage(), ex);
            }
        } finally {
            try { rc.terminate(); } catch (Exception e) { warn("[RenderService] request context terminate: " + e.getMessage()); }
        }
    }

    private final Map<UUID, String> lastError = new ConcurrentHashMap<>();

    private boolean runFfmpeg(UUID renderId, Path workDir, RenderCommandBuilder.Plan plan, double totalOut) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(plan.args());
            pb.directory(workDir.toFile());
            pb.redirectErrorStream(true);
            p = pb.start();
            StringBuilder tail = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("out_time_us=") || line.startsWith("out_time_ms=")) {
                        String val = line.substring(line.indexOf('=') + 1).trim();
                        try {
                            double sec = Long.parseLong(val) / 1_000_000.0;
                            int pct = (int) Math.max(15, Math.min(95, 15 + (sec / Math.max(0.1, totalOut)) * 78));
                            progressByRender.put(renderId, pct);
                        } catch (NumberFormatException ignored) { /* partial line value */ }
                    } else if (line.startsWith("time=")) {
                        // optional progress line
                    } else if (line.contains("Error") || line.contains("Invalid") || line.contains("error")) {
                        tail.append(line).append('\n');
                        if (tail.length() > 4000) tail.delete(0, tail.length() - 4000);
                    }
                }
            }
            boolean done = p.waitFor(30, java.util.concurrent.TimeUnit.MINUTES);
            if (!done) {
                p.destroyForcibly();
                lastError.put(renderId, "FFmpeg render timed out");
                return false;
            }
            if (p.exitValue() != 0) {
                String msg = tail.toString().trim();
                if (msg.isEmpty()) msg = "FFmpeg exited with code " + p.exitValue();
                lastError.put(renderId, "FFmpeg render failed: " + abbreviate(msg, 1500));
                error("[RenderService] " + lastError.get(renderId));
                return false;
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (p != null && p.isAlive()) p.destroyForcibly();
            lastError.put(renderId, "Render interrupted");
            return false;
        } catch (IOException e) {
            error("[RenderService] FFmpeg start failed: " + e.getMessage(), e);
            lastError.put(renderId, "FFmpeg start failed: " + e.getMessage());
            return false;
        }
    }

    private void createCover(Path video, Path cover, double atSeconds) {
        try {
            ProcessBuilder pb = new ProcessBuilder("ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                "-ss", String.format(Locale.ROOT, "%.3f", Math.max(0, atSeconds)),
                "-i", video.toAbsolutePath().toString(),
                "-frames:v", "1", "-update", "1",
                cover.toAbsolutePath().toString());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line).append('\n');
            }
            boolean done = p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) p.destroyForcibly();
            else if (p.exitValue() != 0) warn("[RenderService] Cover generation failed: " + out.toString().trim());
        } catch (Exception e) {
            warn("[RenderService] Cover generation error: " + e.getMessage());
        }
    }

    private boolean hasAudioStream(Path video) {
        try {
            ProcessBuilder pb = new ProcessBuilder("ffprobe", "-v", "error", "-select_streams", "a",
                "-show_entries", "stream=index", "-of", "csv=p=0", video.toAbsolutePath().toString());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line.trim());
            }
            boolean done = p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) { p.destroyForcibly(); return true; }
            return !out.toString().isBlank();
        } catch (Exception e) {
            warn("[RenderService] Audio stream probe failed (assuming audio present): " + e.getMessage());
            return true;
        }
    }

    // ─── Timeline helpers (pure-ish, unit-testable) ────────

    public static List<Piece> buildEffectivePieces(StudioEditConfig cfg, double clipStart, double clipEnd,
                                                   List<WordTimestamp> words) {
        List<Piece> base = new ArrayList<>();
        if (cfg.pieces != null && !cfg.pieces.isEmpty()) {
            for (Piece p : cfg.pieces) {
                double s = Math.max(clipStart, Math.min(p.start, clipEnd));
                double e = Math.max(clipStart, Math.min(p.end, clipEnd));
                if (e - s > 0.05) {
                    base.add(new Piece(s, e, Math.max(0.5, Math.min(3.0, p.speed)), p.volume));
                }
            }
        }
        if (base.isEmpty()) base.add(new Piece(clipStart, clipEnd, 1.0, 1.0));
        if (!cfg.cutPauses || words == null || words.isEmpty()) return base;

        // Build cut intervals: silence gaps > 0.65s and optional filler words
        List<double[]> cuts = new ArrayList<>();
        List<WordTimestamp> inRange = new ArrayList<>();
        for (WordTimestamp w : words) {
            double mid = (w.start() + w.end()) / 2.0;
            if (mid >= clipStart && mid <= clipEnd) inRange.add(w);
        }
        inRange.sort(Comparator.comparingDouble(WordTimestamp::start));
        for (int i = 1; i < inRange.size(); i++) {
            double prevEnd = inRange.get(i - 1).end();
            double nextStart = inRange.get(i).start();
            double gap = nextStart - prevEnd;
            if (gap > 0.65) {
                cuts.add(new double[]{prevEnd + 0.12, nextStart - 0.04});
            }
        }
        if (cfg.filler) {
            for (WordTimestamp w : inRange) {
                if (FILLER.matcher(w.word() == null ? "" : w.word()).matches()) {
                    cuts.add(new double[]{w.start() - 0.02, w.end() + 0.02});
                }
            }
        }
        if (cuts.isEmpty()) return base;
        cuts.sort(Comparator.comparingDouble(a -> a[0]));

        List<Piece> result = new ArrayList<>();
        for (Piece p : base) {
            List<double[]> segs = new ArrayList<>();
            segs.add(new double[]{p.start, p.end});
            for (double[] cut : cuts) {
                List<double[]> next = new ArrayList<>();
                for (double[] seg : segs) {
                    if (cut[1] <= seg[0] || cut[0] >= seg[1]) {
                        next.add(seg);
                        continue;
                    }
                    if (cut[0] > seg[0] + 0.05) next.add(new double[]{seg[0], cut[0]});
                    if (cut[1] < seg[1] - 0.05) next.add(new double[]{cut[1], seg[1]});
                }
                segs = next;
            }
            for (double[] seg : segs) {
                if (seg[1] - seg[0] >= 0.15) {
                    result.add(new Piece(seg[0], seg[1], p.speed, p.volume));
                }
            }
        }
        if (result.isEmpty()) return base;
        // Cap cut count so filter graphs stay tractable
        if (result.size() > 30) {
            List<Piece> merged = new ArrayList<>();
            for (Piece p : result) {
                if (!merged.isEmpty()) {
                    Piece last = merged.get(merged.size() - 1);
                    if (last.speed == p.speed && p.start - last.end < 0.4) {
                        last.end = p.end;
                        continue;
                    }
                }
                merged.add(new Piece(p.start, p.end, p.speed, p.volume));
                if (merged.size() >= 30) break;
            }
            return merged;
        }
        return result;
    }

    public static List<AssSubtitleBuilder.Word> mapWordsToOutput(List<WordTimestamp> words, List<Piece> pieces) {
        List<AssSubtitleBuilder.Word> out = new ArrayList<>();
        if (words == null || pieces == null) return out;
        double acc = 0;
        for (Piece p : pieces) {
            double speed = Math.max(0.5, Math.min(3.0, p.speed));
            for (int wi = 0; wi < words.size(); wi++) {
                WordTimestamp w = words.get(wi);
                double mid = (w.start() + w.end()) / 2.0;
                if (mid < p.start || mid > p.end) continue;
                double ws = Math.max(w.start(), p.start);
                double we = Math.min(w.end(), p.end);
                double os = acc + (ws - p.start) / speed;
                double oe = acc + (Math.max(we, ws + 0.04) - p.start) / speed;
                out.add(new AssSubtitleBuilder.Word(w.word(), os, Math.max(oe, os + 0.04), wi));
            }
            acc += (p.end - p.start) / speed;
        }
        out.sort(Comparator.comparingDouble(AssSubtitleBuilder.Word::start));
        return out;
    }

    // ─── JSON helpers ──────────────────────────────────────

    private Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            Map<String, Object> m = mapper.readValue(json, new TypeReference<>() {});
            return m == null ? new LinkedHashMap<>() : m;
        } catch (Exception e) {
            warn("[RenderService] Ignoring invalid edit/ai JSON: " + e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> keywordListFromMeta(Map<String, Object> aiMap) {
        Object kw = aiMap.get("keywords");
        if (kw instanceof List<?> l) {
            List<String> out = new ArrayList<>();
            for (Object o : l) if (o != null) out.add(String.valueOf(o));
            return out;
        }
        return List.of();
    }

    private static Map<String, String> emojiMapFromMeta(Map<String, Object> aiMap) {
        Map<String, String> out = new LinkedHashMap<>();
        Object em = aiMap.get("emojis");
        if (em instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) {
                    Object word = m.get("word");
                    Object emoji = m.get("emoji");
                    if (word != null && emoji != null) {
                        out.put(String.valueOf(word).toLowerCase(Locale.ROOT), String.valueOf(emoji));
                    }
                }
            }
        }
        return out;
    }

    private static String firstNonBlank(String... vals) {
        for (String v : vals) if (v != null && !v.isBlank()) return v;
        return "";
    }

    private static String str(Object v, String def) {
        return v == null ? def : String.valueOf(v);
    }

    private static double toDouble(Object v, double def) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s); } catch (NumberFormatException ignored) { return def; }
        }
        return def;
    }

    private static double clamp01(double v) { return Math.max(0, Math.min(1, v)); }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
