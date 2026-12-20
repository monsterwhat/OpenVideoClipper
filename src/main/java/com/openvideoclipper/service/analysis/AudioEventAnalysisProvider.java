package com.openvideoclipper.service.analysis;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.config.OvcConfig;
import com.openvideoclipper.processing.JobExecutionManager;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Detects AudioSet-style audio events (laughter, clapping, cheering, applause,
 * music, shouting, etc.) using scripts/analyze_audio.py and the AST model.
 * Opt-in through ovc.audio-events.enabled; unavailable models/dependencies
 * cause the provider to be skipped rather than failing the job.
 */
@ApplicationScoped
public class AudioEventAnalysisProvider implements AnalysisProvider {

    @Inject
    OvcConfig config;

    @Inject
    JobExecutionManager executionManager;

    private final ObjectMapper mapper = new ObjectMapper();
    private final ThreadLocal<UUID> currentJobId = new ThreadLocal<>();

    public void setJobContext(UUID jobId) {
        currentJobId.set(jobId);
    }

    public void clearJobContext() {
        currentJobId.remove();
    }

    @Override
    public String id() {
        return "audio_events";
    }

    @Override
    public String displayName() {
        return "Audio Event Analysis (AST)";
    }

    @Override
    public boolean isAvailable() {
        if (!config.isAudioEventsEnabled()) {
            return false;
        }
        if (resolveScript() == null) {
            warn("[AudioEventAnalysisProvider] scripts/analyze_audio.py not found; audio event analysis disabled");
            return false;
        }
        String model = config.getAudioEventsModel();
        if (model == null || model.isBlank()) {
            warn("[AudioEventAnalysisProvider] No audio events model configured; skipping");
            return false;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(
                findPython(), "-c", "import torch, transformers, soundfile, numpy; print('ok')"
            );
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                while (reader.readLine() != null) {
                    // drain output so the process can exit
                }
            }
            boolean done = p.waitFor(20, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                warn("[AudioEventAnalysisProvider] Python dependency check timed out");
                return false;
            }
            if (p.exitValue() != 0) {
                warn("[AudioEventAnalysisProvider] Python dependencies unavailable (need torch, transformers, soundfile, numpy)");
                return false;
            }
            return true;
        } catch (Exception e) {
            warn("[AudioEventAnalysisProvider] Availability check failed: " + e.getMessage());
            return false;
        }
    }

    @Override
    public AnalysisResult analyze(Path videoPath, Path audioPath) throws AnalysisException {
        Path source = null;
        if (audioPath != null && Files.exists(audioPath)) {
            source = audioPath;
        } else if (videoPath != null && Files.exists(videoPath)) {
            source = videoPath;
        }
        if (source == null) {
            throw new AnalysisException("No audio or video file available for audio event analysis", null);
        }
        Path script = resolveScript();
        if (script == null) {
            throw new AnalysisException("scripts/analyze_audio.py not found", null);
        }
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(findPython());
            cmd.add(script.toString());
            cmd.add(source.toAbsolutePath().toString());
            cmd.add("--model");
            cmd.add(config.getAudioEventsModel().trim());
            cmd.add("--threshold");
            cmd.add(String.valueOf(config.getAudioEventsThreshold()));
            cmd.add("--min-duration");
            cmd.add(String.valueOf(config.getAudioEventsMinDuration()));
            cmd.add("--merge-gap");
            cmd.add(String.valueOf(config.getAudioEventsMergeGap()));

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            UUID jobId = currentJobId.get();
            if (jobId != null) {
                executionManager.trackProcess(jobId, p);
            }

            StringBuilder errorOutput = new StringBuilder();
            List<AnalysisProvider.AnalysisEvent> events = new ArrayList<>();
            boolean complete = false;

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("{")) {
                        try {
                            JsonNode node = mapper.readTree(line);
                            String type = node.path("type").asText("");
                            if ("progress".equals(type)) {
                                reportProgress(jobId, node);
                            } else if ("complete".equals(type)) {
                                complete = true;
                                events.addAll(parseEvents(node));
                            } else if ("error".equals(type)) {
                                errorOutput.append(node.path("error").asText(line)).append('\n');
                            } else {
                                errorOutput.append(line).append('\n');
                            }
                        } catch (Exception parseErr) {
                            errorOutput.append(line).append('\n');
                        }
                    } else if (!line.isBlank()) {
                        errorOutput.append(line).append('\n');
                    }
                }
            }

            boolean done = p.waitFor(30, TimeUnit.MINUTES);
            if (!done) {
                p.destroyForcibly();
                throw new AnalysisException("Audio event analysis timed out", null);
            }
            if (p.exitValue() != 0) {
                String detail = errorOutput.toString().trim();
                error("[AudioEventAnalysisProvider] Audio event analysis failed: " + detail);
                throw new AnalysisException("Audio event analysis failed: "
                    + (detail.isEmpty() ? "process exited with code " + p.exitValue() : detail), null);
            }
            if (!complete) {
                throw new AnalysisException("Audio event analysis returned no complete result", null);
            }
            info("[AudioEventAnalysisProvider] Found " + events.size() + " audio events (model="
                + config.getAudioEventsModel() + ")");
            return new AnalysisResult("audio", events);
        } catch (AnalysisException e) {
            throw e;
        } catch (Exception e) {
            error("[AudioEventAnalysisProvider] Failed to run audio event analysis: " + e.getMessage(), e);
            throw new AnalysisException("Failed to run audio event analysis", e);
        }
    }

    private void reportProgress(UUID jobId, JsonNode node) {
        if (jobId == null) return;
        int pct = Math.max(0, Math.min(99, node.path("pct").asInt(0)));
        int window = node.path("window").asInt(0);
        int total = node.path("total_windows").asInt(0);
        String detail = total > 0
            ? "Analyzing audio window " + window + " of " + total
            : "Analyzing audio events...";
        executionManager.updateProgress(jobId, pct);
        executionManager.updateAnalysisStep(jobId, "audio_events", "Audio event analysis",
            "running", pct, detail);
    }

    private List<AnalysisProvider.AnalysisEvent> parseEvents(JsonNode root) {
        List<AnalysisProvider.AnalysisEvent> events = new ArrayList<>();
        JsonNode array = root.get("events");
        if (array == null || !array.isArray()) return events;
        for (JsonNode ev : array) {
            double start = ev.path("start").asDouble();
            double end = ev.path("end").asDouble();
            String label = ev.path("label").asText("Audio event");
            double confidence = ev.path("confidence").asDouble(0.5);
            if (end <= start) continue;
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("source", "ast");
            metadata.put("rawLabel", ev.path("raw_label").asText(label));
            metadata.put("model", config.getAudioEventsModel());
            events.add(new AnalysisProvider.AnalysisEvent(start, end, label, confidence, metadata));
        }
        return events;
    }

    private Path resolveScript() {
        String userDir = System.getProperty("user.dir", ".");
        Path p = Path.of(userDir, "scripts", "analyze_audio.py");
        if (p.toFile().exists()) return p;
        Path parent = Path.of(userDir, "..", "scripts", "analyze_audio.py");
        if (parent.toFile().exists()) return parent;
        return null;
    }

    private String findPython() {
        for (String cmd : List.of("python", "python3")) {
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd, "--version");
                pb.redirectErrorStream(true);
                Process p = pb.start();
                if (p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0) {
                    return cmd;
                }
            } catch (Exception e) {
                info("[AudioEventAnalysisProvider] Python probe failed for " + cmd + ": " + e.getMessage());
            }
        }
        return "python";
    }
}
