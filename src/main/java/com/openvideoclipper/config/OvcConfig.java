package com.openvideoclipper.config;

import com.openvideoclipper.utils.StorageUtils;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Named;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import static com.openvideoclipper.utils.LogUtil.error;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;

@ApplicationScoped
@Named("OvcConfig")
public class OvcConfig {

    @ConfigProperty(name = "ovc.storage.path", defaultValue = "DEFAULT")
    String storagePathStr;

    @ConfigProperty(name = "ovc.llm.provider", defaultValue = "ollama")
    String llmProvider;

    @ConfigProperty(name = "ovc.ollama.url", defaultValue = "http://localhost:11434")
    String ollamaUrl;

    @ConfigProperty(name = "ovc.ollama.model", defaultValue = "qwen2.5")
    String ollamaModel;

    @ConfigProperty(name = "ovc.bionic.url", defaultValue = "http://localhost:1234/v1")
    String bionicUrl;

    // Optional. Leave unset in application.properties (empty values break SmallRye startup).
    @ConfigProperty(name = "ovc.bionic.api-key")
    Optional<String> bionicApiKeyOpt;

    String bionicApiKey = "";

    @ConfigProperty(name = "ovc.bionic.model")
    Optional<String> bionicModelOpt;

    String bionicModel = "";

    @ConfigProperty(name = "ovc.bionic.analysis-model", defaultValue = BionicModelSuggestions.DEFAULT_ANALYSIS_MODEL)
    String bionicAnalysisModel;

    @ConfigProperty(name = "ovc.bionic.refinement-model")
    Optional<String> bionicRefinementModelOpt;

    String bionicRefinementModel = "";

    @ConfigProperty(name = "ovc.bionic.vision-model", defaultValue = BionicModelSuggestions.DEFAULT_VISION_MODEL)
    String bionicVisionModel;

    @ConfigProperty(name = "ovc.ollama.num-gpu", defaultValue = "-1")
    int ollamaNumGpu;

    @ConfigProperty(name = "ovc.ollama.num-ctx", defaultValue = "0")
    int ollamaNumCtx;

    // Optional. defaultValue="" would break startup: SmallRye converts "" to null (SRCFG00040).
    @ConfigProperty(name = "ovc.ollama.keep-alive")
    Optional<String> ollamaKeepAliveOpt;

    String ollamaKeepAlive = "";

    @ConfigProperty(name = "ovc.transcription.provider", defaultValue = "parakeet")
    String transcriptionProvider;

    @ConfigProperty(name = "ovc.transcription.batch-size", defaultValue = "10")
    int transcriptionBatchSize;

    @ConfigProperty(name = "ovc.transcription.model", defaultValue = "large-v3")
    String transcriptionModel;

    @ConfigProperty(name = "ovc.transcription.cache-path")
    Optional<String> transcriptionCachePathOpt;

    String transcriptionCachePath = "";

    @ConfigProperty(name = "ovc.analysis.model", defaultValue = "qwen2.5")
    String analysisModel;

    String refinementModel = "";

    @ConfigProperty(name = "ovc.analysis.temperature", defaultValue = "0.0")
    double analysisTemperature;

    @ConfigProperty(name = "ovc.analysis.segment-size", defaultValue = "500")
    int analysisSegmentSize;

    @ConfigProperty(name = "ovc.analysis.overlap-words", defaultValue = "0")
    int analysisOverlapWords;

    @ConfigProperty(name = "ovc.analysis.timeout-minutes", defaultValue = "5")
    int analysisTimeoutMinutes;

    @ConfigProperty(name = "ovc.analysis.max-suggestions", defaultValue = "15")
    int analysisMaxSuggestions;

    String analysisPrompt = "Identify the most interesting, exciting, funny, or key sections that would make good standalone video clips. Each suggestion MUST represent a complete, clippable moment \u2014 aim for 15\u201390 seconds per clip. Avoid very short snippets (under 10 seconds) unless the moment is extremely punchy. Prioritize segments with natural start and end boundaries (complete sentences, topic transitions).";

    @ConfigProperty(name = "ovc.clip.codec", defaultValue = "copy")
    String clipCodec;

    @ConfigProperty(name = "ovc.clip.format", defaultValue = "mp4")
    String clipFormat;

    @ConfigProperty(name = "ovc.vision.enabled", defaultValue = "false")
    boolean visionEnabled;

    @ConfigProperty(name = "ovc.vision.model", defaultValue = "gemma4:12b")
    String visionModel;

    @ConfigProperty(name = "ovc.vision.frame-interval", defaultValue = "2")
    int visionFrameInterval;

    @ConfigProperty(name = "ovc.vision.max-frames", defaultValue = "240")
    int visionMaxFrames;

    @ConfigProperty(name = "ovc.vision.batch-size", defaultValue = "8")
    int visionBatchSize;

    @ConfigProperty(name = "ovc.vision.refine-enabled", defaultValue = "true")
    boolean visionRefineEnabled;

    @ConfigProperty(name = "ovc.vision.refine-threshold", defaultValue = "0.6")
    double visionRefineThreshold;

    @ConfigProperty(name = "ovc.audio-events.enabled", defaultValue = "false")
    boolean audioEventsEnabled;

    @ConfigProperty(name = "ovc.audio-events.model", defaultValue = "MIT/ast-finetuned-audioset-10-10-0.4593")
    String audioEventsModel;

    @ConfigProperty(name = "ovc.audio-events.threshold", defaultValue = "0.35")
    double audioEventsThreshold;

    @ConfigProperty(name = "ovc.audio-events.min-duration", defaultValue = "1.0")
    double audioEventsMinDuration;

    @ConfigProperty(name = "ovc.audio-events.merge-gap", defaultValue = "0.5")
    double audioEventsMergeGap;

    @ConfigProperty(name = "ovc.face-tracking.enabled", defaultValue = "true")
    boolean faceTrackingEnabled;

    // Native render hardware encoder: auto | none | nvenc | qsv | amf | videotoolbox | vaapi
    @ConfigProperty(name = "ovc.render.hw-accel", defaultValue = "auto")
    String renderHwAccel;

    private Path storagePath;
    private boolean configured;
    private Path configFilePath;

    @PostConstruct
    void init() {
        this.ollamaKeepAlive = ollamaKeepAliveOpt.orElse("");
        this.transcriptionCachePath = transcriptionCachePathOpt.orElse("");
        this.bionicApiKey = bionicApiKeyOpt.orElse("");
        this.bionicModel = bionicModelOpt.orElse("");
        this.bionicRefinementModel = bionicRefinementModelOpt.orElse("");
        this.llmProvider = normalizeLlmProvider(this.llmProvider);
        String userHome = System.getProperty("user.home", ".");
        Path configDir = Paths.get(userHome, ".ovc");
        configFilePath = configDir.resolve("config.properties");
        if (Files.exists(configFilePath)) {
            loadFromFile();
        } else {
            if ("DEFAULT".equals(storagePathStr)) {
                this.storagePath = StorageUtils.getDefaultStoragePath();
            } else {
                this.storagePath = Paths.get(storagePathStr).toAbsolutePath().normalize();
            }
            this.configured = false;
        }

        try {
            Files.createDirectories(storagePath);
        } catch (IOException e) {
            error("Failed to create storage directory: " + storagePath, e);
        }
    }

    private void loadFromFile() {
        Properties props = new Properties();
        try (var in = Files.newInputStream(configFilePath)) {
            props.load(in);
            String pathFromProps = props.getProperty("storage.path");
            if (pathFromProps != null) {
                this.storagePath = Paths.get(pathFromProps).toAbsolutePath().normalize();
            } else if ("DEFAULT".equals(storagePathStr)) {
                this.storagePath = StorageUtils.getDefaultStoragePath();
            } else {
                this.storagePath = Paths.get(storagePathStr).toAbsolutePath().normalize();
            }
            this.llmProvider = normalizeLlmProvider(props.getProperty("llm.provider", llmProvider));
            this.ollamaUrl = props.getProperty("ollama.url", ollamaUrl);
            this.ollamaModel = props.getProperty("ollama.model", ollamaModel);
            this.bionicUrl = props.getProperty("bionic.url", bionicUrl);
            this.bionicApiKey = props.getProperty("bionic.api-key", bionicApiKey);
            this.bionicModel = props.getProperty("bionic.model", bionicModel);
            boolean hasExplicitBionicAnalysis = props.containsKey("bionic.analysis-model");
            boolean hasExplicitBionicVision = props.containsKey("bionic.vision-model");
            this.bionicAnalysisModel = props.getProperty("bionic.analysis-model", bionicAnalysisModel);
            this.bionicRefinementModel = props.getProperty("bionic.refinement-model", bionicRefinementModel);
            this.bionicVisionModel = props.getProperty("bionic.vision-model", bionicVisionModel);
            if (!hasExplicitBionicAnalysis && bionicModel != null && !bionicModel.isBlank()) {
                this.bionicAnalysisModel = bionicModel;
            }
            if (!hasExplicitBionicVision && bionicModel != null && !bionicModel.isBlank()) {
                this.bionicVisionModel = bionicModel;
            }
            this.ollamaNumGpu = Integer.parseInt(props.getProperty("ollama.num-gpu", String.valueOf(ollamaNumGpu)));
            this.ollamaNumCtx = Integer.parseInt(props.getProperty("ollama.num-ctx", String.valueOf(ollamaNumCtx)));
            this.ollamaKeepAlive = props.getProperty("ollama.keep-alive", ollamaKeepAlive);
            this.transcriptionProvider = props.getProperty("transcription.provider", transcriptionProvider);
            this.transcriptionModel = props.getProperty("transcription.model", transcriptionModel);
            this.transcriptionCachePath = props.getProperty("transcription.cache-path", transcriptionCachePath);
            this.transcriptionBatchSize = Integer.parseInt(props.getProperty("transcription.batch-size", String.valueOf(transcriptionBatchSize)));
            this.analysisModel = props.getProperty("analysis.model", analysisModel);
            this.refinementModel = props.getProperty("analysis.refinement-model", refinementModel);
            this.analysisTemperature = Double.parseDouble(props.getProperty("analysis.temperature", String.valueOf(analysisTemperature)));
            this.analysisSegmentSize = Integer.parseInt(props.getProperty("analysis.segment-size", String.valueOf(analysisSegmentSize)));
            this.analysisOverlapWords = Integer.parseInt(props.getProperty("analysis.overlap-words", String.valueOf(analysisOverlapWords)));
            this.analysisTimeoutMinutes = Integer.parseInt(props.getProperty("analysis.timeout-minutes", String.valueOf(analysisTimeoutMinutes)));
            this.analysisMaxSuggestions = Integer.parseInt(props.getProperty("analysis.max-suggestions", String.valueOf(analysisMaxSuggestions)));
            this.analysisPrompt = props.getProperty("analysis.prompt", analysisPrompt);
            this.clipCodec = props.getProperty("clip.codec", clipCodec);
            this.clipFormat = props.getProperty("clip.format", clipFormat);
            this.visionEnabled = Boolean.parseBoolean(props.getProperty("vision.enabled", String.valueOf(visionEnabled)));
            this.visionModel = props.getProperty("vision.model", visionModel);
            this.visionFrameInterval = Integer.parseInt(props.getProperty("vision.frame-interval", String.valueOf(visionFrameInterval)));
            this.visionMaxFrames = Integer.parseInt(props.getProperty("vision.max-frames", String.valueOf(visionMaxFrames)));
            this.visionBatchSize = Integer.parseInt(props.getProperty("vision.batch-size", String.valueOf(visionBatchSize)));
            this.visionRefineEnabled = Boolean.parseBoolean(props.getProperty("vision.refine-enabled", String.valueOf(visionRefineEnabled)));
            this.visionRefineThreshold = Double.parseDouble(props.getProperty("vision.refine-threshold", String.valueOf(visionRefineThreshold)));
            this.audioEventsEnabled = Boolean.parseBoolean(props.getProperty("audio-events.enabled", String.valueOf(audioEventsEnabled)));
            this.audioEventsModel = props.getProperty("audio-events.model", audioEventsModel);
            this.audioEventsThreshold = Double.parseDouble(props.getProperty("audio-events.threshold", String.valueOf(audioEventsThreshold)));
            this.audioEventsMinDuration = Double.parseDouble(props.getProperty("audio-events.min-duration", String.valueOf(audioEventsMinDuration)));
            this.audioEventsMergeGap = Double.parseDouble(props.getProperty("audio-events.merge-gap", String.valueOf(audioEventsMergeGap)));
            this.faceTrackingEnabled = Boolean.parseBoolean(props.getProperty("face-tracking.enabled", String.valueOf(faceTrackingEnabled)));
            this.renderHwAccel = com.openvideoclipper.service.studio.HwAccelProvider.normalizeMode(
                props.getProperty("render.hw-accel", renderHwAccel));
            this.configured = Boolean.parseBoolean(props.getProperty("configured", "false"));

            try {
                Files.createDirectories(storagePath);
            } catch (IOException e) {
                error("Failed to create storage directory from config: " + storagePath, e);
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to load config", e);
        }
    }

    public void save() {
        try {
            Files.createDirectories(configFilePath.getParent());
            Properties props = new Properties();
            props.setProperty("storage.path", storagePath.toString());
            props.setProperty("llm.provider", normalizeLlmProvider(llmProvider));
            props.setProperty("ollama.url", ollamaUrl);
            props.setProperty("ollama.model", ollamaModel);
            props.setProperty("bionic.url", bionicUrl);
            props.setProperty("bionic.api-key", bionicApiKey == null ? "" : bionicApiKey);
            props.setProperty("bionic.model", bionicModel == null ? "" : bionicModel);
            props.setProperty("bionic.analysis-model", bionicAnalysisModel == null ? "" : bionicAnalysisModel);
            props.setProperty("bionic.refinement-model", bionicRefinementModel == null ? "" : bionicRefinementModel);
            props.setProperty("bionic.vision-model", bionicVisionModel == null ? "" : bionicVisionModel);
            props.setProperty("ollama.num-gpu", String.valueOf(ollamaNumGpu));
            props.setProperty("ollama.num-ctx", String.valueOf(ollamaNumCtx));
            props.setProperty("ollama.keep-alive", ollamaKeepAlive == null ? "" : ollamaKeepAlive);
            props.setProperty("transcription.provider", transcriptionProvider);
            props.setProperty("transcription.model", transcriptionModel);
            props.setProperty("transcription.cache-path", transcriptionCachePath == null ? "" : transcriptionCachePath);
            props.setProperty("transcription.batch-size", String.valueOf(transcriptionBatchSize));
            props.setProperty("analysis.model", analysisModel);
            if (refinementModel != null && !refinementModel.isBlank()) {
                props.setProperty("analysis.refinement-model", refinementModel);
            }
            props.setProperty("analysis.temperature", String.valueOf(analysisTemperature));
            props.setProperty("analysis.segment-size", String.valueOf(analysisSegmentSize));
            props.setProperty("analysis.overlap-words", String.valueOf(analysisOverlapWords));
            props.setProperty("analysis.timeout-minutes", String.valueOf(analysisTimeoutMinutes));
            props.setProperty("analysis.max-suggestions", String.valueOf(analysisMaxSuggestions));
            if (analysisPrompt != null) {
                props.setProperty("analysis.prompt", analysisPrompt);
            }
            props.setProperty("clip.codec", clipCodec);
            props.setProperty("clip.format", clipFormat);
            props.setProperty("vision.enabled", String.valueOf(visionEnabled));
            props.setProperty("vision.model", visionModel);
            props.setProperty("vision.frame-interval", String.valueOf(visionFrameInterval));
            props.setProperty("vision.max-frames", String.valueOf(visionMaxFrames));
            props.setProperty("vision.batch-size", String.valueOf(visionBatchSize));
            props.setProperty("vision.refine-enabled", String.valueOf(visionRefineEnabled));
            props.setProperty("vision.refine-threshold", String.valueOf(visionRefineThreshold));
            props.setProperty("audio-events.enabled", String.valueOf(audioEventsEnabled));
            props.setProperty("audio-events.model", audioEventsModel == null ? "" : audioEventsModel);
            props.setProperty("audio-events.threshold", String.valueOf(audioEventsThreshold));
            props.setProperty("audio-events.min-duration", String.valueOf(audioEventsMinDuration));
            props.setProperty("audio-events.merge-gap", String.valueOf(audioEventsMergeGap));
            props.setProperty("face-tracking.enabled", String.valueOf(faceTrackingEnabled));
            props.setProperty("render.hw-accel", getRenderHwAccel());
            props.setProperty("configured", String.valueOf(configured));
            try (var out = Files.newOutputStream(configFilePath)) {
                props.store(out, "OVC Configuration");
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to save config", e);
        }
    }

    public Path getStoragePath() { return storagePath; }
    public void setStoragePath(Path storagePath) { this.storagePath = storagePath; }

    public static String normalizeLlmProvider(String provider) {
        if (provider != null && "bionic".equalsIgnoreCase(provider.trim())) {
            return "bionic";
        }
        return "ollama";
    }

    public String getLlmProvider() { return normalizeLlmProvider(llmProvider); }
    public void setLlmProvider(String llmProvider) { this.llmProvider = normalizeLlmProvider(llmProvider); }

    public boolean isBionicProvider() { return "bionic".equals(getLlmProvider()); }

    public String getOllamaUrl() { return ollamaUrl; }
    public void setOllamaUrl(String ollamaUrl) { this.ollamaUrl = ollamaUrl; }

    public String getOllamaModel() { return ollamaModel; }
    public void setOllamaModel(String ollamaModel) { this.ollamaModel = ollamaModel; }

    public String getBionicUrl() { return bionicUrl; }
    public void setBionicUrl(String bionicUrl) { this.bionicUrl = bionicUrl; }

    public String getBionicApiKey() { return bionicApiKey; }
    public void setBionicApiKey(String bionicApiKey) { this.bionicApiKey = bionicApiKey; }

    public String getBionicModel() { return bionicModel; }
    public void setBionicModel(String bionicModel) { this.bionicModel = bionicModel; }

    public String getBionicAnalysisModel() { return bionicAnalysisModel; }
    public void setBionicAnalysisModel(String bionicAnalysisModel) { this.bionicAnalysisModel = bionicAnalysisModel; }

    public String getBionicRefinementModel() { return bionicRefinementModel; }
    public void setBionicRefinementModel(String bionicRefinementModel) { this.bionicRefinementModel = bionicRefinementModel; }

    public String getBionicVisionModel() { return bionicVisionModel; }
    public void setBionicVisionModel(String bionicVisionModel) { this.bionicVisionModel = bionicVisionModel; }

    public int getOllamaNumGpu() { return ollamaNumGpu; }
    public void setOllamaNumGpu(int ollamaNumGpu) { this.ollamaNumGpu = ollamaNumGpu; }

    public int getOllamaNumCtx() { return ollamaNumCtx; }
    public void setOllamaNumCtx(int ollamaNumCtx) { this.ollamaNumCtx = ollamaNumCtx; }

    public String getOllamaKeepAlive() { return ollamaKeepAlive; }
    public void setOllamaKeepAlive(String ollamaKeepAlive) { this.ollamaKeepAlive = ollamaKeepAlive; }

    public String getTranscriptionProvider() { return transcriptionProvider; }
    public void setTranscriptionProvider(String transcriptionProvider) { this.transcriptionProvider = transcriptionProvider; }

    public int getTranscriptionBatchSize() { return transcriptionBatchSize; }
    public void setTranscriptionBatchSize(int transcriptionBatchSize) { this.transcriptionBatchSize = transcriptionBatchSize; }

    public String getTranscriptionModel() { return transcriptionModel; }
    public void setTranscriptionModel(String transcriptionModel) { this.transcriptionModel = transcriptionModel; }

    public String getTranscriptionCachePath() { return transcriptionCachePath; }
    public void setTranscriptionCachePath(String transcriptionCachePath) { this.transcriptionCachePath = transcriptionCachePath; }

    public String getAnalysisModel() { return analysisModel; }
    public void setAnalysisModel(String analysisModel) { this.analysisModel = analysisModel; }

    public String getRefinementModel() { return refinementModel; }
    public void setRefinementModel(String refinementModel) { this.refinementModel = refinementModel; }

    public double getAnalysisTemperature() { return analysisTemperature; }
    public void setAnalysisTemperature(double analysisTemperature) { this.analysisTemperature = analysisTemperature; }

    public int getAnalysisSegmentSize() { return analysisSegmentSize; }
    public void setAnalysisSegmentSize(int analysisSegmentSize) { this.analysisSegmentSize = analysisSegmentSize; }

    public int getAnalysisOverlapWords() { return analysisOverlapWords; }
    public void setAnalysisOverlapWords(int analysisOverlapWords) { this.analysisOverlapWords = analysisOverlapWords; }

    public int getAnalysisTimeoutMinutes() { return analysisTimeoutMinutes; }
    public void setAnalysisTimeoutMinutes(int analysisTimeoutMinutes) { this.analysisTimeoutMinutes = analysisTimeoutMinutes; }

    public int getAnalysisMaxSuggestions() { return analysisMaxSuggestions; }
    public void setAnalysisMaxSuggestions(int analysisMaxSuggestions) { this.analysisMaxSuggestions = analysisMaxSuggestions; }

    public String getAnalysisPrompt() { return analysisPrompt; }
    public void setAnalysisPrompt(String analysisPrompt) { this.analysisPrompt = analysisPrompt; }

    public String getClipCodec() { return clipCodec; }
    public void setClipCodec(String clipCodec) { this.clipCodec = clipCodec; }

    public String getClipFormat() { return clipFormat; }
    public void setClipFormat(String clipFormat) { this.clipFormat = clipFormat; }

    public boolean isVisionEnabled() { return visionEnabled; }
    public void setVisionEnabled(boolean visionEnabled) { this.visionEnabled = visionEnabled; }

    public String getVisionModel() { return visionModel; }
    public void setVisionModel(String visionModel) { this.visionModel = visionModel; }

    public int getVisionFrameInterval() { return visionFrameInterval; }
    public void setVisionFrameInterval(int visionFrameInterval) { this.visionFrameInterval = visionFrameInterval; }

    public int getVisionMaxFrames() { return visionMaxFrames; }
    public void setVisionMaxFrames(int visionMaxFrames) { this.visionMaxFrames = visionMaxFrames; }

    public int getVisionBatchSize() { return visionBatchSize; }
    public void setVisionBatchSize(int visionBatchSize) { this.visionBatchSize = visionBatchSize; }

    public boolean isVisionRefineEnabled() { return visionRefineEnabled; }
    public void setVisionRefineEnabled(boolean visionRefineEnabled) { this.visionRefineEnabled = visionRefineEnabled; }

    public double getVisionRefineThreshold() { return visionRefineThreshold; }
    public void setVisionRefineThreshold(double visionRefineThreshold) { this.visionRefineThreshold = visionRefineThreshold; }

    public boolean isAudioEventsEnabled() { return audioEventsEnabled; }
    public void setAudioEventsEnabled(boolean audioEventsEnabled) { this.audioEventsEnabled = audioEventsEnabled; }

    public String getAudioEventsModel() { return audioEventsModel; }
    public void setAudioEventsModel(String audioEventsModel) { this.audioEventsModel = audioEventsModel; }

    public double getAudioEventsThreshold() { return audioEventsThreshold; }
    public void setAudioEventsThreshold(double audioEventsThreshold) { this.audioEventsThreshold = audioEventsThreshold; }

    public double getAudioEventsMinDuration() { return audioEventsMinDuration; }
    public void setAudioEventsMinDuration(double audioEventsMinDuration) { this.audioEventsMinDuration = audioEventsMinDuration; }

    public double getAudioEventsMergeGap() { return audioEventsMergeGap; }
    public void setAudioEventsMergeGap(double audioEventsMergeGap) { this.audioEventsMergeGap = audioEventsMergeGap; }

    public boolean isFaceTrackingEnabled() { return faceTrackingEnabled; }
    public void setFaceTrackingEnabled(boolean faceTrackingEnabled) { this.faceTrackingEnabled = faceTrackingEnabled; }

    public String getRenderHwAccel() {
        return com.openvideoclipper.service.studio.HwAccelProvider.normalizeMode(renderHwAccel);
    }

    public void setRenderHwAccel(String renderHwAccel) {
        this.renderHwAccel = com.openvideoclipper.service.studio.HwAccelProvider.normalizeMode(renderHwAccel);
    }

    public boolean isConfigured() { return configured; }
    public void setConfigured(boolean configured) { this.configured = configured; }

    public Path getProjectVideoPath(UUID jobId) {
        Path p = storagePath.resolve(jobId.toString()).resolve("video");
        try { Files.createDirectories(p); } catch (IOException ignored) {}
        return p;
    }

    public Path getProjectTranscriptionPath(UUID jobId) {
        Path p = storagePath.resolve(jobId.toString()).resolve("transcription");
        try { Files.createDirectories(p); } catch (IOException ignored) {}
        return p;
    }

    public Path getProjectClipsPath(UUID jobId) {
        Path p = storagePath.resolve(jobId.toString()).resolve("clips");
        try { Files.createDirectories(p); } catch (IOException ignored) {}
        return p;
    }

    public Path getProjectFramesPath(UUID jobId) {
        Path p = storagePath.resolve(jobId.toString()).resolve("frames");
        try { Files.createDirectories(p); } catch (IOException ignored) {}
        return p;
    }

    public Path getProjectAssetsPath(UUID jobId) {
        Path p = storagePath.resolve(jobId.toString()).resolve("assets");
        createDirs(p);
        return p;
    }

    public Path getProjectRendersPath(UUID jobId) {
        Path p = storagePath.resolve(jobId.toString()).resolve("renders");
        createDirs(p);
        return p;
    }

    public Path getProjectTrackingPath(UUID jobId) {
        Path p = storagePath.resolve(jobId.toString()).resolve("tracking");
        createDirs(p);
        return p;
    }

    public Path getBrandsPath() {
        Path p = storagePath.resolve("brands");
        createDirs(p);
        return p;
    }

    public Path getToolsPath() {
        Path p = storagePath.resolve("tools");
        createDirs(p);
        return p;
    }

    public Path getDownloadsPath() {
        Path p = storagePath.resolve("downloads");
        createDirs(p);
        return p;
    }

    private static void createDirs(Path p) {
        try {
            Files.createDirectories(p);
        } catch (IOException e) {
            error("Failed to create directory " + p + ": " + e.getMessage(), e);
        }
    }
}
