package com.openvideoclipper.service;

import com.openvideoclipper.config.OvcConfig;
import com.openvideoclipper.service.transcription.TranscriptionProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.List;

@ApplicationScoped
public class SettingsService {

    @Inject
    OvcConfig config;

    @Inject
    Instance<TranscriptionProvider> transcriptionProviders;

    @Inject
    LlmModelService llmModelService;

    public void saveSettings(
            String llmProvider,
            String bionicUrl,
            String bionicApiKey,
            String bionicModel,
            String bionicAnalysisModel,
            String bionicRefinementModel,
            String bionicVisionModel,
            String ollamaUrl,
            String ollamaModel,
            int ollamaNumGpu,
            int ollamaNumCtx,
            String ollamaKeepAlive,
            String provider,
            String transcriptionModel,
            String transcriptionCachePath,
            int transcriptionBatchSize,
            String analysisModel,
            String refinementModel,
            double analysisTemperature,
            int analysisSegmentSize,
            int analysisOverlapWords,
            int analysisTimeoutMinutes,
            int analysisMaxSuggestions,
            String analysisPrompt,
            String clipCodec,
            String clipFormat,
            boolean visionEnabled,
            String visionModel,
            int visionFrameInterval,
            int visionMaxFrames,
            int visionBatchSize,
            boolean visionRefineEnabled,
            double visionRefineThreshold,
            boolean audioEventsEnabled,
            String audioEventsModel,
            double audioEventsThreshold,
            double audioEventsMinDuration,
            double audioEventsMergeGap,
            boolean faceTrackingEnabled,
            String renderHwAccel
    ) {
        if (llmProvider != null && !llmProvider.isBlank()) {
            config.setLlmProvider(llmProvider.trim());
        }
        if (bionicUrl != null && !bionicUrl.isBlank()) {
            config.setBionicUrl(bionicUrl.trim());
        }
        if (bionicApiKey != null) {
            config.setBionicApiKey(bionicApiKey.trim());
        }
        if (bionicModel != null) {
            config.setBionicModel(bionicModel.trim());
        }
        if (bionicAnalysisModel != null) {
            config.setBionicAnalysisModel(bionicAnalysisModel.trim());
        }
        if (bionicRefinementModel != null) {
            config.setBionicRefinementModel(bionicRefinementModel.trim());
        }
        if (bionicVisionModel != null) {
            config.setBionicVisionModel(bionicVisionModel.trim());
        }
        if (ollamaUrl != null && !ollamaUrl.isBlank()) {
            config.setOllamaUrl(ollamaUrl.trim());
        }
        if (ollamaModel != null && !ollamaModel.isBlank()) {
            config.setOllamaModel(ollamaModel.trim());
        }
        config.setOllamaNumGpu(ollamaNumGpu);
        config.setOllamaNumCtx(ollamaNumCtx);
        if (ollamaKeepAlive != null) {
            config.setOllamaKeepAlive(ollamaKeepAlive.trim());
        }
        if (provider != null && !provider.isBlank()) {
            config.setTranscriptionProvider(provider.trim());
        }
        if (transcriptionModel != null && !transcriptionModel.isBlank()) {
            config.setTranscriptionModel(transcriptionModel.trim());
        }
        if (transcriptionCachePath != null) {
            config.setTranscriptionCachePath(transcriptionCachePath.trim());
        }
        config.setTranscriptionBatchSize(transcriptionBatchSize);
        if (analysisModel != null && !analysisModel.isBlank()) {
            config.setAnalysisModel(analysisModel.trim());
        }
        if (refinementModel != null) {
            config.setRefinementModel(refinementModel.trim());
        }
        config.setAnalysisTemperature(analysisTemperature);
        config.setAnalysisSegmentSize(analysisSegmentSize);
        config.setAnalysisOverlapWords(analysisOverlapWords);
        config.setAnalysisTimeoutMinutes(analysisTimeoutMinutes);
        config.setAnalysisMaxSuggestions(analysisMaxSuggestions);
        if (analysisPrompt != null) {
            config.setAnalysisPrompt(analysisPrompt.trim());
        }
        if (clipCodec != null && !clipCodec.isBlank()) {
            config.setClipCodec(clipCodec.trim());
        }
        if (clipFormat != null && !clipFormat.isBlank()) {
            config.setClipFormat(clipFormat.trim());
        }
        config.setVisionEnabled(visionEnabled);
        if (visionModel != null && !visionModel.isBlank()) {
            config.setVisionModel(visionModel.trim());
        }
        config.setVisionFrameInterval(visionFrameInterval);
        config.setVisionMaxFrames(visionMaxFrames);
        config.setVisionBatchSize(visionBatchSize);
        config.setVisionRefineEnabled(visionRefineEnabled);
        config.setVisionRefineThreshold(visionRefineThreshold);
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
        config.save();
    }

    public List<TranscriptionProvider> getAllTranscriptionProviders() {
        List<TranscriptionProvider> list = new ArrayList<>();
        for (TranscriptionProvider p : transcriptionProviders) {
            list.add(p);
        }
        return list;
    }

    public List<String> fetchModels() {
        return llmModelService.fetchModels();
    }

    public List<String> fetchOllamaModels() {
        return llmModelService.fetchModels("ollama", config.getOllamaUrl(), null);
    }

    public List<String> fetchBionicModels() {
        return llmModelService.fetchModels("bionic", config.getBionicUrl(), config.getBionicApiKey());
    }
}
