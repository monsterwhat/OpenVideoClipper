package com.openvideoclipper.config;

import java.util.ArrayList;
import java.util.List;

/**
 * Sensible default model names and ordering hints for Bionic / LM Studio-style
 * OpenAI-compatible servers. Actual available models are always loaded from
 * GET {base}/models; these are used as defaults, help examples and sort hints.
 */
public final class BionicModelSuggestions {

    public static final String DEFAULT_ANALYSIS_MODEL = "qwen2.5-7b-instruct";
    public static final String DEFAULT_VISION_MODEL = "qwen2.5-vl-7b-instruct";

    public static final List<String> ANALYSIS = List.of(
        "qwen2.5-7b-instruct",
        "qwen3-8b",
        "llama-3.1-8b-instruct",
        "mistral-nemo-instruct"
    );

    public static final List<String> REFINEMENT = ANALYSIS;

    public static final List<String> VISION = List.of(
        "qwen2.5-vl-7b-instruct",
        "qwen3-vl-8b-instruct",
        "gemma-3-12b-it",
        "llava-v1.6-mistral-7b"
    );

    private BionicModelSuggestions() {}

    /** Orders fetched models so suggested matches appear first, then the rest alphabetically. */
    public static List<String> orderModels(List<String> models, List<String> preferred) {
        List<String> result = new ArrayList<>();
        if (models == null || models.isEmpty()) return result;
        for (String suggestion : preferred) {
            for (String model : models) {
                if (!result.contains(model) && matches(model, suggestion)) {
                    result.add(model);
                }
            }
        }
        List<String> remaining = new ArrayList<>();
        for (String model : models) {
            if (!result.contains(model)) remaining.add(model);
        }
        remaining.sort(String.CASE_INSENSITIVE_ORDER);
        result.addAll(remaining);
        return result;
    }

    private static boolean matches(String model, String suggestion) {
        if (model == null || suggestion == null) return false;
        String m = model.toLowerCase();
        String s = suggestion.toLowerCase();
        return m.equals(s) || m.startsWith(s) || m.contains(s);
    }
}
