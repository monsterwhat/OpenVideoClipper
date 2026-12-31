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
 * Optional face/subject tracking for auto-reframe and split layouts. Invokes
 * scripts/track_faces.py (OpenCV) and caches per-job results. Degrades
 * gracefully to center crop when OpenCV or the script is unavailable.
 */
@ApplicationScoped
public class FaceTrackService {

    @Inject
    OvcConfig config;

    private final ObjectMapper mapper = new ObjectMapper();

    public record Box(double x, double y, double w, double h) {}
    public record Face(double x, double y, double w, double h) {}
    public record Sample(double t, double x, double y, double confidence, List<Face> faces) {
        public Sample(double t, double x, double y) {
            this(t, x, y, 1.0, List.of());
        }
    }
    public record TrackResult(List<Sample> samples, Box webcamBox, String source) {
        public boolean hasSamples() { return samples != null && !samples.isEmpty(); }
        public static TrackResult empty(String source) { return new TrackResult(List.of(), null, source); }
    }

    /** Returns already-cached tracking only, or null when no cache exists (preview-safe, no Python run). */
    public TrackResult cached(UUID jobId) {
        if (jobId == null) return null;
        Path cache = config.getProjectTrackingPath(jobId).resolve("tracking.json");
        if (!Files.exists(cache)) return null;
        try {
            JsonNode root = mapper.readTree(Files.readString(cache));
            TrackResult cached = parseResult(root, "cached");
            if (cached.hasSamples() || cached.webcamBox() != null) return cached;
        } catch (Exception e) {
            warn("[FaceTrackService] Ignoring unreadable tracking cache: " + e.getMessage());
        }
        return null;
    }

    /** Returns tracked samples for the job, or an empty result if unavailable. */
    public TrackResult track(UUID jobId, Path videoPath) {
        if (jobId == null || videoPath == null || !Files.exists(videoPath)) {
            return TrackResult.empty("unavailable");
        }
        Path cache = config.getProjectTrackingPath(jobId).resolve("tracking.json");
        if (Files.exists(cache)) {
            try {
                JsonNode root = mapper.readTree(Files.readString(cache));
                TrackResult cached = parseResult(root, "cached");
                if (cached.hasSamples() || cached.webcamBox() != null) return cached;
            } catch (Exception e) {
                warn("[FaceTrackService] Ignoring unreadable tracking cache: " + e.getMessage());
            }
        }
        Path script = resolveScript();
        if (script == null) {
            warn("[FaceTrackService] scripts/track_faces.py not found; using center crop fallback");
            return TrackResult.empty("center");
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
                return TrackResult.empty("center");
            }
            if (p.exitValue() != 0) {
                warn("[FaceTrackService] Face tracking unavailable/skipped (OpenCV missing or error): "
                    + abbreviate(out.toString()));
                return TrackResult.empty("center");
            }
            String jsonLine = lastJsonLine(out.toString());
            if (jsonLine == null) {
                warn("[FaceTrackService] No JSON result from face tracking");
                return TrackResult.empty("center");
            }
            JsonNode root = mapper.readTree(jsonLine);
            if (!"complete".equals(root.path("type").asText())) {
                warn("[FaceTrackService] Face tracking failed: " + root.path("error").asText("unknown error"));
                return TrackResult.empty("center");
            }
            TrackResult result = parseResult(root, "face");
            Map<String, Object> cacheObj = new LinkedHashMap<>();
            cacheObj.put("jobId", jobId.toString());
            cacheObj.put("samples", result.samples());
            cacheObj.put("webcamBox", result.webcamBox());
            cacheObj.put("source", result.source());
            Files.createDirectories(cache.getParent());
            Files.writeString(cache, mapper.writeValueAsString(cacheObj));
            info("[FaceTrackService] Cached " + result.samples().size() + " tracking samples for job " + jobId
                + (result.webcamBox() != null ? " (webcam box detected)" : ""));
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            warn("[FaceTrackService] Face tracking interrupted");
            if (p != null && p.isAlive()) p.destroyForcibly();
            return TrackResult.empty("center");
        } catch (Exception e) {
            error("[FaceTrackService] Face tracking failed: " + e.getMessage(), e);
            if (p != null && p.isAlive()) p.destroyForcibly();
            return TrackResult.empty("center");
        }
    }

    /** Confidence-weighted average normalized face center for a [start,end] window; defaults to center. */
    public static double[] centerForWindow(List<Sample> samples, double start, double end) {
        if (samples == null || samples.isEmpty()) return new double[]{0.5, 0.4};
        double sw = 0, sx = 0, sy = 0;
        double lastX = 0.5, lastY = 0.4, lastT = Double.NEGATIVE_INFINITY;
        for (Sample s : samples) {
            if (s.t() >= start - 1.5 && s.t() <= end + 1.5) {
                double w = Math.max(0.05, s.confidence());
                sw += w; sx += s.x() * w; sy += s.y() * w;
            }
            if (s.t() <= start + 0.5 && s.t() > lastT) {
                lastT = s.t(); lastX = s.x(); lastY = s.y();
            }
        }
        if (sw > 0.25) return new double[]{sx / sw, sy / sw};
        if (lastT > Double.NEGATIVE_INFINITY) return new double[]{lastX, lastY};
        Sample first = samples.get(0);
        return new double[]{first.x(), first.y()};
    }

    private TrackResult parseResult(JsonNode root, String defaultSource) {
        List<Sample> samples = new ArrayList<>();
        JsonNode arr = root.has("samples") ? root.get("samples") : root;
        if (arr != null && arr.isArray()) {
            for (JsonNode n : arr) {
                List<Face> faces = new ArrayList<>();
                JsonNode farr = n.get("faces");
                if (farr != null && farr.isArray()) {
                    for (JsonNode f : farr) {
                        faces.add(new Face(f.path("x").asDouble(), f.path("y").asDouble(),
                            f.path("w").asDouble(), f.path("h").asDouble()));
                    }
                }
                double conf = n.has("confidence") ? n.path("confidence").asDouble(1.0) : 1.0;
                samples.add(new Sample(n.path("t").asDouble(), n.path("x").asDouble(0.5),
                    n.path("y").asDouble(0.4), conf, faces));
            }
        }
        Box webcam = null;
        JsonNode wb = root.get("webcamBox");
        if (wb != null && !wb.isNull() && wb.has("w") && wb.has("h")) {
            webcam = new Box(wb.path("x").asDouble(0), wb.path("y").asDouble(0),
                wb.path("w").asDouble(), wb.path("h").asDouble());
        }
        String source = root.path("source").asText(defaultSource);
        return new TrackResult(samples, webcam, source);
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
