package com.openvideoclipper.service.analysis;

import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.error;
import com.openvideoclipper.config.OvcConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class AnalysisService {

    @Inject
    Instance<AnalysisProvider> providers;

    @Inject
    OvcConfig config;

    public List<AnalysisProvider.AnalysisResult> runAll(Path videoPath, Path audioPath, List<String> enabledProviderIds) {
        return runAll(videoPath, audioPath, enabledProviderIds, null);
    }

    public List<AnalysisProvider.AnalysisResult> runAll(Path videoPath, Path audioPath,
                                                        List<String> enabledProviderIds, UUID jobId) {
        List<AnalysisProvider.AnalysisResult> allResults = new ArrayList<>();

        // Filter by requested provider IDs first so unrequested providers do not
        // pay their availability-check cost (e.g. Python imports) on every step.
        List<AnalysisProvider> activeProviders = providers.stream()
                .filter(p -> enabledProviderIds.contains(p.id()))
                .filter(p -> p.isAvailable())
                .toList();

        for (AnalysisProvider provider : activeProviders) {
            if (jobId != null) {
                provider.setJobContext(jobId);
            }
            try {
                info("[AnalysisService] Running " + provider.displayName() + "...");
                allResults.add(provider.analyze(videoPath, audioPath));
            } catch (Exception e) {
                error("[AnalysisService] " + provider.displayName() + " failed: " + e.getMessage(), e);
            } finally {
                if (jobId != null) {
                    provider.clearJobContext();
                }
            }
        }

        return allResults;
    }
}
