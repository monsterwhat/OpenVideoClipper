package com.openvideoclipper.service;

import com.openvideoclipper.service.MomentScoringService;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;
import com.openvideoclipper.processing.LLMProvider;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

/**
 * Offline local clip scorer, ported from Clipmint's localClips/HOOK_WORDS
 * heuristics (MIT, (c) 2026 Bennett Church). Provides a local fallback signal
 * and a full offline candidate generator when the LLM fails or is unavailable.
 */
public final class LocalClipScorer {

    private LocalClipScorer() {}

    private static final java.util.regex.Pattern FILLER = java.util.regex.Pattern.compile(
        "\\b(um|uh)\\b", java.util.regex.Pattern.CASE_INSENSITIVE);

    public record Segment(double start, double end, String text) {}

    public record Candidate(double start, double end, double score, double hook, double flow,
                            double value, double trend, String firstText) {}

    public record SubScore(int hook, int flow, int value, int trend, int score) {}

    /** Splits words into phrase segments for local candidate generation. */
    public static List<Segment> segmentsFromWords(List<WordTimestamp> words, double duration) {
        List<Segment> out = new ArrayList<>();
        if (words == null || words.isEmpty()) return out;
        StringBuilder text = new StringBuilder();
        double segStart = words.get(0).start();
        double lastEnd = segStart;
        int count = 0;
        for (int i = 0; i < words.size(); i++) {
            WordTimestamp w = words.get(i);
            boolean gap = i > 0 && (w.start() - lastEnd) > 1.0 && text.length() > 0;
            boolean punct = i > 0 && text.length() > 20 && count >= 4
                && endsSentence(words.get(i - 1).word());
            if (gap || punct || count >= 14) {
                out.add(new Segment(segStart, lastEnd, text.toString().trim()));
                text.setLength(0);
                segStart = w.start();
                count = 0;
            }
            if (text.length() > 0) text.append(' ');
            text.append(w.word());
            lastEnd = w.end();
            count++;
        }
        if (text.length() > 0) out.add(new Segment(segStart, lastEnd, text.toString().trim()));
        return out;
    }

    private static boolean endsSentence(String word) {
        if (word == null) return false;
        return word.endsWith(".") || word.endsWith("!") || word.endsWith("?");
    }

    /** Clipmint local score: hook 35% + value 30% + flow 20% + trend 15%. */
    public static SubScore scoreText(String firstText, String fullText, double duration) {
        String first = firstText == null ? "" : firstText;
        String txt = fullText == null ? "" : fullText;
        int hookWordCount = countMatches(ClipAutoStyle.HOOK_WORDS, first);
        double hook = clamp(45 + hookWordCount * 12 + (first.contains("?") ? 12 : 0) + (first.matches(".*\\d.*") ? 8 : 0), 0, 99);
        double words = txt.trim().isEmpty() ? 0 : txt.trim().split("\\s+").length;
        double wps = duration > 0 ? words / duration : 0;
        int fillers = countMatches(FILLER, txt);
        double flow = clamp(40 + Math.min(45, wps * 16) - fillers * 4, 0, 99);
        int hookWords = countMatches(ClipAutoStyle.HOOK_WORDS, txt);
        int numbers = countOccurrences(txt, java.util.regex.Pattern.compile("\\d+"));
        double value = clamp(45 + hookWords * 5 + numbers * 3, 0, 99);
        double trend = clamp(50 + (java.util.regex.Pattern.compile("\\byou\\b", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(first).find() ? 12 : 0)
            + (duration < 45 ? 10 : 0), 0, 99);
        int score = (int) Math.round(hook * 0.35 + value * 0.30 + flow * 0.20 + trend * 0.15);
        return new SubScore((int) Math.round(hook), (int) Math.round(flow), (int) Math.round(value),
            (int) Math.round(trend), Math.max(1, Math.min(99, score)));
    }

    /** Local pick signal for MomentScoringService (0..1). */
    public static double localPickSignal(String title, String text, double duration) {
        SubScore s = scoreText(title == null ? firstWinningWords(text) : title, text, duration);
        return Math.max(0, Math.min(1, s.score() / 99.0));
    }

    public static double localPickSignal(List<WordTimestamp> words, double start, double end) {
        if (words == null || words.isEmpty() || end <= start) return 0;
        StringBuilder sb = new StringBuilder();
        for (WordTimestamp w : words) {
            double mid = (w.start() + w.end()) / 2.0;
            if (mid >= start && mid <= end) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(w.word());
            }
        }
        String text = sb.toString();
        if (text.isBlank()) return 0;
        return localPickSignal(null, text, end - start);
    }

    private static String firstWinningWords(String text) {
        if (text == null) return "";
        String[] parts = text.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(parts.length, 7); i++) {
            if (i > 0) sb.append(' ');
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    /** Offline local candidate generator mirroring Clipmint's localClips(). */
    public static List<Candidate> localClips(List<WordTimestamp> words, double duration,
                                             double minLen, double maxLen, int wanted,
                                             List<double[]> avoid) {
        List<Segment> segs = segmentsFromWords(words, duration);
        List<Candidate> cand = new ArrayList<>();
        if (segs.isEmpty()) return cand;
        double lo = Math.max(5, minLen);
        double hi = Math.max(lo + 1, maxLen);
        for (int i = 0; i < segs.size(); i++) {
            int j = i;
            StringBuilder txt = new StringBuilder();
            while (j < segs.size() && (segs.get(j).end() - segs.get(i).start()) < hi) {
                txt.append(' ').append(segs.get(j).text());
                String t = segs.get(j).text();
                if ((segs.get(j).end() - segs.get(i).start()) >= lo
                        && (t.endsWith(".") || t.endsWith("!") || t.endsWith("?"))) break;
                j++;
            }
            j = Math.min(j, segs.size() - 1);
            double dur = segs.get(j).end() - segs.get(i).start();
            if (dur < lo * 0.7) continue;
            String first = segs.get(i).text();
            SubScore s = scoreText(first, txt.toString(), dur);
            cand.add(new Candidate(segs.get(i).start(), segs.get(j).end() + 0.2,
                s.score(), s.hook(), s.flow(), s.value(), s.trend(), first));
        }
        cand.sort(Comparator.comparingDouble(Candidate::score).reversed());
        List<Candidate> out = new ArrayList<>();
        if (avoid != null && !avoid.isEmpty()) {
            List<Candidate> fresh = new ArrayList<>();
            for (Candidate c : cand) {
                boolean reused = false;
                for (double[] a : avoid) {
                    if (overlapsMoreThanHalf(c.start(), c.end(), a[0], a[1])) { reused = true; break; }
                }
                if (!reused) fresh.add(c);
            }
            List<Candidate> ordered = new ArrayList<>(fresh);
            for (Candidate c : cand) if (!fresh.contains(c)) ordered.add(c);
            cand = ordered;
        }
        for (Candidate c : cand) {
            if (out.size() >= wanted) break;
            boolean overlaps = false;
            for (Candidate o : out) {
                if (c.start() < o.end() - 0.2 && c.end() > o.start() + 0.2) { overlaps = true; break; }
            }
            if (!overlaps) out.add(c);
        }
        return out;
    }

    /** Local fallback suggestions with Clipmint-compatible metadata. */
    public static List<LLMProvider.Suggestion> localSuggestions(List<WordTimestamp> words, double duration,
                                                               double minLen, double maxLen, int wanted,
                                                               List<double[]> avoid) {
        List<LLMProvider.Suggestion> out = new ArrayList<>();
        for (Candidate c : localClips(words, duration, minLen, maxLen, wanted, avoid)) {
            String title = c.firstText().split("\\s+").length > 7
                ? String.join(" ", java.util.Arrays.copyOf(c.firstText().split("\\s+"), 7))
                : c.firstText();
            title = title.replaceAll("[,.;:]+$", "");
            if (title.isBlank()) title = "Highlight";
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("local", true);
            meta.put("virality", (int) Math.round(c.score()));
            meta.put("hook", (int) Math.round(c.hook()));
            meta.put("flow", (int) Math.round(c.flow()));
            meta.put("value", (int) Math.round(c.value()));
            meta.put("trend", (int) Math.round(c.trend()));
            meta.put("why", "Picked locally from hook words, pacing and payoff density.");
            meta.put("hookText", title);
            meta.put("caption", c.firstText());
            meta.put("hashtags", List.of("#shorts", "#podcast", "#viral"));
            out.add(new LLMProvider.Suggestion(c.start(), c.end(), title,
                "Picked locally from hook words, pacing and payoff density.",
                Math.max(0.35, Math.min(0.95, c.score() / 100.0)), meta));
        }
        return out;
    }

    private static boolean overlapsMoreThanHalf(double s, double e, double a, double b) {
        double inter = Math.max(0, Math.min(e, b) - Math.max(s, a));
        double minDur = Math.min(e - s, b - a);
        return minDur > 0 && inter > 0.5 * minDur;
    }

    private static int countMatches(java.util.regex.Pattern p, String text) {
        int n = 0;
        Matcher m = p.matcher(text == null ? "" : text);
        while (m.find()) n++;
        return n;
    }

    private static int countOccurrences(String text, java.util.regex.Pattern p) {
        if (text == null) return 0;
        int n = 0;
        Matcher m = p.matcher(text);
        while (m.find()) n++;
        return n;
    }

    private static double clamp(double v, double a, double b) { return Math.min(b, Math.max(a, v)); }
}
