package com.openvideoclipper.service;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.warn;
import com.openvideoclipper.config.OvcConfig;
import com.openvideoclipper.processing.LLMProvider;
import com.openvideoclipper.processing.JobExecutionManager;
import com.openvideoclipper.service.transcription.TranscriptionProvider;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@ApplicationScoped
public class LLMHighlightService implements LLMProvider {

    @Inject
    OvcConfig config;

    @Inject
    JobExecutionManager executionManager;

    @Inject
    LlmClient llmClient;

    private final ThreadLocal<UUID> currentJobId = new ThreadLocal<>();

    @Override
    public void setJobContext(UUID jobId) {
        currentJobId.set(jobId);
    }

    @Override
    public void clearJobContext() {
        currentJobId.remove();
    }

    private UUID jobId() {
        return currentJobId.get();
    }

    private final ObjectMapper mapper = new ObjectMapper();

    /** JSON Schema for extraction: array of clips with sentence_start/sentence_end. */
    private static final Map<String, Object> EXTRACTION_SCHEMA = Map.of(
        "type", "array",
        "items", Map.of(
            "type", "object",
            "properties", Map.of(
                "sentence_start", Map.of("type", "integer"),
                "sentence_end", Map.of("type", "integer"),
                "title", Map.of("type", "string"),
                "reason", Map.of("type", "string"),
                "confidence", Map.of("type", "number")
            ),
            "required", List.of("sentence_start", "sentence_end", "title", "reason", "confidence")
        )
    );

    /** JSON Schema for refinement: object with finished boolean and clips array. */
    private static final Map<String, Object> REFINEMENT_SCHEMA = Map.of(
        "type", "object",
        "properties", Map.of(
            "finished", Map.of("type", "boolean"),
            "clips", Map.of(
                "type", "array",
                "items", Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "start", Map.of("type", "number"),
                        "end", Map.of("type", "number"),
                        "title", Map.of("type", "string"),
                        "reason", Map.of("type", "string"),
                        "confidence", Map.of("type", "number")
                    ),
                    "required", List.of("start", "end", "title", "reason", "confidence")
                )
            )
        ),
        "required", List.of("finished", "clips")
    );

    @Override
    public List<LLMProvider.Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription) {
        return extractHighlights(transcription, null);
    }

    @Override
    public List<LLMProvider.Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription, String userPrompt) {
        return extractHighlights(transcription, userPrompt, List.of());
    }

    @Override
    public List<LLMProvider.Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription, String userPrompt, List<LLMProvider.Suggestion> existingClips) {
        return extractHighlights(transcription, userPrompt, existingClips, List.of());
    }

    @Override
    public List<LLMProvider.Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription, String userPrompt,
                                                          List<LLMProvider.Suggestion> existingClips,
                                                          List<LLMProvider.AudioEventInfo> audioEvents) {
        return extractHighlights(transcription, userPrompt, existingClips, audioEvents, LLMProvider.AnalysisOptions.defaults());
    }

    @Override
    public List<LLMProvider.Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription, String userPrompt,
                                                          List<LLMProvider.Suggestion> existingClips,
                                                          List<LLMProvider.AudioEventInfo> audioEvents,
                                                          LLMProvider.AnalysisOptions options) {
        String lockedClipsSummary = null;
        if (existingClips != null && !existingClips.isEmpty()) {
            lockedClipsSummary = buildCarryOver(existingClips);
        }
        return extractHighlightsImpl(transcription, userPrompt, lockedClipsSummary,
            audioEvents != null ? audioEvents : List.of(),
            options != null ? options : LLMProvider.AnalysisOptions.defaults());
    }

    private List<LLMProvider.Suggestion> extractHighlightsImpl(
            TranscriptionProvider.TranscriptionResult transcription, String userPrompt,
            String lockedClipsSummary, List<LLMProvider.AudioEventInfo> audioEvents,
            LLMProvider.AnalysisOptions options) {
        try {
            var words = transcription.words();
            if (words.isEmpty()) return List.of();

            int segmentSize = config.getAnalysisSegmentSize();

            var allChunks = groupWordsIntoChunks(words, 0, words.size());
            double minLen = options.minLen() > 0 ? options.minLen() : 10;
            double maxLen = options.maxLen() > minLen ? options.maxLen() : 600;

            if (words.size() <= segmentSize) {
                reportPhase("analyzing", 50);
                String prompt = buildPromptSegment(words, 0, words.size(), userPrompt, allChunks, lockedClipsSummary, audioEvents, options);
                String response = llmClient.generate(prompt, EXTRACTION_SCHEMA, LlmClient.ModelRole.ANALYSIS);
                return filterAndDeduplicate(parseSuggestions(response, allChunks), 0.4, minLen, maxLen);
            }

            int totalSegments = (int) Math.ceil((double) words.size() / segmentSize);

            int minClips = 3;
            int maxRetries = 2;
            double[] confidenceThresholds = {0.4, 0.25, 0.15};
            String[] retryModifiers = {
                null,
                "\n\nBe MORE GENEROUS: include clips that are interesting even if not the absolute best. Lower your threshold for what qualifies as a clip-worthy moment.",
                "\n\nBe VERY GENEROUS: include anything remotely interesting or entertaining. Prefer to include borderline moments rather than skip them. Maximise the number of clips."
            };

            List<LLMProvider.Suggestion> allClips = new ArrayList<>();
            int lastRetry = 0;

            for (int retry = 0; retry <= maxRetries; retry++) {
                if (retry > 0 && allClips.size() >= minClips) break;
                lastRetry = retry;

                String effectivePrompt = userPrompt;
                if (retryModifiers[retry] != null) {
                    effectivePrompt = userPrompt != null
                        ? userPrompt + retryModifiers[retry]
                        : retryModifiers[retry].trim();
                }

                var segmentClips = runSegmentChain(words, segmentSize, effectivePrompt,
                    allChunks, totalSegments, retry, lockedClipsSummary, audioEvents, options);

                for (var clip : segmentClips) {
                    if (!containsClip(allClips, clip)) {
                        allClips.add(clip);
                    }
                }
            }

            allClips = filterAndDeduplicate(allClips,
                confidenceThresholds[Math.min(lastRetry, confidenceThresholds.length - 1)], minLen, maxLen);

            if (allClips.isEmpty()) return allClips;

            int pass = 0;
            while (allClips.size() > 1) {
                pass++;
                int before = allClips.size();
                reportPhase("refining_pass_" + pass, Math.min(pass * 20, 100));
                var result = refineSuggestions(allClips, userPrompt, transcription.durationSeconds(), pass, allChunks, audioEvents, options);
                allClips = result.suggestions;
                if (result.finished || converged(before, allClips)) break;
            }
            return allClips;

        } catch (Exception e) {
            error("[LLMHighlightService] Highlight extraction failed (" + llmClient.providerId() + "): "
                + e.getMessage(), e);
            throw new RuntimeException("LLM highlight extraction failed (" + llmClient.providerId() + ")", e);
        }
    }

    private List<LLMProvider.Suggestion> runSegmentChain(
            List<TranscriptionProvider.WordTimestamp> words,
            int segmentSize, String userPrompt,
            List<WordChunk> globalChunks,
            int totalSegments, int retryIndex,
            String lockedClipsSummary, List<LLMProvider.AudioEventInfo> audioEvents,
            LLMProvider.AnalysisOptions options) {

        List<LLMProvider.Suggestion> allClips = new ArrayList<>();
        int overlap = config.getAnalysisOverlapWords();
        String phasePrefix = retryIndex > 0 ? "analyzing_retry" + retryIndex + "_" : "analyzing_";

        for (int i = 0; i < totalSegments; i++) {
            int nominalStart = i * segmentSize;
            int segmentStart = Math.max(0, nominalStart - overlap);
            int segmentEnd = Math.min(words.size(), nominalStart + segmentSize + overlap);
            if (segmentEnd - segmentStart < 100) break;

            int segNum = i + 1;
            reportPhase(phasePrefix + "segment_" + segNum + "_of_" + totalSegments,
                    (int) ((double) segNum / totalSegments * 90 / (retryIndex + 1)));

            String prompt = buildPromptSegment(words, segmentStart, segmentEnd, userPrompt, globalChunks, lockedClipsSummary, audioEvents, options);
            try {
                String response = llmClient.generate(prompt, EXTRACTION_SCHEMA, LlmClient.ModelRole.ANALYSIS);
                var clips = parseSegmentResponse(response, globalChunks);

                for (var clip : clips) {
                    if (!containsClip(allClips, clip)) {
                        allClips.add(clip);
                    }
                }
            } catch (Exception e) {
                // If a segment fails, continue with the next one
                error("[LLMHighlightService] Segment " + segNum + "/" + totalSegments
                    + " failed, continuing: " + e.getMessage(), e);
                continue;
            }
        }

        return allClips;
    }

    private void reportPhase(String phase, int progress) {
        UUID id = jobId();
        if (id != null) {
            int clamped = Math.min(100, Math.max(0, progress));
            executionManager.setPhase(id, phase);
            executionManager.updateProgress(id, clamped);
            executionManager.updateAnalysisStep(id, "llm", "LLM highlight extraction",
                "running", clamped, describePhase(phase));
        }
    }

    private String describePhase(String phase) {
        if (phase == null) return "";
        if (phase.startsWith("analyzing_retry")) {
            // analyzing_retryN_segment_X_of_Y
            String rest = phase.substring("analyzing_retry".length());
            int underscore = rest.indexOf('_');
            String retryNum = underscore > 0 ? rest.substring(0, underscore) : "?";
            String seg = rest.substring(underscore + 1).replace("analyzing_segment_", "");
            return "Retry " + retryNum + ": " + seg.replace("segment_", "segment ").replace("_of_", " of ");
        }
        if (phase.startsWith("analyzing_segment_")) {
            String seg = phase.substring("analyzing_segment_".length()).replace("_of_", " of ");
            return "Segment " + seg;
        }
        if (phase.startsWith("refining_pass_")) {
            return "Refinement pass " + phase.substring("refining_pass_".length());
        }
        if ("analyzing".equals(phase)) {
            return "Analyzing transcript with LLM";
        }
        return phase;
    }

    private String buildPromptSegment(List<TranscriptionProvider.WordTimestamp> allWords,
                                       int fromIndex, int toIndex,
                                       String userPrompt,
                                       List<WordChunk> globalChunks,
                                       String lockedClipsSummary,
                                       List<LLMProvider.AudioEventInfo> audioEvents,
                                       LLMProvider.AnalysisOptions options) {
        double segStart = allWords.get(fromIndex).start();
        double segEnd = allWords.get(toIndex - 1).end();
        double lo = options != null && options.minLen() > 0 ? options.minLen() : 15;
        double hi = options != null && options.maxLen() > lo ? options.maxLen() : 90;
        int wanted = options != null && options.count() > 0 ? options.count() : 0;
        String genre = options != null && options.genre() != null && !options.genre().isBlank()
            ? options.genre().trim() + " " : "";
        String focus = options != null && options.focus() != null && !options.focus().isBlank()
            ? options.focus().trim() : (userPrompt != null && !userPrompt.isBlank() ? userPrompt.trim() : "");

        StringBuilder sb = new StringBuilder();
        // Prompt rubric adapted from Clipmint's aiClips() (MIT, (c) 2026 Bennett Church).
        sb.append("You are the clip-selection engine of a short-form video tool (like OpusClip). ")
          .append("From the timestamped transcript excerpt of a ")
          .append(genre).append("video (excerpt ").append(formatTime(segStart)).append(" to ").append(formatTime(segEnd))
          .append("), choose the ").append(wanted > 0 ? String.valueOf(wanted) : "best")
          .append(" standalone moments to post as TikTok / Reels / Shorts.\n\n");
        sb.append("The transcript was produced by ASR (speech-to-text) so some words may be misrecognized and punctuation may be missing. Ignore these transcription artifacts.\n\n");
        sb.append("Rules:\n")
          .append("- Each clip must be between ").append((int) lo).append(" and ").append((int) hi)
          .append(" seconds long and make sense on its own with no prior context.\n")
          .append("- Start exactly on a strong hook (a bold claim, question, surprising fact, conflict, or emotional line) — never mid-thought. End on a payoff or punchline, not mid-sentence.\n")
          .append("- Use only timestamps that exist in the transcript (start = a sentence's start time, end = a sentence's end time).\n")
          .append("- Clips must not overlap within your answer. Prefer variety of topics.\n");
        if (!focus.isEmpty()) {
            sb.append("- The user wants moments matching: \"").append(focus).append("\". Only pick moments relevant to that.\n");
        }
        if (options != null && options.avoidRanges() != null && !options.avoidRanges().isEmpty()) {
            sb.append("- The user asked for a NEW set. These moments were already suggested — pick different ones (only reuse one if nothing else is nearly as strong): ");
            for (int i = 0; i < options.avoidRanges().size(); i++) {
                double[] r = options.avoidRanges().get(i);
                if (i > 0) sb.append(", ");
                sb.append(String.format(Locale.ROOT, "%.1f-%.1f", r[0], r[1]));
            }
            sb.append("\n");
        }
        sb.append("\nScore each clip 0-99 with this rubric. Anchor every score to evidence in the transcript.\n")
          .append("- hook (first 3 seconds): 90+ = the opening line alone would stop a stranger (bold claim, specific number, conflict, or a question they need answered). 70 = clear and relevant but ordinary. 50 = slow, generic or needs context. Under 40 = starts mid-thought or with filler.\n")
          .append("- flow: 90+ = tight, one idea, no detours or dead air, ends on a clean payoff. 70 = mostly tight with one slow patch. 50 = rambling or the payoff is weak. Under 40 = cuts off or depends on earlier context.\n")
          .append("- value: 90+ = a specific, surprising insight, number, story payoff or laugh the viewer would share. 70 = useful but familiar. 50 = vague or obvious. Under 40 = no takeaway.\n")
          .append("- trend: how well this topic and format match what performs on TikTok, Reels and Shorts right now. 50 = no particular signal either way.\n")
          .append("- virality: your overall judgment.\n")
          .append("Calibration: in a typical video the clips should average 55-70. A clip may get 90+ only if hook, flow AND value are all 85 or higher, and at most one clip per video should reach 90 unless the material is truly exceptional. Never give round \"safe\" numbers to everything; spread the scores.\n\n");

        if (lockedClipsSummary != null && !lockedClipsSummary.isBlank()) {
            sb.append("These clips are already locked (do NOT re-suggest them):\n")
              .append(lockedClipsSummary).append("\n\n");
        }

        List<LLMProvider.AudioEventInfo> segmentAudioEvents = relevantAudioEvents(audioEvents, segStart, segEnd, 25);
        if (!segmentAudioEvents.isEmpty()) {
            sb.append("AUDIO EVENTS detected by audio analysis (signals of laughter, cheering, applause, music, etc. — use as hints for clip-worthy moments):\n");
            for (LLMProvider.AudioEventInfo ev : segmentAudioEvents) {
                sb.append("- ").append(formatTime(ev.start())).append("-").append(formatTime(ev.end()))
                  .append(": ").append(ev.label())
                  .append(" (confidence ").append(String.format(Locale.ROOT, "%.2f", ev.confidence())).append(")\n");
            }
            sb.append("\n");
        }

        sb.append("OUTPUT FORMAT:\n")
          .append("Return ONLY a JSON array of clip objects (no markdown fences, no other text). ")
          .append("Identify boundaries with sentence_start and sentence_end (inclusive sentence indices from the numbered transcript):\n")
          .append("[{\"sentence_start\":int, \"sentence_end\":int, \"title\":\"punchy 3-8 word title\", \"hook_text\":\"on-screen hook, max 8 words\", \"virality\":72, \"hook\":78, \"flow\":70, \"value\":74, \"trend\":60, \"confidence\":0.0-1.0, \"evidence\":{\"hook\":\"quote the opening words + why they work or not\",\"flow\":\"...\",\"value\":\"the specific takeaway\",\"trend\":\"...\"}, \"weaknesses\":[\"the main thing holding it back\"], \"why\":\"one sentence on why this will perform\", \"reason\":\"why clip-worthy\", \"caption\":\"1-2 sentence social post caption\", \"hashtags\":[\"#tag1\",\"#tag2\",\"#tag3\"], \"keywords\":[\"money\",\"never\",\"doubled\"], \"emojis\":[{\"word\":\"money\",\"emoji\":\"💰\"}]}]\n\n")
          .append("For captions: \"keywords\" = 6-12 single words copied exactly from inside that clip's transcript that a pro editor would color-highlight (numbers, power words, names, the punchline word). \"emojis\" = 2-5 entries, each pairing one exact word from inside the clip with one fitting emoji.\n")
          .append("If nothing clip-worthy in this excerpt, return [].\n\n");

        sb.append("Transcript (sentences numbered for easy reference):\n");

        for (int i = 0; i < globalChunks.size(); i++) {
            var c = globalChunks.get(i);
            if (c.end() < segStart) continue;
            if (c.start() > segEnd) break;
            sb.append("[SENTENCE ").append(i).append("] ").append(c.text()).append("\n");
        }

        return sb.toString();
    }

    /** Groups consecutive words into sentence-like chunks for compact transcript display. */
    private record WordChunk(double start, double end, String text) {}

    private List<WordChunk> groupWordsIntoChunks(List<TranscriptionProvider.WordTimestamp> words,
                                                  int fromIndex, int toIndex) {
        List<WordChunk> result = new ArrayList<>();
        StringBuilder currentText = new StringBuilder();
        double chunkStart = words.get(fromIndex).start();

        for (int i = fromIndex; i < toIndex; i++) {
            var w = words.get(i);
            String word = w.word();

            if (i > fromIndex) {
                var prev = words.get(i - 1);
                double gap = w.start() - prev.end();

                // Start a new chunk on: time gap > 1s, or sentence end with enough context
                boolean gapBreak = gap > 1.0 && currentText.length() > 20;
                boolean sentenceBreak = currentText.length() > 40
                    && (word.endsWith(".") || word.endsWith("!") || word.endsWith("?")
                        || word.endsWith(",") || word.startsWith("I") || word.startsWith("So"));
                boolean hardBreak = currentText.length() > 250;

                if (gapBreak || sentenceBreak || hardBreak) {
                    result.add(new WordChunk(chunkStart, prev.end(), currentText.toString().trim()));
                    currentText = new StringBuilder();
                    chunkStart = w.start();
                }
            }

            if (!currentText.isEmpty()) currentText.append(' ');
            currentText.append(word);
        }

        // Last chunk
        if (!currentText.isEmpty()) {
            result.add(new WordChunk(chunkStart, words.get(toIndex - 1).end(), currentText.toString().trim()));
        }

        return result;
    }

    private List<LLMProvider.Suggestion> parseSegmentResponse(String responseText, List<WordChunk> globalChunks) {
        String arrayJson = extractJsonArray(responseText);
        if (arrayJson != null) {
            return parseSuggestions(arrayJson, globalChunks);
        }
        String objJson = extractJsonObject(responseText);
        if (objJson == null) return List.of();
        try {
            Map<String, Object> obj = mapper.readValue(objJson.trim(), new TypeReference<>() {});
            if (obj.containsKey("clips")) {
                Object clipsRaw = obj.get("clips");
                if (clipsRaw instanceof List<?> clipsList && !clipsList.isEmpty()) {
                    return parseSuggestions(mapper.writeValueAsString(clipsList), globalChunks);
                }
                return List.of();
            }
            return parseSuggestions("[" + objJson + "]", globalChunks);
        } catch (Exception e) {
            return List.of();
        }
    }

    /** Tolerance-based dedup: checks if a clip matching title + start/end within 1s already exists. */
    private boolean containsClip(List<LLMProvider.Suggestion> clips, LLMProvider.Suggestion clip) {
        for (var c : clips) {
            if (c.title().equals(clip.title())
                    && Math.abs(c.start() - clip.start()) < 1.0
                    && Math.abs(c.end() - clip.end()) < 1.0) {
                return true;
            }
        }
        return false;
    }

    /** Build a dedup-summary string from clips found so far (used when LLM returns simple arrays). */
    private String buildCarryOver(List<LLMProvider.Suggestion> clips) {
        if (clips == null || clips.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        int n = Math.min(clips.size(), 10);
        for (int i = 0; i < n; i++) {
            var c = clips.get(i);
            if (i > 0) sb.append("; ");
            sb.append(c.title()).append(" [").append(formatTime(c.start())).append("-").append(formatTime(c.end())).append("]");
        }
        if (clips.size() > 10) sb.append("; ... and ").append(clips.size() - 10).append(" more");
        return sb.toString();
    }

    private List<LLMProvider.Suggestion> filterAndDeduplicate(List<LLMProvider.Suggestion> suggestions, double minConfidence) {
        return filterAndDeduplicate(suggestions, minConfidence, 10.0, 600.0);
    }

    private List<LLMProvider.Suggestion> filterAndDeduplicate(List<LLMProvider.Suggestion> suggestions, double minConfidence,
                                                              double minDur, double maxDur) {
        if (suggestions == null || suggestions.isEmpty()) return suggestions;

        // Heuristic: filter out transcript-editing suggestions by keyword
        List<String> bannedTitles = List.of(
            "remove", "add ", "fix ", "improve", "correct", "adjust", "modify", "reduce",
            "punctuat", "grammar", "tense", "pronoun", "clarity", "readability",
            "capitaliz", "spelling", "rephrase", "reword", "simplif",
            "transcript", "clean up", "cleanup"
        );
        List<LLMProvider.Suggestion> heuristicFiltered = new ArrayList<>();
        for (var s : suggestions) {
            String combined = (s.title() + " " + s.reason()).toLowerCase(Locale.ROOT);
            boolean banned = false;
            for (String kw : bannedTitles) {
                if (combined.contains(kw)) {
                    banned = true;
                    break;
                }
            }
            if (!banned) {
                heuristicFiltered.add(s);
            }
        }

        // Duration + confidence gate
        double floor = Math.max(4.0, minDur * 0.65);
        double cap = maxDur > 0 ? maxDur * 1.25 : 600.0;
        List<LLMProvider.Suggestion> filtered = new ArrayList<>();
        for (var s : heuristicFiltered) {
            double dur = s.end() - s.start();
            if (dur >= floor && dur <= cap && s.confidence() >= minConfidence) {
                filtered.add(s);
            }
        }
        if (filtered.isEmpty()) return filtered;

        // Sort by confidence desc, then dedup exact matches, cap at max
        filtered.sort(Comparator.comparingDouble(LLMProvider.Suggestion::confidence).reversed());

        int maxSuggestions = config.getAnalysisMaxSuggestions();
        List<LLMProvider.Suggestion> kept = new ArrayList<>();
        for (var s : filtered) {
            boolean exactDup = false;
            for (var k : kept) {
                if (Math.abs(k.start() - s.start()) < 0.1
                        && Math.abs(k.end() - s.end()) < 0.1
                        && k.title().equals(s.title())) {
                    exactDup = true;
                    break;
                }
            }
            if (!exactDup) {
                kept.add(s);
                if (kept.size() >= maxSuggestions) break;
            }
        }

        kept.sort(Comparator.comparingDouble(LLMProvider.Suggestion::start));
        return kept;
    }

    private record RefineResult(List<LLMProvider.Suggestion> suggestions, boolean finished) {}

    private RefineResult refineSuggestions(List<LLMProvider.Suggestion> suggestions,
                                            String userPrompt, Double totalDuration,
                                            int passNumber, List<WordChunk> allChunks,
                                            List<LLMProvider.AudioEventInfo> audioEvents,
                                            LLMProvider.AnalysisOptions options) {
        if (suggestions == null || suggestions.size() <= 1)
            return new RefineResult(suggestions, true);
        double lo = options != null && options.minLen() > 0 ? options.minLen() : 15;
        double hi = options != null && options.maxLen() > lo ? options.maxLen() : 90;

        StringBuilder sb = new StringBuilder();
        sb.append("You are a clip-curation assistant. Below are candidate clips extracted from a video. ")
          .append("Refine them into a clean, non-overlapping, ranked list.\n\n");

        if (totalDuration != null) {
            sb.append("Full video duration: ").append(formatTime(totalDuration)).append(".\n");
        }
        sb.append("Refinement pass: ").append(passNumber).append(".\n\n");

        sb.append("Current clips:\n");
        for (int i = 0; i < suggestions.size(); i++) {
            var s = suggestions.get(i);
            sb.append("[").append(i + 1).append("] ")
              .append(formatTime(s.start())).append(" - ").append(formatTime(s.end()))
              .append(" | \"").append(s.title())
              .append("\" | ").append(s.reason())
              .append(" | confidence=").append(String.format(Locale.ROOT, "%.2f", s.confidence()))
              .append("\n");

            // Include transcript text covering this clip's time range for boundary snapping
            if (allChunks != null) {
                var ctx = getTranscriptContext(allChunks, s.start(), s.end());
                if (ctx != null) {
                    sb.append("     Transcript:\n");
                    for (var line : ctx) {
                        sb.append("     [").append(formatTime(line.start)).append(" - ").append(formatTime(line.end))
                          .append("] ").append(line.text).append("\n");
                    }
                }
            }
            List<LLMProvider.AudioEventInfo> clipAudioEvents = relevantAudioEvents(audioEvents, s.start(), s.end(), 8);
            if (!clipAudioEvents.isEmpty()) {
                sb.append("     Audio events: ");
                for (int j = 0; j < clipAudioEvents.size(); j++) {
                    var ev = clipAudioEvents.get(j);
                    if (j > 0) sb.append("; ");
                    sb.append(ev.label()).append(" @ ").append(formatTime(ev.start()))
                      .append("-").append(formatTime(ev.end()))
                      .append(" (").append(String.format(Locale.ROOT, "%.2f", ev.confidence())).append(")");
                }
                sb.append("\n");
            }
        }

        sb.append("\nTASKS:\n");
        sb.append("1. Merge overlapping or adjacent clips that capture the same moment.\n");
        sb.append("2. Remove near-duplicates (same moment, slightly different boundaries).\n");
        sb.append("3. Adjust start/end times to natural boundaries — use the transcript text to snap to sentence boundaries.\n");
        sb.append("4. Re-rank: best, most interesting clip first.\n");
        sb.append("5. Each clip must be ").append((int) lo).append("-").append((int) hi).append(" seconds duration.\n");
        sb.append("6. Keep only clips that match the user's criteria.\n\n");

        if (userPrompt != null && !userPrompt.isBlank()) {
            sb.append("User's clip criteria:\n").append(userPrompt.trim()).append("\n\n");
        }

        int maxOut = config.getAnalysisMaxSuggestions();
        sb.append("OUTPUT FORMAT:\n");
        sb.append("Return a JSON object with two fields:\n");
        sb.append("  \"finished\": boolean — set true ONLY if the clip list is already optimal and no more refinement would help.\n");
        sb.append("  \"clips\": array of up to ").append(maxOut)
          .append(" clip objects. If none survive, set clips to [].\n");
        sb.append("Clip format: {\"start\":float, \"end\":float, \"title\":string, \"reason\":string, \"confidence\":float}\n");
        sb.append("Return ONLY the JSON object, no other text.\n\n");
        sb.append("If the list is already clean and you wouldn't change anything, set finished: true.\n");
        sb.append("Otherwise set finished: false so another pass can improve it.\n");

        try {
            String response = llmClient.generate(sb.toString(), REFINEMENT_SCHEMA, LlmClient.ModelRole.REFINEMENT);
            String json = extractJsonObject(response);
            if (json == null) return new RefineResult(suggestions, false);

            Map<String, Object> obj = mapper.readValue(json, new TypeReference<>() {});
            boolean finished = obj.get("finished") instanceof Boolean b && b;

            Object clipsRaw = obj.get("clips");
            if (clipsRaw instanceof List<?> clipsList && !clipsList.isEmpty()) {
                String clipsJson = mapper.writeValueAsString(clipsList);
                List<LLMProvider.Suggestion> refined = parseSuggestions(clipsJson);
                if (!refined.isEmpty()) {
                    refined = mergeMetaFromOriginal(refined, suggestions);
                    return new RefineResult(filterAndDeduplicate(refined, 0.4, lo, hi), finished);
                }
            }
            return new RefineResult(suggestions, false);
        } catch (Exception e) {
            warn("[LLMHighlightService] Refinement pass " + passNumber + " failed, keeping previous suggestions: " + e.getMessage());
            return new RefineResult(suggestions, false);
        }
    }

    /** Returns the transcript chunks overlapping a [start, end] time range, plus one chunk of context on each side. */
    private List<WordChunk> getTranscriptContext(List<WordChunk> chunks, double start, double end) {
        List<WordChunk> result = new ArrayList<>();
        int firstIdx = -1, lastIdx = -1;
        for (int i = 0; i < chunks.size(); i++) {
            var c = chunks.get(i);
            if (c.start() <= end && c.end() >= start) {
                if (firstIdx < 0) firstIdx = i;
                lastIdx = i;
            }
        }
        if (firstIdx < 0) return result;
        // Include one extra chunk before and after for context
        int from = Math.max(0, firstIdx - 1);
        int to = Math.min(chunks.size(), lastIdx + 2);
        for (int i = from; i < to; i++) {
            result.add(chunks.get(i));
        }
        return result;
    }

    private List<LLMProvider.AudioEventInfo> relevantAudioEvents(List<LLMProvider.AudioEventInfo> audioEvents,
                                                                  double start, double end, int max) {
        if (audioEvents == null || audioEvents.isEmpty()) return List.of();
        List<LLMProvider.AudioEventInfo> result = new ArrayList<>();
        for (LLMProvider.AudioEventInfo ev : audioEvents) {
            if (ev.end() < start || ev.start() > end) continue;
            result.add(ev);
        }
        result.sort(Comparator.comparingDouble(LLMProvider.AudioEventInfo::start));
        if (result.size() > max) {
            return new ArrayList<>(result.subList(0, max));
        }
        return result;
    }

    private boolean converged(int sizeBefore, List<LLMProvider.Suggestion> current) {
        int after = current.size();
        if (after == sizeBefore || after <= 1) return true;
        return after > sizeBefore * 0.8;
    }

    private List<LLMProvider.Suggestion> mergeMetaFromOriginal(List<LLMProvider.Suggestion> refined,
                                                              List<LLMProvider.Suggestion> original) {
        List<LLMProvider.Suggestion> out = new ArrayList<>();
        for (LLMProvider.Suggestion r : refined) {
            Map<String, Object> meta = r.meta();
            if (meta == null || meta.isEmpty()) {
                LLMProvider.Suggestion best = null;
                double bestScore = 0;
                for (LLMProvider.Suggestion o : original) {
                    if (o.meta() == null || o.meta().isEmpty()) continue;
                    double inter = Math.min(r.end(), o.end()) - Math.max(r.start(), o.start());
                    double union = Math.max(r.end(), o.end()) - Math.min(r.start(), o.start());
                    double iou = union > 0 ? inter / union : 0;
                    if (iou > bestScore) { bestScore = iou; best = o; }
                }
                if (best != null && bestScore >= 0.25) meta = best.meta();
            }
            out.add(new LLMProvider.Suggestion(r.start(), r.end(), r.title(), r.reason(), r.confidence(), meta));
        }
        return out;
    }

    private List<LLMProvider.Suggestion> parseSuggestions(String responseText) {
        return parseSuggestions(responseText, null);
    }

    private List<LLMProvider.Suggestion> parseSuggestions(String responseText, List<WordChunk> globalChunks) {
        String json = extractJsonArray(responseText);
        if (json == null) return List.of();
        try {
            List<Map<String, Object>> items = mapper.readValue(json, new TypeReference<>() {});
            List<LLMProvider.Suggestion> result = new ArrayList<>();
            for (Map<String, Object> item : items) {
                double start;
                double end;
                Object ss = item.get("sentence_start");
                Object se = item.get("sentence_end");
                if (ss instanceof Number sNum && se instanceof Number eNum && globalChunks != null) {
                    int startIdx = sNum.intValue();
                    int endIdx = eNum.intValue();
                    if (startIdx >= 0 && startIdx < globalChunks.size()
                            && endIdx >= 0 && endIdx < globalChunks.size()
                            && endIdx >= startIdx) {
                        start = globalChunks.get(startIdx).start();
                        end = globalChunks.get(endIdx).end();
                    } else {
                        continue;
                    }
                } else {
                    start = toDouble(item.get("start"));
                    end = toDouble(item.get("end"));
                }
                if (end <= start) continue;
                String title = str(item.get("title"), "Clip");
                String reason = str(item.get("reason"), str(item.get("why"), ""));
                double confidence = item.get("confidence") instanceof Number
                    ? toDouble(item.get("confidence"))
                    : clamp01(toDouble(item.get("virality")) / 100.0, 0.5);
                if (confidence <= 0 && item.get("virality") instanceof Number) {
                    confidence = clamp01(toDouble(item.get("virality")) / 100.0, 0.5);
                }
                Map<String, Object> meta = new LinkedHashMap<>();
                for (String key : List.of("hook_text", "virality", "hook", "flow", "value", "trend",
                        "evidence", "weaknesses", "why", "caption", "hashtags", "keywords", "emojis")) {
                    if (item.containsKey(key) && item.get(key) != null) meta.put(key, item.get(key));
                }
                if (!meta.containsKey("hookText") && meta.get("hook_text") != null) {
                    meta.put("hookText", meta.get("hook_text"));
                }
                result.add(new LLMProvider.Suggestion(start, end, title, reason, confidence, meta));
            }
            return result;
        } catch (Exception e) {
            error("[LLMHighlightService] Failed to parse suggestions JSON: " + e.getMessage(), e);
            return List.of();
        }
    }

    private static String str(Object v, String def) {
        return v == null ? def : String.valueOf(v);
    }

    private static double clamp01(double v, double def) {
        if (Double.isNaN(v)) return def;
        return Math.max(0, Math.min(1, v));
    }

    private String extractJsonArray(String text) {
        if (text == null) return null;
        int start = text.indexOf('[');
        int end = text.lastIndexOf(']');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1);
        }
        return null;
    }

    private String extractJsonObject(String text) {
        if (text == null) return null;
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1);
        }
        return null;
    }

    private double toDouble(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s); } catch (NumberFormatException e) { return 0; }
        }
        return 0;
    }

    private String formatTime(double seconds) {
        int total = (int) Math.round(seconds);
        int mins = total / 60;
        int secs = total % 60;
        return String.format("%d:%02d", mins, secs);
    }

    private String escapeJson(String s) {
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
