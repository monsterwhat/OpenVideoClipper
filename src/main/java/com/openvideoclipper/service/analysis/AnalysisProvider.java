package com.openvideoclipper.service.analysis;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface AnalysisProvider {
    String id();
    String displayName();
    boolean isAvailable();
    AnalysisResult analyze(Path videoPath, Path audioPath) throws AnalysisException;

    /** Optional job context for progress reporting during analysis. */
    default void setJobContext(UUID jobId) {}

    /** Clear job context after analysis completes. */
    default void clearJobContext() {}

    record AnalysisResult(
        String type,
        List<AnalysisEvent> events
    ) {}

    record AnalysisEvent(
        double start,
        double end,
        String label,
        double confidence,
        Map<String, Object> metadata
    ) {}

    class AnalysisException extends RuntimeException {
        public AnalysisException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
