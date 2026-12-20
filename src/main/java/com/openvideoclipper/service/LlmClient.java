package com.openvideoclipper.service;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.warn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.config.OvcConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Provider abstraction for LLM calls. Supports the native Ollama API (default)
 * and the OpenAI-compatible Bionic API (GET /models, POST /chat/completions).
 *
 * <p>API keys are sent only in request headers and are never logged.
 */
@ApplicationScoped
public class LlmClient {

    public enum ModelRole { ANALYSIS, REFINEMENT, VISION }

    public static class LlmException extends RuntimeException {
        private final int statusCode;
        private final boolean structuredFormatRejected;

        public LlmException(String message) {
            this(message, -1, false, null);
        }

        public LlmException(String message, int statusCode, boolean structuredFormatRejected) {
            this(message, statusCode, structuredFormatRejected, null);
        }

        public LlmException(String message, Throwable cause) {
            this(message, -1, false, cause);
        }

        public LlmException(String message, int statusCode, boolean structuredFormatRejected, Throwable cause) {
            super(message, cause);
            this.statusCode = statusCode;
            this.structuredFormatRejected = structuredFormatRejected;
        }

        public int statusCode() { return statusCode; }
        public boolean isStructuredFormatRejected() { return structuredFormatRejected; }
    }

    @Inject
    OvcConfig config;

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    public String providerId() {
        return config.getLlmProvider();
    }

    public String modelForRole(ModelRole role) {
        if (config.isBionicProvider()) {
            String legacy = firstNonBlank(config.getBionicModel(), null);
            String analysis = firstNonBlank(config.getBionicAnalysisModel(),
                firstNonBlank(legacy, com.openvideoclipper.config.BionicModelSuggestions.DEFAULT_ANALYSIS_MODEL));
            return switch (role) {
                case ANALYSIS -> analysis;
                case REFINEMENT -> firstNonBlank(config.getBionicRefinementModel(), analysis);
                case VISION -> firstNonBlank(config.getBionicVisionModel(),
                    firstNonBlank(legacy, com.openvideoclipper.config.BionicModelSuggestions.DEFAULT_VISION_MODEL));
            };
        }
        return switch (role) {
            case ANALYSIS -> firstNonBlank(config.getAnalysisModel(), "qwen2.5");
            case REFINEMENT -> firstNonBlank(config.getRefinementModel(),
                firstNonBlank(config.getAnalysisModel(), "qwen2.5"));
            case VISION -> firstNonBlank(config.getVisionModel(), "gemma4:12b");
        };
    }

    public String generate(String prompt, Object formatSchema, ModelRole role) {
        return generate(prompt, formatSchema, role, null);
    }

    public String generate(String prompt, Object formatSchema, ModelRole role, List<String> base64Images) {
        String model = modelForRole(role);
        if (config.isBionicProvider()) {
            return generateBionic(prompt, formatSchema, model, base64Images);
        }
        return generateOllama(prompt, formatSchema, model, base64Images);
    }

    public List<String> listModelsForActiveProvider() {
        return listModels(config.getLlmProvider(), null, null);
    }

    public List<String> listModels(String provider, String urlOverride, String apiKeyOverride) {
        String p = OvcConfig.normalizeLlmProvider(provider);
        if ("bionic".equals(p)) {
            String base = normalizeBaseUrl(firstNonBlank(urlOverride, config.getBionicUrl()));
            String apiKey = apiKeyOverride != null ? apiKeyOverride.trim() : config.getBionicApiKey();
            return fetchBionicModels(base, apiKey);
        }
        String base = normalizeBaseUrl(firstNonBlank(urlOverride, config.getOllamaUrl()));
        return fetchOllamaModels(base);
    }

    // ─── Ollama native API ─────────────────────────────────

    private String generateOllama(String prompt, Object formatSchema, String model, List<String> base64Images) {
        String base = normalizeBaseUrl(config.getOllamaUrl());
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("prompt", prompt);
            body.put("stream", false);
            Map<String, Object> options = new LinkedHashMap<>();
            options.put("temperature", config.getAnalysisTemperature());
            if (config.getOllamaNumGpu() >= 0) {
                options.put("num_gpu", config.getOllamaNumGpu());
            }
            if (config.getOllamaNumCtx() > 0) {
                options.put("num_ctx", config.getOllamaNumCtx());
            }
            body.put("options", options);
            String keepAlive = config.getOllamaKeepAlive();
            if (keepAlive != null && !keepAlive.isBlank()) {
                body.put("keep_alive", keepAlive);
            }
            if (formatSchema != null) {
                body.put("format", formatSchema);
            }
            if (base64Images != null && !base64Images.isEmpty()) {
                body.put("images", base64Images);
            }

            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/generate"))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofMinutes(config.getAnalysisTimeoutMinutes()))
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();

            HttpResponse<String> resp = send(req, "Ollama");
            if (resp.statusCode() != 200) {
                throw new LlmException("Ollama returned HTTP " + resp.statusCode() + ": " + abbreviate(resp.body()),
                    resp.statusCode(), false);
            }
            JsonNode root = mapper.readTree(resp.body());
            JsonNode responseNode = root.get("response");
            return responseNode != null && responseNode.isTextual() ? responseNode.asText() : "";
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            error("[LlmClient] Ollama request failed: " + e.getMessage(), e);
            throw new LlmException("Ollama request failed: " + e.getMessage(), e);
        }
    }

    private List<String> fetchOllamaModels(String base) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/tags"))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
            HttpResponse<String> resp = send(req, "Ollama");
            if (resp.statusCode() != 200) {
                warn("[LlmClient] Ollama model listing returned HTTP " + resp.statusCode() + " from " + base);
                return List.of();
            }
            JsonNode root = mapper.readTree(resp.body());
            JsonNode models = root.get("models");
            List<String> result = new ArrayList<>();
            if (models != null && models.isArray()) {
                for (JsonNode m : models) {
                    String name = textOrNull(m.get("name"));
                    if (name == null) name = textOrNull(m.get("model"));
                    if (name != null && !name.isBlank()) result.add(name);
                }
            }
            return result;
        } catch (Exception e) {
            warn("[LlmClient] Failed to fetch Ollama models from " + base + ": " + e.getMessage());
            return List.of();
        }
    }

    // ─── Bionic OpenAI-compatible API ──────────────────────

    private String generateBionic(String prompt, Object formatSchema, String model, List<String> base64Images) {
        if (formatSchema != null) {
            try {
                return callBionicChat(prompt, formatSchema, true, model, base64Images);
            } catch (LlmException e) {
                if (!e.isStructuredFormatRejected()) throw e;
                warn("[LlmClient] Bionic rejected structured response_format, retrying with prompt-guided JSON: "
                    + e.getMessage());
                String guided = prompt + "\n\nIMPORTANT: Respond with a single valid JSON value only, "
                    + "without markdown fences or extra commentary.";
                return callBionicChat(guided, null, false, model, base64Images);
            }
        }
        return callBionicChat(prompt, null, false, model, base64Images);
    }

    private String callBionicChat(String prompt, Object formatSchema, boolean useStructuredFormat,
                                  String model, List<String> base64Images) {
        String base = normalizeBaseUrl(config.getBionicUrl());
        if (base.isBlank()) {
            throw new LlmException("Bionic base URL is not configured.");
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            List<Map<String, Object>> messages = new ArrayList<>();
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("role", "user");
            if (base64Images != null && !base64Images.isEmpty()) {
                List<Map<String, Object>> content = new ArrayList<>();
                content.add(Map.of("type", "text", "text", prompt));
                for (String image : base64Images) {
                    Map<String, Object> imageUrl = new LinkedHashMap<>();
                    imageUrl.put("url", "data:image/jpeg;base64," + image);
                    content.add(Map.of("type", "image_url", "image_url", imageUrl));
                }
                message.put("content", content);
            } else {
                message.put("content", prompt);
            }
            messages.add(message);
            body.put("messages", messages);
            body.put("stream", false);
            body.put("temperature", config.getAnalysisTemperature());
            if (useStructuredFormat && formatSchema != null) {
                Map<String, Object> schemaWrapper = new LinkedHashMap<>();
                schemaWrapper.put("name", "ovc_response");
                schemaWrapper.put("schema", formatSchema);
                Map<String, Object> responseFormat = new LinkedHashMap<>();
                responseFormat.put("type", "json_schema");
                responseFormat.put("json_schema", schemaWrapper);
                body.put("response_format", responseFormat);
            }

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(base + "/chat/completions"))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofMinutes(config.getAnalysisTimeoutMinutes()))
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
            String apiKey = config.getBionicApiKey();
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey.trim());
            }

            HttpResponse<String> resp = send(builder.build(), "Bionic");
            if (resp.statusCode() != 200) {
                String bodyText = resp.body() != null ? resp.body() : "";
                String lower = bodyText.toLowerCase(Locale.ROOT);
                boolean rejectedFormat = useStructuredFormat && (
                    resp.statusCode() == 400 || resp.statusCode() == 422
                        || lower.contains("response_format") || lower.contains("json_schema")
                        || lower.contains("json schema") || lower.contains("structured"));
                throw new LlmException("Bionic returned HTTP " + resp.statusCode() + ": " + abbreviate(bodyText),
                    resp.statusCode(), rejectedFormat);
            }
            JsonNode root = mapper.readTree(resp.body());
            return extractBionicContent(root, resp.body());
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            error("[LlmClient] Bionic request failed: " + e.getMessage(), e);
            throw new LlmException("Bionic request failed: " + e.getMessage(), e);
        }
    }

    private List<String> fetchBionicModels(String base, String apiKey) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(base + "/models"))
                .timeout(Duration.ofSeconds(5))
                .GET();
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey.trim());
            }
            HttpResponse<String> resp = send(builder.build(), "Bionic");
            if (resp.statusCode() != 200) {
                warn("[LlmClient] Bionic model listing returned HTTP " + resp.statusCode() + " from " + base);
                return List.of();
            }
            JsonNode root = mapper.readTree(resp.body());
            List<String> result = new ArrayList<>();
            JsonNode data = root.get("data");
            if (data != null && data.isArray()) {
                for (JsonNode m : data) {
                    String id = textOrNull(m.get("id"));
                    if (id == null) id = textOrNull(m.get("name"));
                    if (id != null && !id.isBlank()) result.add(id);
                }
            }
            JsonNode models = root.get("models");
            if (result.isEmpty() && models != null && models.isArray()) {
                for (JsonNode m : models) {
                    String id = textOrNull(m.get("id"));
                    if (id == null) id = textOrNull(m.get("name"));
                    if (id != null && !id.isBlank()) result.add(id);
                }
            }
            return result;
        } catch (Exception e) {
            warn("[LlmClient] Failed to fetch Bionic models from " + base + ": " + e.getMessage());
            return List.of();
        }
    }

    // ─── Shared helpers ────────────────────────────────────

    private HttpResponse<String> send(HttpRequest req, String provider) throws Exception {
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(provider + " request interrupted", e);
        } catch (Exception e) {
            error("[LlmClient] " + provider + " request error: " + e.getMessage(), e);
            throw e;
        }
    }

    private String extractBionicContent(JsonNode root, String rawBody) {
        JsonNode choices = root.get("choices");
        if (choices != null && choices.isArray() && choices.size() > 0) {
            JsonNode choice = choices.get(0);
            JsonNode message = choice.get("message");
            if (message != null) {
                String content = contentToText(message.get("content"));
                if (content != null) return content;
            }
            JsonNode text = choice.get("text");
            if (text != null && text.isTextual()) return text.asText();
        }
        JsonNode errorNode = root.get("error");
        if (errorNode != null) {
            throw new LlmException("Bionic returned error: " + abbreviate(errorNode.toString()), 200, false);
        }
        throw new LlmException("Bionic response did not contain choices[0].message.content: " + abbreviate(rawBody),
            200, false);
    }

    private String contentToText(JsonNode content) {
        if (content == null || content.isNull()) return null;
        if (content.isTextual()) return content.asText();
        if (content.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : content) {
                if (part.isTextual()) {
                    sb.append(part.asText());
                } else if (part.has("text") && part.get("text").isTextual()) {
                    sb.append(part.get("text").asText());
                } else if (part.has("content")) {
                    String nested = contentToText(part.get("content"));
                    if (nested != null) sb.append(nested);
                }
            }
            return sb.toString();
        }
        return null;
    }

    private static String textOrNull(JsonNode node) {
        return node != null && node.isTextual() ? node.asText() : null;
    }

    private static String abbreviate(String text) {
        if (text == null) return "";
        String clean = text.replace('\n', ' ').replace('\r', ' ').trim();
        return clean.length() > 500 ? clean.substring(0, 500) + "..." : clean;
    }

    private static String firstNonBlank(String value, String fallback) {
        return value != null && !value.isBlank() ? value.trim() : fallback;
    }

    public static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String url = raw.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://" + url;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }
}
