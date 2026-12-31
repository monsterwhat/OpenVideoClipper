package com.openvideoclipper.service.studio;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.config.OvcConfig;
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
 * Optional face/subject tracking for auto-reframe. Invokes
 * scripts/track_faces.py (OpenCV); degrades gracefully to center crop when
 * OpenCV or the script is unavailable. Results are cached per job.
 */
@ApplicationScoped
public class FaceTrackService {

    @Inject
    OvcConfig config;

    private final ObjectMapper mapper = new ObjectMapper();

    public record Sample(double t, double x, double y) {}

    /** Returns tracked samples for the job, or an empty list if unavailable. */
    public List<Sample> track(UUID jobId, Path videoPath) {
        if (jobId == null || videoPath == null || !Files.exists(videoPath)) return List.of();
        Path cache = config.getProjectTrackingPath(jobId).resolve("tracking.json");
        if (Files.exists(cache)) {
            try {
                JsonNode root = mapper.readTree(Files.readString(cache));
                return parseSamples(root);
            } catch (Exception e) {
                warn("[FaceTrackService] Ignoring unreadable tracking cache: " + e.getMessage());
            }
        }
        Path script = resolveScript();
        if (script == null) {
            warn("[FaceTrackService] scripts/track_faces.py not found; using center crop fallback");
            return List.of();
        }
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(findPython(), script.toString(),
                videoPath.toAbsolutePath().toString());
            pb.redirectErrorStream(true);
            p = pb.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            boolean done = p.waitFor(15, TimeUnit.MINUTES);
            if (!done) {
                p.destroyForcibly();
                warn("[FaceTrackService] Face tracking timed out; using center crop fallback");
                return List.of();
            }
            if (p.exitValue() != 0) {
                warn("[FaceTrackService] Face tracking unavailable/skipped (OpenCV missing or error): "
                    + abbreviate(out.toString()));
                return List.of();
            }
            String jsonLine = lastJsonLine(out.toString());
            if (jsonLine == null) {
                warn("[FaceTrackService] No JSON result from face tracking");
                return List.of();
            }
            JsonNode root = mapper.readTree(jsonLine);
            if (!"complete".equals(root.path("type").asText())) {
                warn("[FaceTrackService] Face tracking failed: " + root.path("error").asText("unknown error"));
                return List.of();
            }
            List<Sample> samples = parseSamples(root);
            Map<String, Object> cacheObj = new LinkedHashMap<>();
            cacheObj.put("jobId", jobId.toString());
            cacheObj.put("samples", samples);
            Files.createDirectories(cache.getParent());
            Files.writeString(cache, mapper.writeValueAsString(cacheObj));
            info("[FaceTrackService] Cached " + samples.size() + " tracking samples for job " + jobId);
            return samples;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            warn("[FaceTrackService] Face tracking interrupted");
            if (p != null && p.isAlive()) p.destroyForcibly();
            return List.of();
        } catch (Exception e) {
            error("[FaceTrackService] Face tracking failed: " + e.getMessage(), e);
            if (p != null && p.isAlive()) p.destroyForcibly();
            return List.of();
        }
    }

    /** Computes average normalized crop center for a [start,end] window; defaults to center. */
    public static double[] centerForWindow(List<Sample> samples, double start, double end) {
        if (samples == null || samples.isEmpty()) return new double[]{0.5, 0.5};
        double sx = 0, sy = 0;
        int n = 0;
        for (Sample s : samples) {
            if (s.t() >= start - 1.0 && s.t() <= end + 1.0) {
                sx += s.x();
                sy += s.y();
                n++;
            }
        }
        if (n == 0) {
            Sample nearest = samples.get(0);
            double best = Math.abs(nearest.t() - start);
            for (Sample s : samples) {
                double d = Math.abs(s.t() - start);
                if (d < best) { best = d; nearest = s; }
            }
            return new double[]{nearest.x(), nearest.y()};
        }
        return new double[]{sx / n, sy / n};
    }

    private List<Sample> parseSamples(JsonNode root) {
        List<Sample> samples = new ArrayList<>();
        JsonNode arr = root.has("samples") ? root.get("samples") : root;
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr) {
                samples.add(new Sample(n.path("t").asDouble(), n.path("x").asDouble(0.5), n.path("y").asDouble(0.4)));
            }
        }
        return samples;
    }

    private static String lastJsonLine(String output) {
        String[] lines = output.split("\\r?\\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (line.startsWith("{")) return line;
        }
        return null;
    }

    private static String abbreviate(String s) {
        String t = s == null ? "" : s.replace('\n', ' ').trim();
        return t.length() > 300 ? t.substring(0, 300) + "..." : t;
    }

    private Path resolveScript() {
        String userDir = System.getProperty("user.dir", ".");
        Path p = Path.of(userDir, "scripts", "track_faces.py");
        if (p.toFile().exists()) return p;
        Path parent = Path.of(userDir, "..", "scripts", "track_faces.py");
        if (parent.toFile().exists()) return parent;
        return null;
    }

    private String findPython() {
        for (String cmd : List.of("python", "python3")) {
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd, "--version");
                pb.redirectErrorStream(true);
                Process p = pb.start();
                if (p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0) return cmd;
            } catch (Exception e) {
                info("[FaceTrackService] Python probe failed for " + cmd + ": " + e.getMessage());
            }
        }
        return "python";
    }
}
