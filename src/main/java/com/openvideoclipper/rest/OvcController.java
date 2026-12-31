package com.openvideoclipper.rest;

import com.openvideoclipper.config.BionicModelSuggestions;
import com.openvideoclipper.config.OvcConfig;
import com.openvideoclipper.entity.*;
import com.openvideoclipper.processing.JobExecutionManager;
import com.openvideoclipper.repository.AnalysisEventRepository;
import com.openvideoclipper.repository.ClipRepository;
import com.openvideoclipper.repository.SceneBoundaryRepository;
import com.openvideoclipper.repository.TranscriptionChunkRepository;
import com.openvideoclipper.service.*;
import com.openvideoclipper.service.studio.HwAccelProvider;
import com.openvideoclipper.service.studio.HwAccelService;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;
import com.openvideoclipper.service.transcription.TranscriptionService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.qute.Location;
import io.quarkus.qute.Template;
import io.quarkus.qute.TemplateInstance;
import jakarta.inject.Inject;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;

import java.io.BufferedWriter;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import java.util.UUID;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;
import static com.openvideoclipper.utils.LogUtil.error;

@Path("/")
@Produces(MediaType.TEXT_HTML)
public class OvcController {

    @Inject
    @Location("index.html")
    Template index;

    @Inject
    @Location("setup.html")
    Template setup;

    @Inject
    @Location("upload.html")
    Template upload;

    @Inject
    @Location("suggestions.html")
    Template suggestions;

    @Inject
    @Location("results.html")
    Template results;

    @Inject
    @Location("jobDetail.html")
    Template jobDetail;

    @Inject
    @Location("fragments/prereqCheck.html")
    Template fragmentsPrereqCheck;

    @Inject
    @Location("fragments/statusBar.html")
    Template fragmentsStatusBar;

    @Inject
    @Location("fragments/suggestionCard.html")
    Template fragmentsSuggestionCard;

    @Inject
    OvcConfig config;

    @Inject
    SetupService setupService;

    @Inject
    PrerequisiteService prereqService;

    @Inject
    HwAccelService hwAccelService;

    @Inject
    VideoService videoService;

    @Inject
    VideoClippingService clippingService;

    @Inject
    TranscriptionService transcriptionService;

    @Inject
    JobExecutionManager executionManager;

    private final ObjectMapper mapper = new ObjectMapper();

    @Inject
    @Location("storageTreeFragment.html")
    Template storageTreeFragment;

    @Inject
    @Location("transcription.html")
    Template transcription;

    @Inject
    @Location("selectVideo.html")
    Template selectVideo;

    @Inject
    @Location("relocateVideo.html")
    Template relocateVideo;

    @Inject
    @Location("settings.html")
    Template settingsTemplate;

    @Inject
    @Location("fragments/browseFilesFragment.html")
    Template browseFilesFragment;

    @Inject
    @Location("timeline.html")
    Template timeline;

    @Inject
    @Location("moments.html")
    Template moments;

    @Inject
    @Location("fragments/momentRow.html")
    Template fragmentsMomentRow;

    @Inject
    @Location("notFound.html")
    Template notFoundTemplate;

    @Inject
    ClipRepository clipRepo;

    @Inject
    TranscriptionChunkRepository chunkRepo;

    @Inject
    SceneBoundaryRepository sceneRepo;

    @Inject
    AnalysisEventRepository analysisEventRepo;

    @Inject
    MomentScoringService momentScoringService;

    @Inject
    LlmModelService llmModelService;

    @Inject
    SettingsService settingsService;

    @Inject
    StorageBrowseService storageBrowseService;

    @Inject
    SubtitleImportService subtitleImportService;

    // ─── Routes ───────────────────────────────────────────

    @GET
    public String home() {
        if (!setupService.isConfigured()) {
            return withLlmModelData(setup
                .data("pageTitle", "Clippy - Setup")
                .data("config", config)
                .data("providerOptions", transcriptionService.getAllProviders())
                .data("hwAccelStatus", hwAccelService.status(config.getRenderHwAccel()))
                .data("prereqs", prereqService.checkAll()))
                .render();
        }
        return index
            .data("pageTitle", "Clippy")
            .data("jobs", videoService.getAllJobs())
            .render();
    }

    @GET
    @Path("setup")
    public String setupPage() {
        return withLlmModelData(setup
            .data("pageTitle", "Clippy - Setup")
            .data("config", config)
            .data("providerOptions", transcriptionService.getAllProviders())
            .data("hwAccelStatus", hwAccelService.status(config.getRenderHwAccel()))
            .data("prereqs", prereqService.checkAll()))
            .render();
    }

    private TemplateInstance withLlmModelData(TemplateInstance instance) {
        boolean bionic = config.isBionicProvider();
        List<String> ollamaModels = bionic ? List.of() : settingsService.fetchOllamaModels();
        List<String> bionicModels = bionic ? settingsService.fetchBionicModels() : List.of();
        return instance
            .data("ollamaModels", ollamaModels)
            .data("bionicModels", bionicModels)
            .data("bionicAnalysisModels", BionicModelSuggestions.orderModels(bionicModels, BionicModelSuggestions.ANALYSIS))
            .data("bionicRefinementModels", BionicModelSuggestions.orderModels(bionicModels, BionicModelSuggestions.REFINEMENT))
            .data("bionicVisionModels", BionicModelSuggestions.orderModels(bionicModels, BionicModelSuggestions.VISION))
            .data("bionicAnalysisSuggestions", BionicModelSuggestions.ANALYSIS)
            .data("bionicRefinementSuggestions", BionicModelSuggestions.REFINEMENT)
            .data("bionicVisionSuggestions", BionicModelSuggestions.VISION);
    }

    @POST
    @Path("setup")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response saveSetup(
        @FormParam("storagePath") String storagePath,
        @FormParam("llmProvider") String llmProvider,
        @FormParam("ollamaUrl") String ollamaUrl,
        @FormParam("ollamaModel") String ollamaModel,
        @FormParam("analysisModel") String analysisModel,
        @FormParam("refinementModel") String refinementModel,
        @FormParam("visionModel") String visionModel,
        @FormParam("bionicUrl") String bionicUrl,
        @FormParam("bionicApiKey") String bionicApiKey,
        @FormParam("bionicModel") String bionicModel,
        @FormParam("bionicAnalysisModel") String bionicAnalysisModel,
        @FormParam("bionicRefinementModel") String bionicRefinementModel,
        @FormParam("bionicVisionModel") String bionicVisionModel,
        @FormParam("audioEventsEnabled") String audioEventsEnabled,
        @FormParam("audioEventsModel") String audioEventsModel,
        @FormParam("audioEventsThreshold") String audioEventsThreshold,
        @FormParam("audioEventsMinDuration") String audioEventsMinDuration,
        @FormParam("audioEventsMergeGap") String audioEventsMergeGap,
        @FormParam("faceTrackingEnabled") String faceTrackingEnabled,
        @FormParam("renderHwAccel") String renderHwAccel,
        @FormParam("provider") String provider
    ) {
        if (storagePath == null || storagePath.isBlank()) {
            storagePath = config.getStoragePath().toString();
        }
        setupService.saveConfig(
            storagePath,
            ollamaUrl != null && !ollamaUrl.isBlank() ? ollamaUrl : "http://localhost:11434",
            ollamaModel != null && !ollamaModel.isBlank() ? ollamaModel : "qwen2.5",
            provider != null && !provider.isBlank() ? provider : "parakeet",
            llmProvider != null && !llmProvider.isBlank() ? llmProvider : config.getLlmProvider(),
            bionicUrl != null && !bionicUrl.isBlank() ? bionicUrl : config.getBionicUrl(),
            bionicApiKey != null ? bionicApiKey : config.getBionicApiKey(),
            bionicModel != null ? bionicModel : config.getBionicModel(),
            analysisModel != null && !analysisModel.isBlank() ? analysisModel : config.getAnalysisModel(),
            refinementModel != null ? refinementModel : config.getRefinementModel(),
            visionModel != null && !visionModel.isBlank() ? visionModel : config.getVisionModel(),
            bionicAnalysisModel != null && !bionicAnalysisModel.isBlank()
                ? bionicAnalysisModel : config.getBionicAnalysisModel(),
            bionicRefinementModel != null ? bionicRefinementModel : config.getBionicRefinementModel(),
            bionicVisionModel != null && !bionicVisionModel.isBlank()
                ? bionicVisionModel : config.getBionicVisionModel(),
            Boolean.parseBoolean(audioEventsEnabled),
            audioEventsModel != null && !audioEventsModel.isBlank()
                ? audioEventsModel : config.getAudioEventsModel(),
            parseOrDefault(audioEventsThreshold, config.getAudioEventsThreshold()),
            parseOrDefault(audioEventsMinDuration, config.getAudioEventsMinDuration()),
            parseOrDefault(audioEventsMergeGap, config.getAudioEventsMergeGap()),
            Boolean.parseBoolean(faceTrackingEnabled),
            renderHwAccel != null && !renderHwAccel.isBlank() ? renderHwAccel : config.getRenderHwAccel()
        );
        return Response.seeOther(URI.create("/")).build();
    }

    @GET
    @Path("setup/check/{id}")
    public String checkPrereq(@PathParam("id") String id) {
        PrerequisiteService.Prerequisite result = switch (id) {
            case "python" -> prereqService.checkPython();
            case "ffmpeg" -> prereqService.checkFfmpeg();
            case "torch" -> prereqService.checkTorch();
            case "transformers" -> prereqService.checkTransformers();
            case "soundfile" -> prereqService.checkSoundfile();
            case "audio-events" -> prereqService.checkAudioEvents();
            case "face-tracking" -> prereqService.checkFaceTracking();
            case "pillow" -> prereqService.checkPillow();
            case "hw-accel" -> prereqService.checkHardwareAccel();
            default -> new PrerequisiteService.Prerequisite(id, id, false, null, "Unknown");
        };
        return fragmentsPrereqCheck
            .data("prereq", result)
            .render();
    }

    @POST
    @Path("setup/test-models")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public String testModels(
            @FormParam("provider") String provider,
            @FormParam("ollamaUrl") String ollamaUrl,
            @FormParam("bionicUrl") String bionicUrl,
            @FormParam("bionicApiKey") String bionicApiKey,
            @FormParam("selectedModel") String selectedModel) {
        String normalized = OvcConfig.normalizeLlmProvider(provider);
        String url = "bionic".equals(normalized) ? bionicUrl : ollamaUrl;
        String key = "bionic".equals(normalized) ? bionicApiKey : null;
        return buildModelOptions(normalized, url, key, selectedModel);
    }

    /** Backwards-compatible alias for the old Ollama-only endpoint. */
    @POST
    @Path("setup/test-ollama")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public String testOllama(@FormParam("ollamaUrl") String ollamaUrl) {
        return buildModelOptions("ollama", ollamaUrl, null, null);
    }

    private String buildModelOptions(String provider, String url, String apiKey, String selectedModel) {
        String normalized = OvcConfig.normalizeLlmProvider(provider);
        List<String> models = llmModelService.fetchModels(normalized, url, apiKey);
        if (models.isEmpty()) {
            return "<option value=\"\" disabled>No models found - check URL</option>";
        }
        if ("bionic".equals(normalized)) {
            models = BionicModelSuggestions.orderModels(models, BionicModelSuggestions.ANALYSIS);
        }
        String preferred = selectedModel;
        if (preferred == null || preferred.isBlank()) {
            preferred = "bionic".equals(normalized) ? config.getBionicAnalysisModel() : config.getOllamaModel();
        }
        StringBuilder sb = new StringBuilder("<option value=\"\">-- Select model --</option>");
        for (String m : models) {
            String escaped = escapeHtml(m);
            sb.append("<option value=\"").append(escaped).append("\" ")
              .append(m.equals(preferred) ? "selected " : "")
              .append(">").append(escaped).append("</option>");
        }
        return sb.toString();
    }

    @GET
    @Path("setup/browse")
    @Produces(MediaType.TEXT_HTML)
    public String browseStorage(
            @QueryParam("path") String path,
            @QueryParam("currentPath") String currentPath) {
        String resolvedPath = resolveBrowsePath(path, currentPath, config.getStoragePath().toString());
        List<DirEntry> entries = storageBrowseService.browse(resolvedPath);
        return storageTreeFragment
            .data("entries", entries)
            .data("currentPath", resolvedPath)
            .render();
    }

    private String resolveBrowsePath(String path, String currentPath, String fallback) {
        if (path == null || path.isBlank()) {
            return fallback;
        }
        if ("~".equals(path)) {
            return System.getProperty("user.home", fallback);
        }
        if ("..".equals(path)) {
            if (currentPath == null || currentPath.isBlank()) {
                return fallback;
            }
            java.nio.file.Path parent = null;
            try {
                parent = Paths.get(currentPath).toAbsolutePath().normalize().getParent();
            } catch (Exception e) {
                warn("[OvcController] Invalid currentPath for browsing: " + currentPath + " - " + e.getMessage());
            }
            return parent != null ? parent.toString() : currentPath;
        }
        return path;
    }

    @POST
    @Path("setup/select-storage")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.TEXT_HTML)
    public String selectStorage(@FormParam("path") String path) {
        if (path == null || path.isBlank()) {
            return "<input class=\"input is-danger\" type=\"text\" name=\"storagePath\" value=\"Access denied\" readonly>";
        }
        java.nio.file.Path p;
        try {
            p = Paths.get(path).toAbsolutePath().normalize();
        } catch (Exception e) {
            warn("[OvcController] Invalid storage path supplied: " + path + " - " + e.getMessage());
            return "<input class=\"input is-danger\" type=\"text\" name=\"storagePath\" value=\"Invalid path\" readonly>";
        }
        if (!storageBrowseService.isAllowed(p)) {
            return "<input class=\"input is-danger\" type=\"text\" name=\"storagePath\" value=\"Access denied\" readonly>";
        }
        return "<input class=\"input\" type=\"text\" name=\"storagePath\" value=\"" + escapeHtml(p.toString()) + "\" id=\"storagePathInput\" readonly>";
    }

    // ─── Settings ─────────────────────────────────────────

    @GET
    @Path("settings")
    public String settingsPage(@QueryParam("saved") String saved) {
        return withLlmModelData(settingsTemplate
            .data("pageTitle", "Settings")
            .data("config", config)
            .data("saved", saved != null && !saved.isBlank())
            .data("faceTrackingPrereq", prereqService.checkFaceTracking())
            .data("pillowPrereq", prereqService.checkPillow())
            .data("hardwarePrereq", prereqService.checkHardwareAccel())
            .data("hwAccelStatus", hwAccelService.status(config.getRenderHwAccel()))
            .data("providerOptions", settingsService.getAllTranscriptionProviders()))
            .render();
    }

    @POST
    @Path("settings")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response saveSettings(
            @FormParam("llmProvider") String llmProvider,
            @FormParam("bionicUrl") String bionicUrl,
            @FormParam("bionicApiKey") String bionicApiKey,
            @FormParam("bionicModel") String bionicModel,
            @FormParam("bionicAnalysisModel") String bionicAnalysisModel,
            @FormParam("bionicRefinementModel") String bionicRefinementModel,
            @FormParam("bionicVisionModel") String bionicVisionModel,
            @FormParam("ollamaUrl") String ollamaUrl,
            @FormParam("ollamaModel") String ollamaModel,
            @FormParam("ollamaNumGpu") String ollamaNumGpu,
            @FormParam("ollamaNumCtx") String ollamaNumCtx,
            @FormParam("ollamaKeepAlive") String ollamaKeepAlive,
            @FormParam("provider") String provider,
            @FormParam("transcriptionModel") String transcriptionModel,
            @FormParam("transcriptionCachePath") String transcriptionCachePath,
            @FormParam("transcriptionBatchSize") String transcriptionBatchSize,
            @FormParam("analysisModel") String analysisModel,
            @FormParam("refinementModel") String refinementModel,
            @FormParam("analysisTemperature") String analysisTemperature,
            @FormParam("analysisSegmentSize") String analysisSegmentSize,
            @FormParam("analysisOverlapWords") String analysisOverlapWords,
            @FormParam("analysisTimeoutMinutes") String analysisTimeoutMinutes,
            @FormParam("analysisMaxSuggestions") String analysisMaxSuggestions,
            @FormParam("analysisPrompt") String analysisPrompt,
            @FormParam("clipCodec") String clipCodec,
            @FormParam("clipFormat") String clipFormat,
            @FormParam("visionEnabled") String visionEnabled,
            @FormParam("visionModel") String visionModel,
            @FormParam("visionFrameInterval") String visionFrameInterval,
            @FormParam("visionMaxFrames") String visionMaxFrames,
            @FormParam("visionBatchSize") String visionBatchSize,
            @FormParam("visionRefineEnabled") String visionRefineEnabled,
            @FormParam("visionRefineThreshold") String visionRefineThreshold,
            @FormParam("audioEventsEnabled") String audioEventsEnabled,
            @FormParam("audioEventsModel") String audioEventsModel,
            @FormParam("audioEventsThreshold") String audioEventsThreshold,
            @FormParam("audioEventsMinDuration") String audioEventsMinDuration,
            @FormParam("audioEventsMergeGap") String audioEventsMergeGap,
            @FormParam("faceTrackingEnabled") String faceTrackingEnabled,
            @FormParam("renderHwAccel") String renderHwAccel
    ) {
        settingsService.saveSettings(
            llmProvider,
            bionicUrl,
            bionicApiKey,
            bionicModel,
            bionicAnalysisModel,
            bionicRefinementModel,
            bionicVisionModel,
            ollamaUrl,
            ollamaModel,
            parseOrDefault(ollamaNumGpu, -1),
            parseOrDefault(ollamaNumCtx, 0),
            ollamaKeepAlive,
            provider,
            transcriptionModel,
            transcriptionCachePath,
            parseOrDefault(transcriptionBatchSize, 10),
            analysisModel,
            refinementModel,
            parseOrDefault(analysisTemperature, 0.3),
            parseOrDefault(analysisSegmentSize, 3000),
            parseOrDefault(analysisOverlapWords, 300),
            parseOrDefault(analysisTimeoutMinutes, 5),
            parseOrDefault(analysisMaxSuggestions, 15),
            analysisPrompt,
            clipCodec,
            clipFormat,
            Boolean.parseBoolean(visionEnabled),
            visionModel,
            parseOrDefault(visionFrameInterval, 2),
            parseOrDefault(visionMaxFrames, 240),
            parseOrDefault(visionBatchSize, 8),
            Boolean.parseBoolean(visionRefineEnabled),
            parseOrDefault(visionRefineThreshold, 0.6),
            Boolean.parseBoolean(audioEventsEnabled),
            audioEventsModel,
            parseOrDefault(audioEventsThreshold, 0.35),
            parseOrDefault(audioEventsMinDuration, 1.0),
            parseOrDefault(audioEventsMergeGap, 0.5),
            Boolean.parseBoolean(faceTrackingEnabled),
            renderHwAccel
        );
        return Response.seeOther(java.net.URI.create("/settings?saved=true")).build();
    }

    @GET
    @Path("api/render/hw-accel")
    @Produces(MediaType.APPLICATION_JSON)
    public Response hwAccelStatus(@QueryParam("mode") String mode) {
        String requested = mode != null && !mode.isBlank() ? mode : config.getRenderHwAccel();
        HwAccelService.Status st = hwAccelService.status(requested);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("configured", config.getRenderHwAccel());
        out.put("requested", requested);
        out.put("os", st.osName());
        out.put("active", st.active().configValue());
        out.put("activeEncoder", st.active().encoder());
        out.put("activeLabel", st.active().label());
        out.put("listed", st.listed().stream().map(HwAccelProvider::configValue).toList());
        out.put("working", st.working().stream().map(HwAccelProvider::configValue).toList());
        out.put("chain", st.chain().stream().map(HwAccelProvider::configValue).toList());
        out.put("notes", st.notes());
        out.put("summary", st.summary());
        out.put("detected", st.detectedText());
        out.put("workingText", st.workingText());
        return Response.ok(out).build();
    }

    private int parseOrDefault(String val, int def) {
        if (val == null || val.isBlank()) return def;
        try { return Integer.parseInt(val.trim()); } catch (NumberFormatException e) {
            warn("[OvcController] Invalid integer setting '" + val + "', using default " + def);
            return def;
        }
    }

    private double parseOrDefault(String val, double def) {
        if (val == null || val.isBlank()) return def;
        try { return Double.parseDouble(val.trim()); } catch (NumberFormatException e) {
            warn("[OvcController] Invalid numeric setting '" + val + "', using default " + def);
            return def;
        }
    }

    // ─── Upload ───────────────────────────────────────────

    @GET
    @Path("upload")
    public String uploadPage(@QueryParam("error") String error) {
        return upload
            .data("pageTitle", "Clippy - Upload Video")
            .data("error", error)
            .render();
    }

    @POST
    @Path("upload")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public Response handleUpload(@RestForm("file") FileUpload fileUpload) {
        if (fileUpload == null || fileUpload.filePath() == null || fileUpload.fileName() == null || fileUpload.fileName().isBlank()) {
            return Response.seeOther(redirectWithError("/upload", "No file selected")).build();
        }

        try {
            java.nio.file.Path uploadedPath = fileUpload.filePath();
            String filename = fileUpload.fileName();

            VideoJob job;
            try (InputStream is = Files.newInputStream(uploadedPath)) {
                job = videoService.uploadVideo(filename, is, Files.size(uploadedPath));
            }
            if (job.getId() == null) {
                return Response.seeOther(redirectWithError("/upload",
                    job.getErrorMessage() != null ? job.getErrorMessage() : "Upload failed")).build();
            }

            UUID jobId = job.getId();
            videoService.processVideo(jobId);
            return Response.seeOther(URI.create("/job/" + jobId)).build();
        } catch (Exception e) {
            error("[OvcController] Upload failed: " + e.getMessage(), e);
            return Response.seeOther(redirectWithError("/upload",
                "Upload failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()))).build();
        }
    }

    @POST
    @Path("api/upload")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response handleUploadApi(@RestForm("file") FileUpload fileUpload,
                                    @RestForm("subtitles") FileUpload subtitlesUpload) {
        if (fileUpload == null || fileUpload.filePath() == null || fileUpload.fileName() == null || fileUpload.fileName().isBlank()) {
            return Response.status(400).entity(Map.of("error", "No file selected")).build();
        }

        try {
            java.nio.file.Path uploadedPath = fileUpload.filePath();
            String filename = fileUpload.fileName();

            VideoJob job;
            try (InputStream is = Files.newInputStream(uploadedPath)) {
                job = videoService.uploadVideo(filename, is, Files.size(uploadedPath));
            }
            if (job.getId() == null) {
                return Response.serverError().entity(Map.of("error",
                    job.getErrorMessage() != null ? job.getErrorMessage() : "Upload failed")).build();
            }

            UUID jobId = job.getId();
            boolean subtitlesImported = false;
            if (subtitlesUpload != null && subtitlesUpload.filePath() != null
                    && subtitlesUpload.fileName() != null && !subtitlesUpload.fileName().isBlank()) {
                try (InputStream subIn = Files.newInputStream(subtitlesUpload.filePath())) {
                    subtitleImportService.importSubtitles(jobId, subtitlesUpload.fileName(), subIn);
                    subtitlesImported = true;
                } catch (Exception subErr) {
                    warn("[OvcController] Subtitle import with upload failed: " + subErr.getMessage());
                    return Response.status(400).entity(Map.of("error",
                        "Subtitle import failed: " + subErr.getMessage())).build();
                }
            }
            if (!subtitlesImported) {
                videoService.processVideo(jobId);
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("jobId", jobId.toString());
            resp.put("redirect", "/job/" + jobId);
            resp.put("subtitlesImported", subtitlesImported);
            return Response.ok(resp).build();
        } catch (Exception e) {
            error("[OvcController] API upload failed: " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error",
                "Upload failed: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()))).build();
        }
    }

    // ─── Local Video Selection ───────────────────────────

    @GET
    @Path("job/select-video")
    public String selectVideoPage(@QueryParam("error") String error) {
        String startPath = config.getStoragePath().toString();
        List<FileEntry> entries = storageBrowseService.browseFiles(startPath);
        return selectVideo
            .data("pageTitle", "Select Local Video")
            .data("entries", entries)
            .data("currentPath", startPath)
            .data("error", error)
            .data("actionUrl", "/job/create-from-file")
            .data("formId", "use-file-form")
            .data("buttonText", "Use This Video")
            .render();
    }

    @GET
    @Path("browse-videos")
    @Produces(MediaType.TEXT_HTML)
    public String browseVideos(
            @QueryParam("path") String path,
            @QueryParam("currentPath") String currentPath) {
        String resolvedPath = resolveBrowsePath(path, currentPath, config.getStoragePath().toString());
        List<FileEntry> entries = storageBrowseService.browseFiles(resolvedPath);
        return browseFilesFragment
            .data("entries", entries)
            .data("currentPath", resolvedPath)
            .render();
    }

    @POST
    @Path("job/create-from-file")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response createFromFile(@FormParam("filePath") String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return Response.seeOther(redirectWithError("/job/select-video", "No file selected")).build();
        }
        java.nio.file.Path p;
        try {
            p = Paths.get(filePath).toAbsolutePath().normalize();
        } catch (Exception e) {
            warn("[OvcController] Invalid file path: " + filePath + " - " + e.getMessage());
            return Response.seeOther(redirectWithError("/job/select-video", "Invalid file path")).build();
        }
        if (!Files.exists(p) || !Files.isRegularFile(p)) {
            return Response.seeOther(redirectWithError("/job/select-video", "File not found")).build();
        }
        if (!storageBrowseService.isAllowed(p)) {
            return Response.seeOther(redirectWithError("/job/select-video", "Access denied")).build();
        }
        try {
            VideoJob job = videoService.createJobFromLocalFile(filePath);
            UUID jobId = job.getId();
            if (jobId == null) {
                return Response.seeOther(redirectWithError("/job/select-video",
                    job.getErrorMessage() != null ? job.getErrorMessage() : "Could not create job")).build();
            }
            videoService.processVideo(jobId);
            return Response.seeOther(URI.create("/job/" + jobId)).build();
        } catch (Exception e) {
            error("[OvcController] Creating job from local file failed: " + e.getMessage(), e);
            return Response.seeOther(redirectWithError("/job/select-video",
                "Could not create job: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()))).build();
        }
    }

    // ─── Job ──────────────────────────────────────────────

    @GET
    @Path("job/{id}")
    public String jobPage(@PathParam("id") UUID id) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return notFound();

        String formattedDuration = "";
        if (job.getDurationSeconds() != null) {
            int totalSec = job.getDurationSeconds().intValue();
            formattedDuration = String.format("%d:%02d", totalSec / 60, totalSec % 60);
        }
        int progressPct = videoService.getTranscriptionProgress(id);
        List<TranscriptionChunk> chunks = chunkRepo.findByJobIdOrderByChunkIndex(id);
        List<Map<String, Object>> chunkData = new ArrayList<>();
        int lastChunkIndex = -1;
        for (TranscriptionChunk chunk : chunks) {
            String startFmt = formatTime(chunk.getStartTime());
            String endFmt = formatTime(chunk.getEndTime());
            chunkData.add(Map.of(
                "index", chunk.getChunkIndex(),
                "text", chunk.getText(),
                "start", chunk.getStartTime(),
                "end", chunk.getEndTime(),
                "startFmt", startFmt,
                "endFmt", endFmt
            ));
            lastChunkIndex = Math.max(lastChunkIndex, chunk.getChunkIndex());
        }
        String rawPhase = executionManager.getPhase(id);
        String processingPhase = rawPhase != null ? rawPhase : "";
        PhaseInfo phaseInfo = computePhaseInfo(rawPhase);
        return jobDetail
            .data("pageTitle", "Job: " + job.getOriginalFilename())
            .data("job", job)
            .data("jobId", id.toString())
            .data("lastChunkIndex", lastChunkIndex)
            .data("suggestionCount", videoService.getSuggestions(id).size())
            .data("formattedDuration", formattedDuration)
            .data("progressSteps", computeProgressSteps(job.getStatus().name()))
            .data("transcriptionProgress", progressPct)
            .data("processingPhase", processingPhase)
            .data("processingPhaseLabel", phaseInfo.label())
            .data("phaseDetailLabel", phaseInfo.detailLabel())
            .data("phaseSubLabel", phaseInfo.subLabel())
            .data("analysisSteps", executionManager.getAnalysisSteps(id))
            .data("chunks", chunkData)
            .render();
    }

    @Location("fragments/jobProgressFragment.html")
    Template jobProgressFragment;

    @GET
    @Path("job/{id}/status")
    public String jobStatus(@PathParam("id") UUID id) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return fragmentsStatusBar.data("job", null).render();
        return fragmentsStatusBar
            .data("job", job)
            .render();
    }

    @GET
    @Path("job/{id}/progress")
    public String jobProgress(@PathParam("id") UUID id) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return "<div>Job not found</div>";
        int progressPct = videoService.getTranscriptionProgress(id);
        String rawPhase = executionManager.getPhase(id);
        String processingPhase = rawPhase != null ? rawPhase : "";
        PhaseInfo phaseInfo = computePhaseInfo(processingPhase);

        return jobProgressFragment
            .data("job", job)
            .data("progressSteps", computeProgressSteps(job.getStatus().name()))
            .data("suggestionCount", videoService.getSuggestions(id).size())
            .data("transcriptionProgress", progressPct)
            .data("processingPhase", processingPhase)
            .data("processingPhaseLabel", phaseInfo.label())
            .data("phaseDetailLabel", phaseInfo.detailLabel())
            .data("phaseSubLabel", phaseInfo.subLabel())
            .data("analysisSteps", executionManager.getAnalysisSteps(id))
            .render();
    }

    // ─── SSE Events ───────────────────────────────────────

    @GET
    @Path("job/{id}/events")
    @Produces("text/event-stream")
    public Response streamEvents(@PathParam("id") UUID id) {
        StreamingOutput stream = output -> {
            var writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
            int lastChunkIndex = -1;
            String lastPhase = "";
            String lastStatus = "";
            int lastProgress = -1;
            int lastSuggestionCount = -1;
            String lastStepsSignature = "";

            try {
                while (!Thread.currentThread().isInterrupted()) {
                    VideoJob job = videoService.getJob(id);
                    if (job == null) {
                        writeSseEvent(writer, "done", Map.of("type", "done", "status", "FAILED", "error", "Job not found"));
                        writer.flush();
                        return;
                    }

                    String status = job.getStatus().name();
                    String phase = executionManager.getPhase(id);
                    if (phase == null) phase = "";
                    int progress = executionManager.getProgress(id);
                    List<ClipSuggestion> suggestions = videoService.getSuggestions(id);
                    int suggestionCount = suggestions.size();
                    List<JobExecutionManager.AnalysisStep> analysisSteps = executionManager.getAnalysisSteps(id);
                    String stepsSignature = stepsSignature(analysisSteps);

                    boolean stateChanged = !phase.equals(lastPhase)
                        || !status.equals(lastStatus)
                        || progress != lastProgress
                        || suggestionCount != lastSuggestionCount
                        || !stepsSignature.equals(lastStepsSignature);

                    if (stateChanged) {
                        PhaseInfo phaseInfo = computePhaseInfo(phase);
                        Map<String, Object> data = new HashMap<>();
                        data.put("type", "state");
                        data.put("status", status);
                        data.put("phase", phase);
                        data.put("progress", progress);
                        data.put("phaseLabel", phaseInfo.label());
                        data.put("phaseDetailLabel", phaseInfo.detailLabel());
                        data.put("phaseSubLabel", phaseInfo.subLabel());
                        data.put("suggestionCount", suggestionCount);
                        data.put("analysisSteps", analysisStepMaps(analysisSteps));
                        writeSseEvent(writer, "state", data);
                        writer.flush();

                        lastPhase = phase;
                        lastStatus = status;
                        lastProgress = progress;
                        lastSuggestionCount = suggestionCount;
                        lastStepsSignature = stepsSignature;
                    }

                    List<TranscriptionChunk> chunks = chunkRepo.findByJobIdOrderByChunkIndex(id);
                    for (TranscriptionChunk chunk : chunks) {
                        if (chunk.getChunkIndex() > lastChunkIndex) {
                            if (chunk.getText() != null && !chunk.getText().isBlank()) {
                                List<Map<String, Object>> words = computeWordTimestamps(
                                    chunk.getText(), chunk.getStartTime(), chunk.getEndTime());
                                Map<String, Object> chunkData = new HashMap<>();
                                chunkData.put("type", "chunk");
                                chunkData.put("index", chunk.getChunkIndex());
                                chunkData.put("text", chunk.getText());
                                chunkData.put("start", chunk.getStartTime());
                                chunkData.put("end", chunk.getEndTime());
                                chunkData.put("words", words);
                                writeSseEvent(writer, "chunk", chunkData);
                                writer.flush();
                            }
                            lastChunkIndex = chunk.getChunkIndex();
                        }
                    }

                    if ("COMPLETED".equals(status) || "FAILED".equals(status)) {
                        writeSseEvent(writer, "done", Map.of("type", "done", "status", status));
                        writer.flush();
                        return;
                    }

                    Thread.sleep(1000);
                }
            } catch (IOException e) {
                // Client disconnected — expected, not an error
                info("[OvcController] SSE client disconnected for job " + id);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                warn("[OvcController] SSE stream interrupted for job " + id);
            }
        };
        return Response.ok(stream).build();
    }

    private String stepsSignature(List<JobExecutionManager.AnalysisStep> steps) {
        StringBuilder sb = new StringBuilder();
        for (JobExecutionManager.AnalysisStep s : steps) {
            sb.append(s.id()).append(':').append(s.status()).append(':')
              .append(s.progress()).append(':').append(s.detail()).append('|');
        }
        return sb.toString();
    }

    private List<Map<String, Object>> analysisStepMaps(List<JobExecutionManager.AnalysisStep> steps) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (JobExecutionManager.AnalysisStep s : steps) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id());
            m.put("label", s.label());
            m.put("status", s.status());
            m.put("progress", s.progress());
            m.put("detail", s.detail());
            result.add(m);
        }
        return result;
    }

    private void writeSseEvent(BufferedWriter writer, String eventName, Map<String, Object> data) throws IOException {
        String json = mapper.writeValueAsString(data);
        writer.write("event: " + eventName + "\n");
        writer.write("data: " + json + "\n\n");
    }

    @POST
    @Path("job/{id}/process")
    public Response startProcessing(@PathParam("id") UUID id) {
        videoService.processVideo(id);
        return Response.seeOther(java.net.URI.create("/job/" + id)).build();
    }

    @POST
    @Path("job/{id}/delete")
    public Response deleteJob(@PathParam("id") UUID id) {
        videoService.deleteJob(id);
        return Response.seeOther(java.net.URI.create("/")).build();
    }

    @POST
    @Path("job/{id}/retry")
    public Response retryJob(@PathParam("id") UUID id) {
        try {
            videoService.retryJob(id);
        } catch (IllegalStateException e) {
            return Response.seeOther(java.net.URI.create("/job/" + id + "/relocate")).build();
        }
        return Response.seeOther(java.net.URI.create("/job/" + id)).build();
    }

    @GET
    @Path("job/{id}/relocate")
    public String relocatePage(@PathParam("id") UUID id, @QueryParam("error") String error) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return notFound();
        String startPath = config.getStoragePath().toString();
        List<FileEntry> entries = storageBrowseService.browseFiles(startPath);
        return relocateVideo
            .data("pageTitle", "Locate File - " + job.getOriginalFilename())
            .data("job", job)
            .data("entries", entries)
            .data("currentPath", startPath)
            .data("error", error)
            .data("actionUrl", "/job/" + id + "/relocate")
            .data("formId", "relocate-file-form")
            .data("buttonText", "Select This File")
            .render();
    }

    @POST
    @Path("job/{id}/relocate")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response handleRelocate(@PathParam("id") UUID id, @FormParam("filePath") String filePath) {
        String relocatePath = "/job/" + id + "/relocate";
        if (filePath == null || filePath.isBlank()) {
            return Response.seeOther(redirectWithError(relocatePath, "No file selected")).build();
        }
        java.nio.file.Path p;
        try {
            p = java.nio.file.Paths.get(filePath).toAbsolutePath().normalize();
        } catch (Exception e) {
            warn("[OvcController] Invalid relocate path: " + filePath + " - " + e.getMessage());
            return Response.seeOther(redirectWithError(relocatePath, "Invalid file path")).build();
        }
        if (!java.nio.file.Files.exists(p) || !java.nio.file.Files.isRegularFile(p)) {
            return Response.seeOther(redirectWithError(relocatePath, "File not found")).build();
        }
        if (!storageBrowseService.isAllowed(p)) {
            return Response.seeOther(redirectWithError(relocatePath, "Access denied")).build();
        }
        try {
            videoService.relocateJobVideo(id, filePath);
        } catch (Exception e) {
            error("[OvcController] Relocating video failed for job " + id + ": " + e.getMessage(), e);
            return Response.seeOther(redirectWithError(relocatePath,
                e.getMessage() != null ? e.getMessage() : "Relocate failed")).build();
        }
        return Response.seeOther(URI.create("/job/" + id)).build();
    }

    @POST
    @Path("job/{id}/transcription-review")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public Response updateTranscription(@PathParam("id") UUID id, @FormParam("text") String text) {
        videoService.updateTranscription(id, text);
        return Response.seeOther(java.net.URI.create("/job/" + id)).build();
    }

    @PATCH
    @Path("job/{id}/transcription/chunk/{chunkIndex}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateTranscriptionChunk(@PathParam("id") UUID id, @PathParam("chunkIndex") int chunkIndex, String body) {
        try {
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            var node = mapper.readTree(body);
            String text = node.has("text") ? node.get("text").asText() : "";
            videoService.updateTranscriptionChunk(id, chunkIndex, text);
            return Response.ok(Map.of("success", true)).build();
        } catch (Exception e) {
            error("[OvcController] Failed to update transcription chunk " + chunkIndex + " for job " + id + ": " + e.getMessage(), e);
            return Response.serverError().entity(Map.of("error",
                e.getMessage() != null ? e.getMessage() : "Failed to update chunk")).build();
        }
    }

    @POST
    @Path("job/{id}/transcription/rebuild")
    @Produces(MediaType.APPLICATION_JSON)
    public Response rebuildTranscription(@PathParam("id") UUID id) {
        videoService.rebuildTranscriptionFromChunks(id);
        return Response.ok(Map.of("success", true)).build();
    }

    @POST
    @Path("job/{id}/transcription/finalize")
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response finalizeTranscription(@PathParam("id") UUID id, Map<String, Object> body) {
        String prompt = body != null ? (String) body.get("prompt") : null;
        videoService.finalizeTranscription(id, prompt);
        return Response.ok(Map.of("success", true)).build();
    }

    // ─── Suggestions ──────────────────────────────────────

    @GET
    @Path("job/{id}/suggestions")
    public String suggestionsPage(@PathParam("id") UUID id) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return notFound();

        List<WordTimestamp> words = loadWordsForDisplay(job);
        List<ClipSuggestion> clips = videoService.getSuggestions(id);
        List<TranscriptionSpan> spans = buildTranscriptionSpans(words, clips);

        return suggestions
            .data("pageTitle", "Select Clips - " + job.getOriginalFilename())
            .data("job", job)
            .data("jobId", id.toString())
            .data("suggestions", clips)
            .data("selectedCount", videoService.countSelected(id))
            .data("spans", spans)
            .render();
    }

    @POST
    @Path("job/{id}/suggestions/{sid}/toggle")
    public String toggleSuggestion(
        @PathParam("id") UUID jobId,
        @PathParam("sid") UUID suggestionId
    ) {
        videoService.toggleSuggestion(jobId, suggestionId);
        ClipSuggestion s = null;
        for (var cs : videoService.getSuggestions(jobId)) {
            if (cs.getId().equals(suggestionId)) { s = cs; break; }
        }
        if (s == null) return "<div class=\"notification is-warning\">Suggestion not found.</div>";
        return fragmentsSuggestionCard
            .data("s", s)
            .data("jobId", jobId.toString())
            .render();
    }

    @GET
    @Path("job/{id}/suggestions/count")
    @Produces(MediaType.APPLICATION_JSON)
    public Response suggestionsCount(@PathParam("id") UUID id) {
        long count = videoService.countSelected(id);
        return Response.ok(Map.of("count", count)).build();
    }

    @POST
    @Path("job/{id}/suggestions/select-all")
    public Response selectAll(@PathParam("id") UUID jobId) {
        videoService.selectAllSuggestions(jobId);
        return Response.seeOther(java.net.URI.create("/job/" + jobId + "/suggestions")).build();
    }

    @POST
    @Path("job/{id}/suggestions/{sid}/lock")
    @Produces(MediaType.TEXT_HTML)
    public String toggleSuggestionLock(@PathParam("id") UUID jobId, @PathParam("sid") UUID suggestionId) {
        videoService.toggleSuggestionLock(jobId, suggestionId);
        ClipSuggestion s = null;
        for (var cs : videoService.getSuggestions(jobId)) {
            if (cs.getId().equals(suggestionId)) { s = cs; break; }
        }
        if (s == null) return "<div class=\"notification is-warning\">Suggestion not found.</div>";
        return fragmentsSuggestionCard.data("s", s).data("jobId", jobId.toString()).render();
    }

    @PATCH
    @Path("job/{id}/suggestions/{sid}/time")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateSuggestionTime(@PathParam("id") UUID jobId, @PathParam("sid") UUID sid, Map<String, Object> body) {
        double start = body != null ? toDouble(body.get("start")) : 0;
        double end = body != null ? toDouble(body.get("end")) : 0;
        videoService.updateSuggestionTime(jobId, sid, start, end);
        return Response.ok(Map.of("success", true)).build();
    }

    private double toDouble(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s); } catch (NumberFormatException e) {
                warn("[OvcController] Invalid numeric value: " + s);
                return 0;
            }
        }
        return 0;
    }

    @POST
    @Path("job/{id}/clip")
    public Response generateClips(@PathParam("id") UUID jobId) {
        clippingService.generateClips(jobId);
        return Response.seeOther(java.net.URI.create("/job/" + jobId + "/results")).build();
    }

    @POST
    @Path("job/{id}/re-analyze")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response reanalyzeVideo(@PathParam("id") UUID jobId,
                                   @FormParam("prompt") String prompt,
                                   @FormParam("minLen") String minLen,
                                   @FormParam("maxLen") String maxLen,
                                   @FormParam("count") String count,
                                   @FormParam("genre") String genre,
                                   @FormParam("avoidShown") String avoidShown) {
        Map<String, Object> options = new LinkedHashMap<>();
        if (minLen != null && !minLen.isBlank()) options.put("minLen", parseOrDefault(minLen, 15));
        if (maxLen != null && !maxLen.isBlank()) options.put("maxLen", parseOrDefault(maxLen, 90));
        if (count != null && !count.isBlank()) options.put("count", parseOrDefault(count, 0));
        if (genre != null && !genre.isBlank()) options.put("genre", genre.trim());
        if (avoidShown != null) options.put("avoidShown", "true".equalsIgnoreCase(avoidShown));
        videoService.reanalyzeVideo(jobId, prompt, options);
        return Response.ok(Map.of("success", true))
            .header("HX-Redirect", "/job/" + jobId + "/suggestions")
            .build();
    }

    // ─── Transcription ────────────────────────────────────

    @GET
    @Path("job/{id}/transcription")
    public String transcriptionPage(@PathParam("id") UUID id) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return notFound();

        List<WordTimestamp> words = loadWordsForDisplay(job);
        List<ClipSuggestion> suggestions = videoService.getSuggestions(id);
        List<TranscriptionSpan> spans = buildTranscriptionSpans(words, suggestions);

        return transcription
            .data("pageTitle", "Transcription - " + job.getOriginalFilename())
            .data("job", job)
            .data("jobId", id.toString())
            .data("spans", spans)
            .data("suggestions", suggestions)
            .data("selectedCount", videoService.countSelected(id))
            .render();
    }

    @GET
    @Path("job/{id}/transcription/chunks")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getTranscriptionChunks(@PathParam("id") UUID id, @QueryParam("since") Integer sinceChunk) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return Response.status(404).build();

        int since = sinceChunk != null ? sinceChunk : -1;
        List<TranscriptionChunk> chunks = chunkRepo.findByJobIdOrderByChunkIndex(id);
        
        List<Map<String, Object>> result = new ArrayList<>();
        for (TranscriptionChunk chunk : chunks) {
            if (chunk.getChunkIndex() > since) {
                // Skip empty chunks (silent segments with no transcribed text)
                if (chunk.getText() == null || chunk.getText().isBlank()) continue;
                List<Map<String, Object>> words = computeWordTimestamps(
                    chunk.getText(), chunk.getStartTime(), chunk.getEndTime());
                result.add(Map.of(
                    "index", chunk.getChunkIndex(),
                    "text", chunk.getText(),
                    "start", chunk.getStartTime(),
                    "end", chunk.getEndTime(),
                    "words", words
                ));
            }
        }

        return Response.ok(result).build();
    }

    private List<Map<String, Object>> computeWordTimestamps(String text, double start, double end) {
        if (text == null || text.isBlank()) return List.of();
        String[] parts = text.trim().split("\\s+");
        double duration = end - start;
        double wordDur = duration / parts.length;
        List<Map<String, Object>> words = new ArrayList<>();
        for (int i = 0; i < parts.length; i++) {
            double ws = start + i * wordDur;
            double we = ws + wordDur;
            words.add(Map.of("word", parts[i], "start", ws, "end", we));
        }
        return words;
    }

    public record TranscriptionSpan(
        String text,
        double startSeconds,
        double endSeconds,
        boolean highlighted,
        UUID suggestionId,
        String suggestionTitle,
        String formattedStart,
        String formattedEnd,
        boolean isSelected
    ) {}

    private List<TranscriptionSpan> buildTranscriptionSpans(List<WordTimestamp> words, List<ClipSuggestion> suggestions) {
        if (words == null || words.isEmpty()) return List.of();

        List<TranscriptionSpan> spans = new ArrayList<>();
        StringBuilder currentText = new StringBuilder();
        double currentStart = 0;
        double currentEnd = 0;
        UUID currentSuggestionId = null;
        String currentTitle = null;
        boolean currentHighlighted = false;
        boolean currentSelected = false;
        boolean hasContent = false;

        for (int i = 0; i < words.size(); i++) {
            WordTimestamp w = words.get(i);
            ClipSuggestion match = findSuggestionForWord(w, suggestions);
            UUID wordSuggestionId = match != null ? match.getId() : null;
            boolean wordHighlighted = match != null;

            boolean transition = hasContent && (
                (currentHighlighted != wordHighlighted) ||
                (currentHighlighted && wordHighlighted && !currentSuggestionId.equals(wordSuggestionId))
            );

            if (transition) {
                spans.add(makeSpan(currentText.toString(), currentStart, currentEnd,
                    currentHighlighted, currentSuggestionId, currentTitle, currentSelected));
                currentText = new StringBuilder();
                hasContent = false;
            }

            if (!hasContent) {
                currentStart = w.start();
                currentHighlighted = wordHighlighted;
                currentSuggestionId = wordSuggestionId;
                currentTitle = match != null ? match.getTitle() : null;
                currentSelected = match != null && Boolean.TRUE.equals(match.getIsSelected());
            }
            currentEnd = w.end();
            if (currentText.length() > 0) currentText.append(" ");
            currentText.append(w.word());
            hasContent = true;
        }

        if (hasContent) {
            spans.add(makeSpan(currentText.toString(), currentStart, currentEnd,
                currentHighlighted, currentSuggestionId, currentTitle, currentSelected));
        }

        return spans;
    }

    private ClipSuggestion findSuggestionForWord(WordTimestamp word, List<ClipSuggestion> suggestions) {
        double mid = (word.start() + word.end()) / 2.0;
        for (ClipSuggestion s : suggestions) {
            if (mid >= s.getStartTimeSeconds() && mid <= s.getEndTimeSeconds()) {
                return s;
            }
        }
        return null;
    }

    private TranscriptionSpan makeSpan(String text, double start, double end,
                                        boolean highlighted, UUID suggestionId,
                                        String title, boolean isSelected) {
        String fmtStart = formatTime(start);
        String fmtEnd = formatTime(end);
        return new TranscriptionSpan(text, start, end, highlighted, suggestionId,
            title, fmtStart, fmtEnd, isSelected);
    }

    private String formatTime(double seconds) {
        int total = (int) Math.round(seconds);
        return String.format("%d:%02d", total / 60, total % 60);
    }

    public record PhaseInfo(String label, String detailLabel, String subLabel) {}

    private PhaseInfo computePhaseInfo(String processingPhase) {
        if (processingPhase == null || processingPhase.isBlank()) {
            return new PhaseInfo("", "", "");
        }
        if (processingPhase.startsWith("analyzing_retry")) {
            // analyzing_retryN_segment_X_of_Y
            String rest = processingPhase.substring("analyzing_retry".length());
            int underscore = rest.indexOf('_');
            String retryNum = underscore > 0 ? rest.substring(0, underscore) : "?";
            String segPart = underscore > 0 ? rest.substring(underscore + 1) : rest;
            String detail = segPart.replace("analyzing_segment_", "")
                .replace("segment_", "Segment ").replace("_of_", " of ");
            return new PhaseInfo("Analyzing content with AI... (retry " + retryNum + ")", detail,
                "Scanning transcript chunk for highlights...");
        }
        if (processingPhase.startsWith("analyzing_segment_")) {
            String[] parts = processingPhase.replace("analyzing_segment_", "").split("_of_");
            String detail = parts.length == 2 ? "Segment " + parts[0] + " of " + parts[1] : "";
            return new PhaseInfo("Analyzing content with AI...", detail, "Scanning transcript chunk for highlights...");
        } else if (processingPhase.startsWith("refining_pass_")) {
            String passNum = processingPhase.replace("refining_pass_", "");
            return new PhaseInfo("Refining clip suggestions...", "Refinement pass " + passNum, "Merging overlaps and re-ranking suggestions...");
        } else if (processingPhase.startsWith("vision_batch_")) {
            String batch = processingPhase.replace("vision_batch_", "");
            return new PhaseInfo("Analyzing video frames with vision model...", "Frame batch " + batch,
                "Sending sampled frames to the multimodal model...");
        }
        return switch (processingPhase) {
            case "extracting_audio" -> new PhaseInfo("Converting video to audio...", "", "Extracting the audio track for transcription");
            case "transcribing" -> new PhaseInfo("Transcribing audio...", "", "Running speech recognition in chunks");
            case "analyzing" -> new PhaseInfo("Analyzing content with AI...", "", "Analyzing transcript with LLM");
            case "detecting_scenes" -> new PhaseInfo("Detecting scene cuts...", "", "Running PySceneDetect on the video");
            case "diarizing_speakers" -> new PhaseInfo("Detecting speakers...", "", "Running optional speaker diarization");
            case "vision_frames" -> new PhaseInfo("Extracting video frames...", "", "Sampling frames for vision analysis");
            case "vision_refine" -> new PhaseInfo("Refining visual moments...", "", "Ranking and deduplicating vision candidates");
            case "analyzing_audio_events" -> new PhaseInfo("Detecting audio events...", "", "Scanning audio for laughter, clapping, cheering, music and other events");
            case "scoring" -> new PhaseInfo("Scoring highlight moments...", "", "Combining confidence, transcript and event signals");
            default -> new PhaseInfo("", "", "");
        };
    }

    private List<WordTimestamp> parseWordTimestamps(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return mapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            error("[OvcController] Failed to parse word timestamps JSON: " + e.getMessage(), e);
            return List.of();
        }
    }

    private List<WordTimestamp> loadWordsForDisplay(VideoJob job) {
        List<WordTimestamp> words = parseWordTimestamps(job.getWordTimestampsJson());
        if (!words.isEmpty()) return words;
        if (job.getId() == null) return List.of();
        List<TranscriptionChunk> chunks = chunkRepo.findByJobIdOrderByChunkIndex(job.getId());
        List<WordTimestamp> fromChunks = new ArrayList<>();
        for (TranscriptionChunk chunk : chunks) {
            if (chunk.getText() == null || chunk.getText().isBlank()) continue;
            String[] parts = chunk.getText().trim().split("\\s+");
            double duration = chunk.getEndTime() - chunk.getStartTime();
            double per = parts.length > 0 ? duration / parts.length : 0;
            for (int i = 0; i < parts.length; i++) {
                fromChunks.add(new WordTimestamp(parts[i],
                    chunk.getStartTime() + i * per, chunk.getStartTime() + (i + 1) * per));
            }
        }
        if (!fromChunks.isEmpty()) return fromChunks;
        String text = job.getTranscriptionText();
        if (text == null || text.isBlank()) return List.of();
        String[] parts = text.trim().split("\\s+");
        double duration = job.getDurationSeconds() != null && job.getDurationSeconds() > 0
            ? job.getDurationSeconds() : parts.length * 0.4;
        double per = parts.length > 0 ? duration / parts.length : 0;
        List<WordTimestamp> approximate = new ArrayList<>();
        for (int i = 0; i < parts.length; i++) {
            approximate.add(new WordTimestamp(parts[i], i * per, (i + 1) * per));
        }
        return approximate;
    }

    // ─── Advanced Timeline ─────────────────────────────────

    public record TimelineItem(
        String kind, String label, String detail,
        double start, double end,
        String leftPct, String widthPct,
        String startFmt, String endFmt,
        int lane, int topPx, String cssClass
    ) {}

    public record TimelineTick(String label, String leftPct) {}

    public record TimelineEventFilter(String label, String kind, String eventLabel) {}

    @GET
    @Path("job/{id}/timeline")
    public String timelinePage(@PathParam("id") UUID id) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return notFound();

        List<TranscriptionChunk> chunks = chunkRepo.findByJobIdOrderByChunkIndex(id);
        List<WordTimestamp> words = loadWordsForDisplay(job);
        List<AnalysisEvent> events = analysisEventRepo.findByJobIdOrderByStart(id);
        List<SceneBoundary> scenes = sceneRepo.findByJobIdOrderBySceneIndex(id);
        List<ClipSuggestion> suggestions = videoService.getSuggestions(id);

        double duration = job.getDurationSeconds() != null ? job.getDurationSeconds() : 0;
        for (TranscriptionChunk c : chunks) duration = Math.max(duration, c.getEndTime());
        for (WordTimestamp w : words) duration = Math.max(duration, w.end());
        for (AnalysisEvent e : events) if (e.getEndTimeSeconds() != null) duration = Math.max(duration, e.getEndTimeSeconds());
        for (SceneBoundary s : scenes) if (s.getEndTimeSeconds() != null) duration = Math.max(duration, s.getEndTimeSeconds());
        for (ClipSuggestion s : suggestions) if (s.getEndTimeSeconds() != null) duration = Math.max(duration, s.getEndTimeSeconds());
        if (duration <= 0) duration = 1.0;

        List<TimelineItem> transcriptItems = new ArrayList<>();
        if (!chunks.isEmpty()) {
            for (TranscriptionChunk c : chunks) {
                if (c.getText() == null || c.getText().isBlank()) continue;
                transcriptItems.add(timelineItem("transcript", c.getText().trim(), "",
                    c.getStartTime(), c.getEndTime(), duration, 0, "timeline-transcript-item"));
            }
        } else if (!words.isEmpty()) {
            StringBuilder text = new StringBuilder();
            double segStart = words.get(0).start();
            double lastEnd = segStart;
            int count = 0;
            for (int i = 0; i < words.size(); i++) {
                WordTimestamp w = words.get(i);
                boolean gap = i > 0 && (w.start() - lastEnd) > 1.5 && text.length() > 0;
                boolean timeBreak = (w.end() - segStart) >= 8.0 && count >= 8;
                if (gap || timeBreak) {
                    transcriptItems.add(timelineItem("transcript", text.toString().trim(), "",
                        segStart, lastEnd, duration, 0, "timeline-transcript-item"));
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
                transcriptItems.add(timelineItem("transcript", text.toString().trim(), "",
                    segStart, lastEnd, duration, 0, "timeline-transcript-item"));
            }
        } else if (job.getTranscriptionText() != null && !job.getTranscriptionText().isBlank()) {
            transcriptItems.add(timelineItem("transcript", job.getTranscriptionText().trim(), "",
                0, duration, duration, 0, "timeline-transcript-item"));
        }

        List<TimelineItem> speakerItems = new ArrayList<>();
        List<AnalysisEvent> speakerEvents = new ArrayList<>();
        for (AnalysisEvent e : events) {
            if ("speaker".equals(e.getType())) speakerEvents.add(e);
        }
        speakerEvents.sort(Comparator.comparingDouble(e -> e.getStartTimeSeconds() != null ? e.getStartTimeSeconds() : 0));
        List<Double> speakerLaneEnds = new ArrayList<>();
        for (AnalysisEvent e : speakerEvents) {
            double start = e.getStartTimeSeconds() != null ? e.getStartTimeSeconds() : 0;
            double end = e.getEndTimeSeconds() != null ? e.getEndTimeSeconds() : start;
            int lane = assignLane(speakerLaneEnds, start, end);
            speakerItems.add(timelineItem("speaker", e.getLabel() != null ? e.getLabel() : "Speaker",
                "", start, end, duration, lane, "timeline-speaker-item lane-" + (lane % 6)));
        }
        int speakerLaneCount = Math.max(1, speakerLaneEnds.size());

        record RawEvent(String label, String detail, double start, double end, String kind, String cssClass) {}
        List<RawEvent> rawEvents = new ArrayList<>();
        for (SceneBoundary sb : scenes) {
            double start = sb.getStartTimeSeconds() != null ? sb.getStartTimeSeconds() : 0;
            double end = sb.getEndTimeSeconds() != null ? sb.getEndTimeSeconds() : start;
            int idx = sb.getSceneIndex() != null ? sb.getSceneIndex() + 1 : rawEvents.size() + 1;
            rawEvents.add(new RawEvent("Scene " + idx, "Scene cut", start, end, "scene", "timeline-event-item event-scene"));
        }
        for (AnalysisEvent e : events) {
            if ("speaker".equals(e.getType())) continue;
            double start = e.getStartTimeSeconds() != null ? e.getStartTimeSeconds() : 0;
            double end = e.getEndTimeSeconds() != null ? e.getEndTimeSeconds() : start;
            String type = e.getType() != null ? e.getType() : "event";
            String detail = type;
            if (e.getConfidence() != null) {
                detail += " · " + Math.round(e.getConfidence() * 100) + "%";
            }
            String css = "timeline-event-item event-" + type.replaceAll("[^a-zA-Z0-9_-]", "");
            rawEvents.add(new RawEvent(e.getLabel() != null ? e.getLabel() : type, detail, start, end, type, css));
        }
        rawEvents.sort(Comparator.comparingDouble(RawEvent::start));
        List<TimelineItem> eventItems = new ArrayList<>();
        List<Double> eventLaneEnds = new ArrayList<>();
        for (RawEvent re : rawEvents) {
            int lane = assignLane(eventLaneEnds, re.start(), re.end());
            eventItems.add(timelineItem(re.kind(), re.label(), re.detail(), re.start(), re.end(),
                duration, lane, re.cssClass()));
        }
        int eventLaneCount = Math.max(1, eventLaneEnds.size());

        List<TimelineEventFilter> eventFilters = new ArrayList<>();
        if (!eventItems.isEmpty()) {
            eventFilters.add(new TimelineEventFilter("All events", "", ""));
            boolean hasScene = eventItems.stream().anyMatch(i -> "scene".equals(i.kind()));
            boolean hasVision = eventItems.stream().anyMatch(i -> "vision".equals(i.kind()));
            if (hasScene) eventFilters.add(new TimelineEventFilter("Scene cuts", "scene", ""));
            if (hasVision) eventFilters.add(new TimelineEventFilter("Vision", "vision", ""));
            Set<String> audioLabels = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (TimelineItem item : eventItems) {
                if ("audio".equals(item.kind()) && item.label() != null && !item.label().isBlank()) {
                    audioLabels.add(item.label());
                }
            }
            for (String label : audioLabels) {
                eventFilters.add(new TimelineEventFilter(label, "audio", label));
            }
        }

        List<TimelineItem> highlightItems = new ArrayList<>();
        List<ClipSuggestion> sortedSuggestions = new ArrayList<>(suggestions);
        sortedSuggestions.sort(Comparator.comparingDouble(s -> s.getStartTimeSeconds() != null ? s.getStartTimeSeconds() : 0));
        for (ClipSuggestion s : sortedSuggestions) {
            double start = s.getStartTimeSeconds() != null ? s.getStartTimeSeconds() : 0;
            double end = s.getEndTimeSeconds() != null ? s.getEndTimeSeconds() : start;
            String detail = "Score " + s.getMomentScorePercent() + "%"
                + (Boolean.TRUE.equals(s.getIsSelected()) ? " · selected" : "");
            String css = "timeline-highlight-item" + (Boolean.TRUE.equals(s.getIsSelected()) ? " selected" : "");
            highlightItems.add(timelineItem("highlight", s.getTitle() != null ? s.getTitle() : "Highlight",
                detail, start, end, duration, 0, css));
        }

        List<TimelineTick> ticks = new ArrayList<>();
        for (int i = 0; i <= 4; i++) {
            int pct = i * 25;
            ticks.add(new TimelineTick(formatTime(duration * pct / 100.0), String.format(Locale.ROOT, "%.2f", (double) pct)));
        }

        return timeline
            .data("pageTitle", "Timeline - " + job.getOriginalFilename())
            .data("job", job)
            .data("jobId", id.toString())
            .data("durationSeconds", duration)
            .data("formattedDuration", formatTime(duration))
            .data("transcriptItems", transcriptItems)
            .data("speakerItems", speakerItems)
            .data("eventItems", eventItems)
            .data("eventFilters", eventFilters)
            .data("highlightItems", highlightItems)
            .data("speakerLaneCount", speakerLaneCount)
            .data("eventLaneCount", eventLaneCount)
            .data("speakerTrackHeight", speakerLaneCount * 32 + 8)
            .data("eventTrackHeight", eventLaneCount * 32 + 8)
            .data("ticks", ticks)
            .render();
    }

    private int assignLane(List<Double> laneEnds, double start, double end) {
        for (int i = 0; i < laneEnds.size(); i++) {
            if (laneEnds.get(i) <= start + 0.05) {
                laneEnds.set(i, end);
                return i;
            }
        }
        laneEnds.add(end);
        return laneEnds.size() - 1;
    }

    private TimelineItem timelineItem(String kind, String label, String detail,
                                      double rawStart, double rawEnd, double duration,
                                      int lane, String cssClass) {
        double start = Math.max(0, rawStart);
        double end = Math.max(start, rawEnd);
        if (start > duration) start = duration;
        if (end > duration) end = duration;
        double left = duration > 0 ? (start / duration) * 100.0 : 0;
        double width = duration > 0 ? ((end - start) / duration) * 100.0 : 0;
        if (left > 100) left = 100;
        if (width < 0.35) width = 0.35;
        if (left + width > 100) width = Math.max(0.35, 100 - left);
        return new TimelineItem(kind, label, detail, start, end,
            String.format(Locale.ROOT, "%.2f", left),
            String.format(Locale.ROOT, "%.2f", width),
            formatTime(start), formatTime(end), lane, lane * 32, cssClass);
    }

    // ─── Moment Explorer ───────────────────────────────────

    public record SignalView(String key, String label, double value, String valueText) {}
    public record FilterOption(String key, String label) {}
    public record MomentView(ClipSuggestion suggestion, double score, int scorePercent,
                             List<SignalView> signals, String excerpt, String topSignalLabel) {}

    @GET
    @Path("job/{id}/moments")
    public String momentsPage(@PathParam("id") UUID id,
                              @QueryParam("minScore") Integer minScore,
                              @QueryParam("status") String status,
                              @QueryParam("signal") String signal,
                              @QueryParam("q") String q,
                              @QueryParam("sort") String sort) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return notFound();

        int min = minScore == null ? 0 : Math.max(0, Math.min(100, minScore));
        String statusFilter = (status == null || status.isBlank()) ? "all" : status;
        if (!Set.of("all", "selected", "unselected", "locked").contains(statusFilter)) statusFilter = "all";
        String signalFilter = signal == null ? "" : signal;
        String query = q == null ? "" : q.trim();
        String sortBy = (sort == null || sort.isBlank()) ? "score" : sort;
        if (!Set.of("score", "confidence", "start", "end").contains(sortBy)) sortBy = "score";

        List<WordTimestamp> words = loadWordsForDisplay(job);
        List<SceneBoundary> scenes = sceneRepo.findByJobIdOrderBySceneIndex(id);
        List<AnalysisEvent> events = analysisEventRepo.findByJobIdOrderByStart(id);
        List<ClipSuggestion> allSuggestions = videoService.getSuggestions(id);
        String prompt = job.getAnalysisPrompt();
        if (prompt == null || prompt.isBlank()) prompt = config.getAnalysisPrompt();

        List<MomentView> allViews = new ArrayList<>();
        for (ClipSuggestion s : allSuggestions) {
            allViews.add(buildMomentView(s, words, scenes, events, prompt));
        }
        String needle = query.toLowerCase(Locale.ROOT);
        List<MomentView> filtered = new ArrayList<>();
        for (MomentView mv : allViews) {
            ClipSuggestion s = mv.suggestion();
            if (mv.scorePercent() < min) continue;
            if ("selected".equals(statusFilter) && !Boolean.TRUE.equals(s.getIsSelected())) continue;
            if ("unselected".equals(statusFilter) && Boolean.TRUE.equals(s.getIsSelected())) continue;
            if ("locked".equals(statusFilter) && !Boolean.TRUE.equals(s.getIsLocked())) continue;
            if (!signalFilter.isBlank()) {
                boolean found = mv.signals().stream().anyMatch(sig -> sig.key().equals(signalFilter) && sig.value() > 0.0);
                if (!found) continue;
            }
            if (!needle.isEmpty()) {
                String haystack = ((s.getTitle() != null ? s.getTitle() : "") + " "
                    + (s.getReason() != null ? s.getReason() : "") + " "
                    + (mv.excerpt() != null ? mv.excerpt() : "")).toLowerCase(Locale.ROOT);
                if (!haystack.contains(needle)) continue;
            }
            filtered.add(mv);
        }
        Comparator<MomentView> comparator = switch (sortBy) {
            case "confidence" -> Comparator.comparingDouble((MomentView m) ->
                m.suggestion().getConfidenceScore() != null ? m.suggestion().getConfidenceScore() : 0).reversed();
            case "start" -> Comparator.comparingDouble(m ->
                m.suggestion().getStartTimeSeconds() != null ? m.suggestion().getStartTimeSeconds() : 0);
            case "end" -> Comparator.comparingDouble(m ->
                m.suggestion().getEndTimeSeconds() != null ? m.suggestion().getEndTimeSeconds() : 0);
            default -> Comparator.comparingDouble(MomentView::score).reversed();
        };
        filtered.sort(comparator.thenComparingDouble(m ->
            m.suggestion().getStartTimeSeconds() != null ? m.suggestion().getStartTimeSeconds() : 0));

        List<FilterOption> signalOptions = new ArrayList<>();
        for (Map.Entry<String, String> e : MomentScoringService.signalLabels().entrySet()) {
            if (!"llm_confidence".equals(e.getKey())) {
                signalOptions.add(new FilterOption(e.getKey(), e.getValue()));
            }
        }

        return moments
            .data("pageTitle", "Moment Explorer - " + job.getOriginalFilename())
            .data("job", job)
            .data("jobId", id.toString())
            .data("moments", filtered)
            .data("totalCount", allViews.size())
            .data("filteredCount", filtered.size())
            .data("selectedCount", videoService.countSelected(id))
            .data("minScore", min)
            .data("statusFilter", statusFilter)
            .data("signalFilter", signalFilter)
            .data("q", query)
            .data("sort", sortBy)
            .data("signalOptions", signalOptions)
            .render();
    }

    private MomentView buildMomentView(ClipSuggestion s, List<WordTimestamp> words,
                                       List<SceneBoundary> scenes, List<AnalysisEvent> events,
                                       String prompt) {
        double score;
        Map<String, Double> contributions;
        if (s.getMomentScore() != null && s.getScoreBreakdown() != null && !s.getScoreBreakdown().isBlank()) {
            score = s.getMomentScore();
            contributions = momentScoringService.parseBreakdown(s.getScoreBreakdown());
        } else {
            MomentScoringService.MomentScore ms = momentScoringService.score(s, words, scenes, events, prompt);
            score = ms.score();
            contributions = ms.contributions();
        }
        List<SignalView> signals = new ArrayList<>();
        for (Map.Entry<String, Double> e : contributions.entrySet()) {
            double v = e.getValue() != null ? e.getValue() : 0;
            if (v <= 0.0001) continue;
            signals.add(new SignalView(e.getKey(), MomentScoringService.labelForSignal(e.getKey()),
                v, String.format(Locale.ROOT, "%.2f", v)));
        }
        signals.sort(Comparator.comparingDouble(SignalView::value).reversed());
        String topSignal = signals.isEmpty() ? "" : signals.get(0).label();
        String excerpt = buildExcerpt(words, s.getStartTimeSeconds(), s.getEndTimeSeconds());
        int pct = (int) Math.round(score * 100);
        return new MomentView(s, score, pct, signals, excerpt, topSignal);
    }

    private String buildExcerpt(List<WordTimestamp> words, Double startD, Double endD) {
        if (words == null || words.isEmpty() || startD == null || endD == null) return "";
        double start = startD;
        double end = endD;
        StringBuilder sb = new StringBuilder();
        for (WordTimestamp w : words) {
            double mid = (w.start() + w.end()) / 2.0;
            if (mid < start || mid > end) continue;
            if (sb.length() > 0) {
                if (sb.length() + w.word().length() + 1 > 220) {
                    return sb + " …";
                }
                sb.append(' ');
            }
            sb.append(w.word());
        }
        return sb.toString();
    }

    @POST
    @Path("job/{id}/moments/{sid}/toggle")
    @Produces(MediaType.TEXT_HTML)
    public String toggleMoment(@PathParam("id") UUID jobId, @PathParam("sid") UUID sid) {
        videoService.toggleSuggestion(jobId, sid);
        return renderMomentRow(jobId, sid);
    }

    @POST
    @Path("job/{id}/moments/{sid}/lock")
    @Produces(MediaType.TEXT_HTML)
    public String toggleMomentLock(@PathParam("id") UUID jobId, @PathParam("sid") UUID sid) {
        videoService.toggleSuggestionLock(jobId, sid);
        return renderMomentRow(jobId, sid);
    }

    private String renderMomentRow(UUID jobId, UUID sid) {
        VideoJob job = videoService.getJob(jobId);
        if (job == null) return "<div class=\"notification is-warning\">Job not found.</div>";
        ClipSuggestion found = null;
        for (ClipSuggestion cs : videoService.getSuggestions(jobId)) {
            if (cs.getId().equals(sid)) { found = cs; break; }
        }
        if (found == null) return "<div class=\"notification is-warning\">Suggestion not found.</div>";
        List<WordTimestamp> words = loadWordsForDisplay(job);
        List<SceneBoundary> scenes = sceneRepo.findByJobIdOrderBySceneIndex(jobId);
        List<AnalysisEvent> events = analysisEventRepo.findByJobIdOrderByStart(jobId);
        String prompt = job.getAnalysisPrompt();
        if (prompt == null || prompt.isBlank()) prompt = config.getAnalysisPrompt();
        MomentView mv = buildMomentView(found, words, scenes, events, prompt);
        return fragmentsMomentRow
            .data("m", mv)
            .data("jobId", jobId.toString())
            .render();
    }

    // ─── Results ──────────────────────────────────────────

    @GET
    @Path("job/{id}/results")
    public String resultsPage(@PathParam("id") UUID id) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return notFound();

        return results
            .data("pageTitle", "Results - " + job.getOriginalFilename())
            .data("job", job)
            .data("clips", clipRepo.findByJobId(id))
            .render();
    }

    // ─── Clip API ─────────────────────────────────────────

    @GET
    @Path("api/clips/{id}/video")
    @Produces("video/mp4")
    public Response downloadClip(@PathParam("id") UUID clipId,
                                 @jakarta.ws.rs.core.Context HttpHeaders headers) {
        Clip clip = clipRepo.findById(clipId);
        if (clip == null) return Response.status(404).build();

        java.nio.file.Path file = Paths.get(clip.getFilePath());
        if (!Files.exists(file)) return Response.status(404).build();

        String filename = clip.getFilename().replace("\"", "");
        return serveFileWithRanges(file, "video/mp4",
            "attachment; filename=\"" + filename + "\"", headers.getHeaderString("Range"));
    }

    @GET
    @Path("api/clips/{id}/preview")
    @Produces("video/mp4")
    public Response previewClip(@PathParam("id") UUID clipId,
                                @jakarta.ws.rs.core.Context HttpHeaders headers) {
        Clip clip = clipRepo.findById(clipId);
        if (clip == null) return Response.status(404).build();

        java.nio.file.Path file = Paths.get(clip.getFilePath());
        if (!Files.exists(file)) return Response.status(404).build();

        return serveFileWithRanges(file, "video/mp4", "inline", headers.getHeaderString("Range"));
    }

    // ─── Job Video Endpoint ───────────────────────────────

    @GET
    @Path("job/{id}/video")
    public Response getJobVideo(@PathParam("id") UUID id, @jakarta.ws.rs.core.Context HttpHeaders headers) {
        VideoJob job = videoService.getJob(id);
        if (job == null) return Response.status(404).build();

        java.nio.file.Path file = Paths.get(job.getFilePath());
        if (!Files.exists(file)) return Response.status(404).build();

        return serveFileWithRanges(file, "video/mp4", "inline", headers.getHeaderString("Range"));
    }

    /**
     * Streams a file with HTTP Range support, avoiding loading the whole range
     * into memory (previous implementation allocated a byte[] of the range size).
     */
    private Response serveFileWithRanges(java.nio.file.Path file, String contentType, String disposition, String rangeHeader) {
        try {
            long fileSize = Files.size(file);
            if (fileSize == 0) {
                return Response.ok().header("Content-Type", contentType)
                    .header("Content-Length", 0).build();
            }
            long start = 0;
            long end = fileSize - 1;
            boolean partial = false;
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                String spec = rangeHeader.substring(6).split(",")[0].trim();
                String[] parts = spec.split("-", -1);
                try {
                    if (parts.length == 2) {
                        if (!parts[0].isEmpty()) {
                            start = Long.parseLong(parts[0]);
                            if (!parts[1].isEmpty()) {
                                end = Long.parseLong(parts[1]);
                            }
                        } else if (!parts[1].isEmpty()) {
                            long suffix = Long.parseLong(parts[1]);
                            start = Math.max(0, fileSize - suffix);
                        }
                        if (end >= fileSize) end = fileSize - 1;
                        if (start < 0 || start >= fileSize || end < start) {
                            return Response.status(416)
                                .header("Content-Range", "bytes */" + fileSize)
                                .build();
                        }
                        partial = true;
                    }
                } catch (NumberFormatException nfe) {
                    warn("[OvcController] Ignoring malformed Range header: " + rangeHeader);
                    start = 0;
                    end = fileSize - 1;
                    partial = false;
                }
            }
            final long fStart = start;
            final long fLength = end - start + 1;
            StreamingOutput stream = output -> {
                try (InputStream in = Files.newInputStream(file)) {
                    long toSkip = fStart;
                    while (toSkip > 0) {
                        long skipped = in.skip(toSkip);
                        if (skipped <= 0) {
                            if (in.read() < 0) break;
                            toSkip--;
                        } else {
                            toSkip -= skipped;
                        }
                    }
                    byte[] buffer = new byte[8192];
                    long remaining = fLength;
                    while (remaining > 0) {
                        int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (read < 0) break;
                        output.write(buffer, 0, read);
                        remaining -= read;
                    }
                } catch (IOException e) {
                    // Client disconnect during video streaming is normal
                    warn("[OvcController] Video stream ended early: " + e.getMessage());
                }
            };
            var builder = partial ? Response.status(206) : Response.ok();
            builder.header("Content-Type", contentType)
                .header("Accept-Ranges", "bytes")
                .header("Content-Length", fLength);
            if (partial) {
                builder.header("Content-Range", "bytes " + start + "-" + end + "/" + fileSize);
            }
            if (disposition != null) {
                builder.header("Content-Disposition", disposition);
            }
            return builder.entity(stream).build();
        } catch (IOException e) {
            error("[OvcController] Failed to serve file " + file + ": " + e.getMessage(), e);
            return Response.serverError().build();
        }
    }

    // ─── Jobs list ────────────────────────────────────────

    @GET
    @Path("jobs")
    public String jobsList() {
        return index
            .data("pageTitle", "Clippy")
            .data("jobs", videoService.getAllJobs())
            .render();
    }

    public record ProgressStep(String label, String state, boolean isLast) {}

    private List<ProgressStep> computeProgressSteps(String status) {
        String[] labels = {"Upload", "Transcribe", "Analyze", "Clips", "Done"};
        int order = switch (status) {
            case "UPLOADED" -> 1;
            case "TRANSCRIBING" -> 2;
            case "TRANSCRIPTION_REVIEW" -> 3;
            case "ANALYZING" -> 3;
            case "SUGGESTIONS_READY" -> 4;
            case "CLIPPING" -> 5;
            case "COMPLETED" -> 6;
            default -> 0;
        };
        List<ProgressStep> steps = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            String state;
            if (order == 0) {
                state = "failed";
            } else if (i + 1 < order) {
                state = "completed";
            } else if (i + 1 == order) {
                state = "active";
            } else {
                state = "pending";
            }
            steps.add(new ProgressStep(labels[i], state, i == labels.length - 1));
        }
        return steps;
    }

    // ─── Helpers ─────────────────────────────────────────

    private URI redirectWithError(String path, String errorMessage) {
        String encoded = URLEncoder.encode(errorMessage == null ? "" : errorMessage, StandardCharsets.UTF_8);
        return URI.create(path + "?error=" + encoded);
    }

    private String escapeHtml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;");
    }

    private String notFound() {
        String html = notFoundTemplate
            .data("pageTitle", "Not Found")
            .render();
        throw new jakarta.ws.rs.WebApplicationException(
            Response.status(Response.Status.NOT_FOUND)
                .type(MediaType.TEXT_HTML)
                .entity(html)
                .build());
    }
}
