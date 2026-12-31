package com.openvideoclipper.service;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.entity.ClipSuggestion;
import com.openvideoclipper.entity.VideoJob;
import com.openvideoclipper.repository.ClipSuggestionRepository;
import com.openvideoclipper.repository.VideoJobRepository;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * AI studio features backed by OVC's local LLM client (Ollama/Bionic):
 * Clipmint-style AI coach, caption translation (10 languages) and restyle.
 * Prompts adapted from Clipmint (MIT, (c) 2026 Bennett Church).
 */
@ApplicationScoped
public class AiStudioService {

    @Inject VideoJobRepository jobRepo;
    @Inject ClipSuggestionRepository suggestionRepo;
    @Inject StudioService studioService;
    @Inject LlmClient llmClient;

    private final ObjectMapper mapper = new ObjectMapper();

    public static final List<String> TRANSLATION_LANGUAGES = List.of(
        "Spanish", "French", "German", "Portuguese", "Italian",
        "Dutch", "Japanese", "Korean", "Hindi", "Arabic"
    );

    private static final Map<String, Object> COACH_SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(
            "tips", Map.of("type", "array", "items", Map.of("type", "string")),
            "hooks", Map.of("type", "array", "items", Map.of("type", "string")),
            "start", Map.of("type", "number"),
            "end", Map.of("type", "number"),
            "trim_why", Map.of("type", "string"),
            "platforms", Map.of(
                "type", "object",
                "properties", Map.of(
                    "TikTok", Map.of("type", "string"),
                    "Instagram Reels", Map.of("type", "string"),
                    "YouTube Shorts", Map.of("type", "string"),
                    "LinkedIn", Map.of("type", "string"),
                    "X", Map.of("type", "string")
                )
            )
        ),
        "required", List.of("tips", "hooks", "start", "end", "platforms")
    );

    private static final Map<String, Object> TRANSLATE_SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(
            "lines", Map.of("type", "array", "items", Map.of("type", "string"))
        ),
        "required", List.of("lines")
    );

    @Transactional
    public Map<String, Object> coach(UUID jobId, UUID suggestionId) {
        VideoJob job = jobRepo.findById(jobId);
        ClipSuggestion sug = suggestionRepo.findById(suggestionId);
        if (job == null || sug == null || !sug.getJob().getId().equals(jobId)) {
            throw new IllegalArgumentException("Job or suggestion not found");
        }
        List<WordTimestamp> words = studioService.wordsForJob(job);
        double start = sug.getStartTimeSeconds() != null ? sug.getStartTimeSeconds() : 0;
        double end = sug.getEndTimeSeconds() != null ? sug.getEndTimeSeconds() : start + 10;
        double duration = job.getDurationSeconds() != null ? job.getDurationSeconds() : end;
        Map<String, Object> meta = readMap(sug.getAiMeta());
        String hookText = str(meta.get("hookText"), str(meta.get("hook_text"), sug.getTitle()));
        int score = meta.get("virality") instanceof Number n ? n.intValue() : sug.getMomentScorePercent();

        // Clipmint coach prompt (adapted)
        StringBuilder sb = new StringBuilder();
        sb.append("You are a senior short-form video editor reviewing one clip before it is posted to TikTok, Reels and Shorts.\n");
        sb.append("Clip currently runs ").append(String.format(Locale.ROOT, "%.1f", start)).append("s to ")
          .append(String.format(Locale.ROOT, "%.1f", end)).append("s. Current hook title: \"")
          .append(hookText).append("\". Virality ").append(score).append("/99");
        Map<String, Object> local = asMap(meta.get("local"));
        if (!local.isEmpty()) {
            sb.append(" (hook ").append(local.get("hook")).append(", flow ").append(local.get("flow"))
              .append(", value ").append(local.get("value")).append(", trend ").append(local.get("trend")).append(")");
        }
        sb.append(".\nTranscript around the clip (timestamps in seconds):\n");
        for (WordTimestamp w : words) {
            double mid = (w.start() + w.end()) / 2.0;
            if (mid >= start - 8 && mid <= end + 8) {
                sb.append('[').append(String.format(Locale.ROOT, "%.1f-%.1f", w.start(), w.end())).append("] ");
            }
        }
        sb.append("\nClip transcript:\n");
        for (WordTimestamp w : words) {
            double mid = (w.start() + w.end()) / 2.0;
            if (mid >= start && mid <= end) sb.append(w.word()).append(' ');
        }
        sb.append("\n\nReturn ONLY JSON:\n")
          .append("{\"tips\":[\"3-5 specific, actionable edits for THIS clip, each under 18 words\"],\n")
          .append(" \"hooks\":[\"3 alternative on-screen hook titles, max 8 words each, different angles: curiosity, bold claim, payoff-first\"],\n")
          .append(" \"start\":<best start second from the transcript — must begin on the strongest line>, \"end\":<best end second — on a payoff>, \"trim_why\":\"one sentence\",\n")
          .append(" \"platforms\":{\"TikTok\":\"caption + 3-5 hashtags\",\"Instagram Reels\":\"caption + hashtags\",\"YouTube Shorts\":\"title under 70 chars + 1 line description\",\"LinkedIn\":\"2-4 professional sentences, no hashtag spam\",\"X\":\"one punchy post under 260 chars\"}}");

        Map<String, Object> result = new LinkedHashMap<>();
        try {
            String response = llmClient.generate(sb.toString(), COACH_SCHEMA, LlmClient.ModelRole.ANALYSIS);
            Map<String, Object> parsed = parseJsonObject(response);
            List<String> tips = stringList(parsed.get("tips"), 6);
            List<String> hooks = stringList(parsed.get("hooks"), 4);
            double cStart = toDouble(parsed.get("start"), start);
            double cEnd = toDouble(parsed.get("end"), end);
            if (isFinite(cStart) && isFinite(cEnd) && cEnd - cStart > 5) {
                cStart = Math.max(0, cStart);
                cEnd = Math.min(duration > 0 ? duration : cEnd, cEnd);
            } else {
                cStart = start;
                cEnd = end;
            }
            String trimWhy = str(parsed.get("trim_why"), "");
            Map<String, Object> platforms = asMap(parsed.get("platforms"));
            Map<String, Object> coach = new LinkedHashMap<>();
            coach.put("tips", tips);
            coach.put("hooks", hooks);
            coach.put("start", Math.round(cStart * 100.0) / 100.0);
            coach.put("end", Math.round(cEnd * 100.0) / 100.0);
            coach.put("trimWhy", trimWhy);
            coach.put("platforms", platforms);
            meta.put("coach", coach);
            sug.setAiMeta(mapper.writeValueAsString(meta));
            suggestionRepo.persist(sug);
            result.put("success", true);
            result.put("coach", coach);
            result.put("score", score);
        } catch (Exception e) {
            error("[AiStudioService] AI coach failed for suggestion " + suggestionId + ": " + e.getMessage(), e);
            result.put("success", false);
            result.put("error", "AI coach failed: " + (e.getMessage() == null ? "unknown error" : e.getMessage()));
        }
        return result;
    }

    @Transactional
    public Map<String, Object> translate(UUID jobId, UUID suggestionId, String language) {
        VideoJob job = jobRepo.findById(jobId);
        ClipSuggestion sug = suggestionRepo.findById(suggestionId);
        if (job == null || sug == null || !sug.getJob().getId().equals(jobId)) {
            throw new IllegalArgumentException("Job or suggestion not found");
        }
        Map<String, Object> meta = readMap(sug.getAiMeta());
        Map<String, Object> translations = asMap(meta.get("translations"));
        Map<String, Object> result = new LinkedHashMap<>();
        String lang = language == null ? "" : language.trim();
        if (lang.isEmpty() || "original".equalsIgnoreCase(lang)) {
            translations.clear();
            meta.put("translations", translations);
            try { sug.setAiMeta(mapper.writeValueAsString(meta)); suggestionRepo.persist(sug); }
            catch (Exception e) { warn("[AiStudioService] Failed to store translation reset: " + e.getMessage()); }
            result.put("success", true);
            result.put("lang", "original");
            result.put("wordEdits", Map.of());
            return result;
        }
        List<WordTimestamp> allWords = studioService.wordsForJob(job);
        double start = sug.getStartTimeSeconds() != null ? sug.getStartTimeSeconds() : 0;
        double end = sug.getEndTimeSeconds() != null ? sug.getEndTimeSeconds() : start + 10;

        // Group clip words into caption lines (~6 words) keeping global indices
        List<List<int[]>> groups = new ArrayList<>(); // each group: list of [globalIndex]
        List<List<String>> groupTexts = new ArrayList<>();
        List<int[]> current = new ArrayList<>();
        List<String> curText = new ArrayList<>();
        for (int i = 0; i < allWords.size(); i++) {
            WordTimestamp w = allWords.get(i);
            double mid = (w.start() + w.end()) / 2.0;
            if (mid < start || mid > end) continue;
            current.add(new int[]{i});
            curText.add(w.word());
            if (current.size() >= 6) {
                groups.add(current);
                groupTexts.add(curText);
                current = new ArrayList<>();
                curText = new ArrayList<>();
            }
        }
        if (!current.isEmpty()) { groups.add(current); groupTexts.add(curText); }

        if (groups.isEmpty()) {
            result.put("success", false);
            result.put("error", "No transcript words in this clip");
            return result;
        }
        List<String> originalLines = new ArrayList<>();
        for (List<String> t : groupTexts) originalLines.add(String.join(" ", t));

        String prompt = "Translate each caption line of a short video into " + lang
            + ". Keep it natural and short, same meaning, same number of lines, no added punctuation-only lines. "
            + "Return ONLY JSON {\"lines\":[...]} with exactly " + originalLines.size() + " strings.\n\n"
            + mapper.valueToTree(originalLines).toString();

        try {
            String response = llmClient.generate(prompt, TRANSLATE_SCHEMA, LlmClient.ModelRole.ANALYSIS);
            Map<String, Object> parsed = parseJsonObject(response);
            Object linesObj = parsed.get("lines");
            if (!(linesObj instanceof List<?> lines) || lines.size() != originalLines.size()) {
                throw new IllegalStateException("Translation response did not match line count");
            }
            Map<String, String> wordEdits = new LinkedHashMap<>();
            List<String> translatedLines = new ArrayList<>();
            for (int gi = 0; gi < groups.size(); gi++) {
                String translated = String.valueOf(lines.get(gi)).trim();
                translatedLines.add(translated);
                List<int[]> idxs = groups.get(gi);
                String[] parts = translated.split("\\s+");
                if (parts.length == idxs.size()) {
                    for (int j = 0; j < idxs.size(); j++) wordEdits.put(String.valueOf(idxs.get(j)[0]), parts[j]);
                } else if (!idxs.isEmpty()) {
                    for (int j = 0; j < idxs.size(); j++) {
                        wordEdits.put(String.valueOf(idxs.get(j)[0]), j == 0 ? translated : "");
                    }
                }
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("lines", translatedLines);
            entry.put("wordEdits", wordEdits);
            translations.put(lang, entry);
            meta.put("translations", translations);
            sug.setAiMeta(mapper.writeValueAsString(meta));
            suggestionRepo.persist(sug);
            result.put("success", true);
            result.put("lang", lang);
            result.put("lines", translatedLines);
            result.put("wordEdits", wordEdits);
            return result;
        } catch (Exception e) {
            error("[AiStudioService] Translation failed for suggestion " + suggestionId + ": " + e.getMessage(), e);
            result.put("success", false);
            result.put("error", "Translation failed: " + (e.getMessage() == null ? "unknown error" : e.getMessage()));
            return result;
        }
    }

    @Transactional
    public Map<String, Object> restyle(UUID jobId, UUID suggestionId) {
        VideoJob job = jobRepo.findById(jobId);
        ClipSuggestion sug = suggestionRepo.findById(suggestionId);
        if (job == null || sug == null || !sug.getJob().getId().equals(jobId)) {
            throw new IllegalArgumentException("Job or suggestion not found");
        }
        List<WordTimestamp> words = studioService.wordsForJob(job);
        double start = sug.getStartTimeSeconds() != null ? sug.getStartTimeSeconds() : 0;
        double end = sug.getEndTimeSeconds() != null ? sug.getEndTimeSeconds() : start + 10;
        List<String> clipWords = new ArrayList<>();
        for (WordTimestamp w : words) {
            double mid = (w.start() + w.end()) / 2.0;
            if (mid >= start && mid <= end) clipWords.add(w.word());
        }
        ClipAutoStyle.StyleResult style = ClipAutoStyle.styleFor(clipWords);
        Map<String, Object> meta = readMap(sug.getAiMeta());
        meta.put("keywords", style.keywords());
        meta.put("emojis", style.emojis());
        try {
            sug.setAiMeta(mapper.writeValueAsString(meta));
            suggestionRepo.persist(sug);
        } catch (Exception e) {
            error("[AiStudioService] Failed to persist restyle metadata: " + e.getMessage(), e);
            throw new RuntimeException("Failed to save restyle", e);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("keywords", style.keywords());
        result.put("emojis", style.emojis());
        return result;
    }

    // ─── helpers ───────────────────────────────────────────

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            Map<String, Object> m = mapper.readValue(json, new TypeReference<>() {});
            return m == null ? new LinkedHashMap<>() : m;
        } catch (Exception e) {
            warn("[AiStudioService] Ignoring invalid JSON: " + e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJsonObject(String text) {
        if (text == null) return new LinkedHashMap<>();
        String t = text.replace("```json", "```").trim();
        int fence = t.indexOf("```");
        if (fence >= 0) {
            int end = t.indexOf("```", fence + 3);
            if (end > fence) t = t.substring(fence + 3, end).trim();
        }
        int a = t.indexOf('{');
        int b = t.lastIndexOf('}');
        if (a >= 0 && b > a) t = t.substring(a, b + 1);
        try {
            return mapper.readValue(t, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            warn("[AiStudioService] Could not parse LLM JSON response: " + e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    private static Map<String, Object> asMap(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
            return out;
        }
        return new LinkedHashMap<>();
    }

    private static List<String> stringList(Object v, int max) {
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> l) {
            for (Object o : l) {
                if (o != null && out.size() < max) out.add(String.valueOf(o));
            }
        }
        return out;
    }

    private static double toDouble(Object v, double def) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s.trim()); } catch (NumberFormatException ignored) { return def; }
        }
        return def;
    }

    private static boolean isFinite(double d) { return !Double.isNaN(d) && !Double.isInfinite(d); }

    private static String str(Object v, String def) {
        return v == null ? def : String.valueOf(v);
    }
}
