package com.openvideoclipper.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.entity.AnalysisEvent;
import com.openvideoclipper.entity.ClipSuggestion;
import com.openvideoclipper.entity.SceneBoundary;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Minimal Phase 4 scoring engine: combines the LLM confidence with transcript
 * keyword signals, scene boundary alignment, vision events and (when present)
 * audio events into a single moment score plus a per-signal breakdown.
 */
@ApplicationScoped
public class MomentScoringService {

    public record MomentScore(double score, Map<String, Double> contributions) {}

    // Weights sum to 1.0. Missing signals simply contribute 0.
    private static final double W_LLM = 0.38;
    private static final double W_LOCAL = 0.07;
    private static final double W_LAUGHTER = 0.08;
    private static final double W_CHEERING = 0.06;
    private static final double W_EXCITEMENT = 0.09;
    private static final double W_KEYWORD = 0.07;
    private static final double W_SCENE = 0.08;
    private static final double W_VISION = 0.07;
    private static final double W_AUDIO = 0.10;

    private static final Map<String, String> SIGNAL_LABELS = new LinkedHashMap<>();
    static {
        SIGNAL_LABELS.put("llm_confidence", "LLM confidence");
        SIGNAL_LABELS.put("local_pick", "Local score");
        SIGNAL_LABELS.put("laughter", "Laughter");
        SIGNAL_LABELS.put("cheering", "Cheering");
        SIGNAL_LABELS.put("excitement", "Excitement");
        SIGNAL_LABELS.put("keyword_match", "Keyword match");
        SIGNAL_LABELS.put("scene_alignment", "Scene alignment");
        SIGNAL_LABELS.put("vision_event", "Vision event");
        SIGNAL_LABELS.put("audio_event", "Audio event"); // AudioSet events: laughter, clapping, cheering, music, etc.
    }

    private static final Pattern LAUGHTER = Pattern.compile(
        "\\b(haha+|hahaha|ha ha|lol|lmao|rofl|laughter|laughing|laughs|giggle\\w*|chuckle\\w*|snicker\\w*)\\b",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern CHEERING = Pattern.compile(
        "\\b(cheer\\w*|applause|applaud\\w*|clapping|clap|woo+|crowd|yay|bravo)\\b",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern EXCITEMENT = Pattern.compile(
        "\\b(wow|whoa|omg|oh my god|amazing|incredible|awesome|unbelievable|insane|epic|fantastic|brilliant|unreal|no way|let's go|lets go)\\b",
        Pattern.CASE_INSENSITIVE);

    private final ObjectMapper mapper = new ObjectMapper();

    public static Map<String, String> signalLabels() {
        return SIGNAL_LABELS;
    }

    public static String labelForSignal(String key) {
        return SIGNAL_LABELS.getOrDefault(key, key);
    }

    public MomentScore score(ClipSuggestion suggestion,
                             List<WordTimestamp> words,
                             List<SceneBoundary> scenes,
                             List<AnalysisEvent> events,
                             String analysisPrompt) {
        double start = suggestion.getStartTimeSeconds() != null ? suggestion.getStartTimeSeconds() : 0;
        double end = suggestion.getEndTimeSeconds() != null ? suggestion.getEndTimeSeconds() : 0;
        double llmConfidence = suggestion.getConfidenceScore() != null
            ? clamp(suggestion.getConfidenceScore()) : 0.5;

        String windowText = windowText(words, start, end);
        if (windowText.isBlank()) {
            windowText = ((suggestion.getTitle() != null ? suggestion.getTitle() : "")
                + " " + (suggestion.getReason() != null ? suggestion.getReason() : ""));
        }

        Map<String, Double> contrib = new LinkedHashMap<>();
        putContribution(contrib, "llm_confidence", W_LLM * llmConfidence);

        double localPick = LocalClipScorer.localPickSignal(words, start, end);
        putContribution(contrib, "local_pick", W_LOCAL * localPick);

        double laughter = LAUGHTER.matcher(windowText).find() ? 1.0 : 0.0;
        putContribution(contrib, "laughter", W_LAUGHTER * laughter);

        double cheering = CHEERING.matcher(windowText).find() ? 1.0 : 0.0;
        putContribution(contrib, "cheering", W_CHEERING * cheering);

        double excitement = excitementSignal(windowText);
        putContribution(contrib, "excitement", W_EXCITEMENT * excitement);

        double keyword = keywordSignal(windowText, analysisPrompt);
        putContribution(contrib, "keyword_match", W_KEYWORD * keyword);

        double scene = sceneAlignment(start, end, scenes);
        putContribution(contrib, "scene_alignment", W_SCENE * scene);

        double vision = maxEventConfidence(start, end, events, "vision");
        putContribution(contrib, "vision_event", W_VISION * vision);

        double audio = maxEventConfidence(start, end, events, "audio");
        putContribution(contrib, "audio_event", W_AUDIO * audio);

        double total = 0;
        for (double v : contrib.values()) total += v;
        total = round4(clamp(total));
        return new MomentScore(total, contrib);
    }

    public String serializeBreakdown(Map<String, Double> contributions) {
        try {
            return mapper.writeValueAsString(contributions);
        } catch (Exception e) {
            com.openvideoclipper.utils.LogUtil.error(
                "[MomentScoringService] Failed to serialize score breakdown: " + e.getMessage(), e);
            return null;
        }
    }

    public Map<String, Double> parseBreakdown(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Double>>() {});
        } catch (Exception e) {
            com.openvideoclipper.utils.LogUtil.warn(
                "[MomentScoringService] Failed to parse score breakdown: " + e.getMessage());
            return Map.of();
        }
    }

    private static void putContribution(Map<String, Double> m, String key, double value) {
        double v = round4(value);
        if (v > 0.0001) {
            m.put(key, v);
        }
    }

    private static double excitementSignal(String text) {
        if (text == null || text.isBlank()) return 0;
        if (EXCITEMENT.matcher(text).find()) return 1.0;
        int exclamations = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '!') exclamations++;
        }
        if (exclamations >= 3) return 0.8;
        if (exclamations >= 1) return 0.4;
        return 0.0;
    }

    private static double keywordSignal(String windowText, String analysisPrompt) {
        if (analysisPrompt == null || analysisPrompt.isBlank() || windowText == null || windowText.isBlank()) {
            return 0.0;
        }
        String lowerText = " " + windowText.toLowerCase(Locale.ROOT) + " ";
        List<String> terms = new ArrayList<>();
        for (String raw : analysisPrompt.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (raw.length() >= 4 && !STOP_WORDS.contains(raw)) {
                terms.add(raw);
            }
            if (terms.size() >= 25) break;
        }
        if (terms.isEmpty()) return 0.0;
        int matches = 0;
        for (String term : terms) {
            // Light stemming: match prefix so "funny" hits "funny" / "jokes" hits "joke"
            String stem = term.length() > 4 ? term.substring(0, term.length() - 1) : term;
            if (lowerText.contains(stem)) matches++;
        }
        if (matches == 0) return 0.0;
        return clamp((double) matches / Math.min(3, terms.size()));
    }

    private static final java.util.Set<String> STOP_WORDS = java.util.Set.of(
        "this", "that", "with", "from", "what", "your", "have", "into", "over", "only", "when",
        "they", "them", "then", "than", "some", "more", "most", "very", "each", "about", "video",
        "clips", "clip", "short", "title", "reason", "should", "would", "could", "avoid", "like",
        "want", "look", "find", "make", "good", "best", "moment", "moments", "section", "sections"
    );

    private static double sceneAlignment(double start, double end, List<SceneBoundary> scenes) {
        if (scenes == null || scenes.isEmpty()) return 0.0;
        double tolerance = 1.0;
        for (SceneBoundary sb : scenes) {
            double ss = sb.getStartTimeSeconds() != null ? sb.getStartTimeSeconds() : 0;
            double se = sb.getEndTimeSeconds() != null ? sb.getEndTimeSeconds() : 0;
            if (se <= ss) continue;
            boolean startAligned = Math.abs(start - ss) <= tolerance;
            boolean endAligned = Math.abs(end - se) <= tolerance;
            boolean coversScene = start <= ss + tolerance && end >= se - tolerance;
            if ((startAligned && endAligned) || coversScene) return 1.0;
            if (startAligned || endAligned) return 0.6;
        }
        return 0.0;
    }

    private static double maxEventConfidence(double start, double end, List<AnalysisEvent> events, String type) {
        if (events == null || events.isEmpty() || end <= start) return 0.0;
        double best = 0.0;
        for (AnalysisEvent ev : events) {
            if (!type.equals(ev.getType())) continue;
            double es = ev.getStartTimeSeconds() != null ? ev.getStartTimeSeconds() : 0;
            double ee = ev.getEndTimeSeconds() != null ? ev.getEndTimeSeconds() : 0;
            double overlap = Math.min(end, ee) - Math.max(start, es);
            if (overlap <= 0) continue;
            double evDur = Math.max(0.001, ee - es);
            double overlapFraction = overlap / Math.min(Math.max(0.001, end - start), evDur);
            if (overlapFraction >= 0.25) {
                double conf = ev.getConfidence() != null ? clamp(ev.getConfidence()) : 0.6;
                if (conf > best) best = conf;
            }
        }
        return best;
    }

    private static String windowText(List<WordTimestamp> words, double start, double end) {
        if (words == null || words.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (WordTimestamp w : words) {
            double mid = (w.start() + w.end()) / 2.0;
            if (mid >= start && mid <= end) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(w.word());
            }
        }
        return sb.toString();
    }

    private static double clamp(double v) {
        if (Double.isNaN(v)) return 0.0;
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
