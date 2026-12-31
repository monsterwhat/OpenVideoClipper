package com.openvideoclipper.processing;

import com.openvideoclipper.service.transcription.TranscriptionProvider;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface LLMProvider {

    List<Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription);

    List<Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription, String userPrompt);

    /** Extract highlights while avoiding duplicates of existing clips (e.g. locked suggestions from a previous run). */
    default List<Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription, String userPrompt, List<Suggestion> existingClips) {
        return extractHighlights(transcription, userPrompt);
    }

    /** Extract highlights with audio-event analysis context (laughter, applause, music, etc.). */
    default List<Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription, String userPrompt,
                                               List<Suggestion> existingClips, List<AudioEventInfo> audioEvents) {
        return extractHighlights(transcription, userPrompt, existingClips);
    }

    /** Extract highlights with audio events and re-analysis options (length/count/genre/focus/avoid). */
    default List<Suggestion> extractHighlights(TranscriptionProvider.TranscriptionResult transcription, String userPrompt,
                                               List<Suggestion> existingClips, List<AudioEventInfo> audioEvents,
                                               AnalysisOptions options) {
        return extractHighlights(transcription, userPrompt, existingClips, audioEvents);
    }

    /** Set job context for progress reporting during analysis. No-op default. */
    default void setJobContext(UUID jobId) {}

    /** Clear job context after analysis completes. */
    default void clearJobContext() {}

    record AudioEventInfo(double start, double end, String label, double confidence) {}

    record AnalysisOptions(double minLen, double maxLen, int count, String genre, String focus,
                           List<double[]> avoidRanges) {
        public static AnalysisOptions defaults() {
            return new AnalysisOptions(15, 90, 0, "", "", List.of());
        }
    }

    record Suggestion(double start, double end, String title, String reason, double confidence,
                      Map<String, Object> meta) {
        public Suggestion(double start, double end, String title, String reason, double confidence) {
            this(start, end, title, reason, confidence, Map.of());
        }
    }
}
