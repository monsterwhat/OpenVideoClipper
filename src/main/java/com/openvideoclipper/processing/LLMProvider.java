package com.openvideoclipper.processing;

import com.openvideoclipper.service.transcription.TranscriptionProvider;
import java.util.List;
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

    /** Set job context for progress reporting during analysis. No-op default. */
    default void setJobContext(UUID jobId) {}

    /** Clear job context after analysis completes. */
    default void clearJobContext() {}

    record AudioEventInfo(double start, double end, String label, double confidence) {}

    record Suggestion(double start, double end, String title, String reason, double confidence) {}
}
