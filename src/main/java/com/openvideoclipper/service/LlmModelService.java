package com.openvideoclipper.service;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;

/**
 * Provider-aware model listing for the settings/setup UI.
 * Ollama uses GET /api/tags; Bionic uses OpenAI-compatible GET /models.
 */
@ApplicationScoped
public class LlmModelService {

    @Inject
    LlmClient llmClient;

    public List<String> fetchModels() {
        return llmClient.listModelsForActiveProvider();
    }

    public List<String> fetchModels(String provider, String url, String apiKey) {
        return llmClient.listModels(provider, url, apiKey);
    }
}
