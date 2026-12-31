package com.openvideoclipper.service;

import com.openvideoclipper.config.OvcConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.file.Path;
import java.nio.file.Paths;

@ApplicationScoped
public class SetupService {

    @Inject
    OvcConfig config;

    @Inject
    PrerequisiteService prereqService;

    public boolean isConfigured() {
        return config.isConfigured();
    }

    public void saveConfig(String storagePath, String ollamaUrl, String ollamaModel, String provider) {
        saveConfig(storagePath, ollamaUrl, ollamaModel, provider,
            config.getLlmProvider(), config.getBionicUrl(), config.getBionicApiKey(), config.getBionicModel());
    }

    public void saveConfig(String storagePath, String ollamaUrl, String ollamaModel, String provider,
                           String llmProvider, String bionicUrl, String bionicApiKey, String bionicModel) {
        saveConfig(storagePath, ollamaUrl, ollamaModel, provider,
            llmProvider, bionicUrl, bionicApiKey, bionicModel,
            config.getAnalysisModel(), config.getRefinementModel(), config.getVisionModel(),
            config.getBionicAnalysisModel(), config.getBionicRefinementModel(), config.getBionicVisionModel(),
            config.isAudioEventsEnabled(), config.getAudioEventsModel(), config.getAudioEventsThreshold(),
            config.getAudioEventsMinDuration(), config.getAudioEventsMergeGap(), config.isFaceTrackingEnabled(),
            config.getRenderHwAccel());
    }

    public void saveConfig(String storagePath, String ollamaUrl, String ollamaModel, String provider,
                           String llmProvider, String bionicUrl, String bionicApiKey, String bionicModel,
                           String analysisModel, String refinementModel, String visionModel,
                           String bionicAnalysisModel, String bionicRefinementModel, String bionicVisionModel,
                           boolean audioEventsEnabled, String audioEventsModel, double audioEventsThreshold,
                           double audioEventsMinDuration, double audioEventsMergeGap) {
        saveConfig(storagePath, ollamaUrl, ollamaModel, provider, llmProvider, bionicUrl, bionicApiKey,
            bionicModel, analysisModel, refinementModel, visionModel, bionicAnalysisModel, bionicRefinementModel,
            bionicVisionModel, audioEventsEnabled, audioEventsModel, audioEventsThreshold,
            audioEventsMinDuration, audioEventsMergeGap, config.isFaceTrackingEnabled(), config.getRenderHwAccel());
    }

    public void saveConfig(String storagePath, String ollamaUrl, String ollamaModel, String provider,
                           String llmProvider, String bionicUrl, String bionicApiKey, String bionicModel,
                           String analysisModel, String refinementModel, String visionModel,
                           String bionicAnalysisModel, String bionicRefinementModel, String bionicVisionModel,
                           boolean audioEventsEnabled, String audioEventsModel, double audioEventsThreshold,
                           double audioEventsMinDuration, double audioEventsMergeGap,
                           boolean faceTrackingEnabled, String renderHwAccel) {
        config.setStoragePath(Paths.get(storagePath).toAbsolutePath().normalize());
        config.setOllamaUrl(ollamaUrl);
        config.setOllamaModel(ollamaModel);
        config.setLlmProvider(llmProvider);
        if (bionicUrl != null && !bionicUrl.isBlank()) {
            config.setBionicUrl(bionicUrl.trim());
        }
        config.setBionicApiKey(bionicApiKey == null ? "" : bionicApiKey.trim());
        if (bionicModel != null) {
            config.setBionicModel(bionicModel.trim());
        }
        if (analysisModel != null && !analysisModel.isBlank()) {
            config.setAnalysisModel(analysisModel.trim());
        }
        if (refinementModel != null) {
            config.setRefinementModel(refinementModel.trim());
        }
        if (visionModel != null && !visionModel.isBlank()) {
            config.setVisionModel(visionModel.trim());
        }
        if (bionicAnalysisModel != null && !bionicAnalysisModel.isBlank()) {
            config.setBionicAnalysisModel(bionicAnalysisModel.trim());
        }
        if (bionicRefinementModel != null) {
            config.setBionicRefinementModel(bionicRefinementModel.trim());
        }
        if (bionicVisionModel != null && !bionicVisionModel.isBlank()) {
            config.setBionicVisionModel(bionicVisionModel.trim());
        }
        config.setAudioEventsEnabled(audioEventsEnabled);
        if (audioEventsModel != null && !audioEventsModel.isBlank()) {
            config.setAudioEventsModel(audioEventsModel.trim());
        }
        config.setAudioEventsThreshold(audioEventsThreshold);
        config.setAudioEventsMinDuration(audioEventsMinDuration);
        config.setAudioEventsMergeGap(audioEventsMergeGap);
        config.setFaceTrackingEnabled(faceTrackingEnabled);
        if (renderHwAccel != null && !renderHwAccel.isBlank()) {
            config.setRenderHwAccel(renderHwAccel);
        }
        config.setTranscriptionProvider(provider);
        config.setConfigured(true);
        config.save();
    }

    public void markNotConfigured() {
        config.setConfigured(false);
    }
}
