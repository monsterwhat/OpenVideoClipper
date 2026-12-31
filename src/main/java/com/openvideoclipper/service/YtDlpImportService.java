package com.openvideoclipper.service;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;

import com.openvideoclipper.config.OvcConfig;
import com.openvideoclipper.entity.VideoJob;
import io.quarkus.arc.Arc;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Server-side link import via yt-dlp (inspired by Clipmint's desktop
 * linkfetch.js). Downloads the yt-dlp binary per OS/arch into the storage
 * tools directory on first use, updates it at most once a day, cleans old
 * downloads (>3 days), reports progress, and creates a normal OVC job.
 * Never bundles binaries in the repository.
 */
@ApplicationScoped
public class YtDlpImportService {

    @Inject OvcConfig config;
    @Inject VideoService videoService;

    private final Map<String, Map<String, Object>> imports = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "ovc-link-import");
        t.setDaemon(true);
        return t;
    });
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public static String ytdlpAsset() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        if (os.contains("win")) return "yt-dlp.exe";
        if (os.contains("mac")) return "yt-dlp_macos";
        return arch.contains("aarch64") || arch.contains("arm64") ? "yt-dlp_linux_aarch64" : "yt-dlp_linux";
    }

    /** Format/selection args for the requested quality (720 / 1080 / best). */
    public static List<String> formatArgs(String quality) {
        String q = quality == null ? "1080" : quality.trim().toLowerCase();
        List<String> args = new ArrayList<>();
        switch (q) {
            case "720" -> {
                args.add("-S"); args.add("res:720,vcodec:avc1,acodec:m4a");
                args.add("-f"); args.add("bv*[height<=720]+ba/b[height<=720]/bv*+ba/b");
            }
            case "best" -> {
                args.add("-S"); args.add("res,fps,vcodec:avc1,acodec:m4a");
                args.add("-f"); args.add("bv*+ba/b");
            }
            default -> {
                args.add("-S"); args.add("res:1080,vcodec:avc1,acodec:m4a");
                args.add("-f"); args.add("bv*[height<=1080]+ba/b[height<=1080]/bv*+ba/b");
            }
        }
        return args;
    }

    /** Maps yt-dlp error messages to user-friendly text (ported from Clipmint). */
    public static String friendlyError(String raw) {
        String msg = raw == null ? "" : raw.trim();
        if (msg.isEmpty()) return "The download failed.";
        if (msg.matches("(?is).*(confirm you.?re not a bot|Sign in to confirm).*")) {
            return "YouTube asked to confirm you're not a bot (this happens on some networks and VPNs). Try again later or from another network, or download the video and upload the file instead.";
        }
        if (msg.matches("(?is).*(Private video|members-only|Join this channel|age).*")) {
            return "This video is private, members-only or age-restricted, so it can't be downloaded from a link.";
        }
        if (msg.matches("(?is).*Unsupported URL.*")) {
            return "That link isn't a supported video page.";
        }
        return msg;
    }

    public Map<String, Object> startImport(String url, String quality) {
        if (url == null || !url.trim().matches("(?i)^https?://.+")) {
            throw new IllegalArgumentException("Paste a full link starting with https://");
        }
        String importId = UUID.randomUUID().toString();
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("id", importId);
        state.put("url", url.trim());
        state.put("status", "QUEUED");
        state.put("progress", 0);
        state.put("message", "Queued");
        imports.put(importId, state);
        executor.submit(() -> runImport(importId, url.trim(), quality == null ? "1080" : quality.trim()));
        return state;
    }

    public Map<String, Object> status(String importId) {
        Map<String, Object> s = imports.get(importId);
        return s == null ? null : new LinkedHashMap<>(s);
    }

    private void runImport(String importId, String url, String quality) {
        Map<String, Object> state = imports.get(importId);
        var rc = Arc.container().requestContext();
        rc.activate();
        try {
            update(state, "DOWNLOADING", 1, "Preparing link downloader...");
            cleanupOldDownloads();
            Path ytdlp = ensureYtDlp();
            Path downloadsDir = config.getDownloadsPath();
            Files.createDirectories(downloadsDir);

            List<String> cmd = new ArrayList<>();
            cmd.add(ytdlp.toAbsolutePath().toString());
            cmd.add("--no-playlist");
            cmd.add("--newline");
            cmd.add("--no-mtime");
            cmd.add("--restrict-filenames");
            cmd.add("--windows-filenames");
            cmd.add("--merge-output-format"); cmd.add("mp4");
            cmd.add("--remux-video"); cmd.add("mp4");
            cmd.addAll(formatArgs(quality));
            cmd.add("-o"); cmd.add(downloadsDir.resolve("%(title).70B [%(id)s].%(ext)s").toString());
            cmd.add("--progress-template"); cmd.add("download:CMPROG %(progress._percent_str)s|%(progress._eta_str)s|%(progress._speed_str)s|%(info.format_id)s");
            cmd.add("--print"); cmd.add("after_move:CMFILE %(filepath)s");
            cmd.add("--print"); cmd.add("before_dl:CMINFO %(title).80s|%(height)s|%(duration)s");
            cmd.add(url);

            info("[YtDlpImportService] Starting yt-dlp import " + importId + " quality=" + quality);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String file = null;
            String title = "";
            String errText = "";
            int streams = 0;
            double lastPct = -1;

            try (var reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    if (line.startsWith("CMINFO ")) {
                        String[] parts = line.substring(7).split("\\|", -1);
                        title = parts.length > 0 ? parts[0] : "";
                        String h = parts.length > 1 && !"NA".equals(parts[1]) ? " · " + parts[1] + "p" : "";
                        update(state, "DOWNLOADING", 3, "Downloading \"" + abbreviate(title, 50) + "\"" + h + "...");
                    } else if (line.startsWith("CMFILE ")) {
                        file = line.substring(7).trim();
                    } else if (line.startsWith("CMPROG ")) {
                        String[] parts = line.substring(7).split("\\|", -1);
                        double v;
                        try { v = Double.parseDouble(parts[0].replace("%", "").trim()) / 100.0; }
                        catch (Exception e) { continue; }
                        if (!Double.isFinite(v)) continue;
                        if (v < lastPct - 0.5) streams++;
                        lastPct = v;
                        double overall = streams > 0 ? 0.9 + v * 0.08 : v * 0.9;
                        int pct = (int) Math.round(Math.max(1, Math.min(98, overall * 100)));
                        String eta = parts.length > 1 && !parts[1].isBlank() && !"NA".equals(parts[1].trim()) ? " · ETA " + parts[1].trim() : "";
                        update(state, "DOWNLOADING", pct, "Downloading" + (title.isBlank() ? "" : " \"" + abbreviate(title, 40) + "\"") + " · " + pct + "%" + eta);
                    } else if (line.contains("[Merger]") || line.contains("[VideoRemuxer]") || line.contains("[FixupM3u8]")) {
                        update(state, "DOWNLOADING", 99, "Joining video and audio...");
                    } else if (line.startsWith("ERROR:")) {
                        errText = line.replaceFirst("^ERROR:\\s*(\\[[^\\]]+\\]\\s*[^:]+:\\s*)?", "");
                    } else {
                        info("[YtDlpImportService] " + line);
                    }
                }
            }
            boolean done = p.waitFor(120, TimeUnit.MINUTES);
            if (!done) {
                p.destroyForcibly();
                fail(state, "The download timed out.");
                return;
            }
            if (p.exitValue() != 0 || file == null || !Files.exists(Path.of(file))) {
                String msg = friendlyError(errText);
                error("[YtDlpImportService] Import " + importId + " failed: " + (errText.isEmpty() ? "exit " + p.exitValue() : errText));
                fail(state, msg);
                return;
            }
            update(state, "PROCESSING", 99, "Creating job from downloaded video...");
            VideoJob job = videoService.createJobFromLocalFile(file);
            UUID jobId = job.getId();
            if (jobId == null) {
                fail(state, job.getErrorMessage() == null ? "Could not create job from downloaded file" : job.getErrorMessage());
                return;
            }
            videoService.processVideo(jobId);
            state.put("jobId", jobId.toString());
            state.put("title", title);
            state.put("file", file);
            state.put("status", "COMPLETED");
            state.put("progress", 100);
            state.put("message", "Download complete. Video job created.");
            info("[YtDlpImportService] Import " + importId + " complete -> job " + jobId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(state, "Download cancelled.");
        } catch (Exception e) {
            error("[YtDlpImportService] Import " + importId + " failed: " + e.getMessage(), e);
            fail(state, e.getMessage() == null ? "The download failed." : e.getMessage());
        } finally {
            try { rc.terminate(); } catch (Exception termErr) {
                warn("[YtDlpImportService] Request context terminate failed: " + termErr.getMessage());
            }
        }
    }

    private void fail(Map<String, Object> state, String msg) {
        state.put("status", "FAILED");
        state.put("message", msg);
        state.put("error", msg);
    }

    private static void update(Map<String, Object> state, String status, int progress, String message) {
        if (state == null) return;
        state.put("status", status);
        state.put("progress", progress);
        state.put("message", message);
    }

    public Path ensureYtDlp() throws IOException, InterruptedException {
        Path tools = config.getToolsPath();
        Files.createDirectories(tools);
        String asset = ytdlpAsset();
        Path target = tools.resolve(asset);
        String exeName = System.getProperty("os.name", "").toLowerCase().contains("win") ? "yt-dlp.exe" : "yt-dlp";
        Path canonical = tools.resolve(exeName);
        if (!Files.exists(canonical)) {
            if (Files.exists(target)) {
                Files.move(target, canonical, StandardCopyOption.REPLACE_EXISTING);
            } else {
                String url = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/" + asset;
                info("[YtDlpImportService] Downloading yt-dlp from " + url);
                Path tmp = canonical.resolveSibling(canonical.getFileName() + ".part");
                download(url, tmp, null);
                Files.move(tmp, canonical, StandardCopyOption.REPLACE_EXISTING);
                if (!isWindows()) setExecutable(canonical);
                info("[YtDlpImportService] yt-dlp installed at " + canonical);
            }
        }
        maybeUpdate(canonical, tools);
        return canonical;
    }

    private void maybeUpdate(Path ytdlp, Path tools) {
        Path stamp = tools.resolve("last-update");
        try {
            long last = 0;
            if (Files.exists(stamp)) {
                try { last = Long.parseLong(Files.readString(stamp).trim()); } catch (NumberFormatException ignored) { last = 0; }
            }
            if (System.currentTimeMillis() - last < 24L * 3600 * 1000) return;
            info("[YtDlpImportService] Checking yt-dlp is up to date...");
            ProcessBuilder pb = new ProcessBuilder(ytdlp.toAbsolutePath().toString(), "-U");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) info("[YtDlpImportService] yt-dlp -U: " + line);
            }
            boolean done = p.waitFor(60, TimeUnit.SECONDS);
            if (!done) p.destroyForcibly();
            Files.writeString(stamp, String.valueOf(System.currentTimeMillis()));
        } catch (Exception e) {
            warn("[YtDlpImportService] yt-dlp update check skipped: " + e.getMessage());
        }
    }

    private void cleanupOldDownloads() {
        try {
            Path dir = config.getDownloadsPath();
            if (!Files.exists(dir)) return;
            Instant cutoff = Instant.now().minus(Duration.ofDays(3));
            try (Stream<Path> stream = Files.list(dir)) {
                for (Path p : stream.toList()) {
                    try {
                        if (Files.getLastModifiedTime(p).toInstant().isBefore(cutoff)) {
                            Files.deleteIfExists(p);
                            info("[YtDlpImportService] Removed old download " + p.getFileName());
                        }
                    } catch (IOException e) {
                        warn("[YtDlpImportService] Could not remove old download " + p.getFileName() + ": " + e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            warn("[YtDlpImportService] Download cleanup failed: " + e.getMessage());
        }
    }

    private void download(String url, Path dest, java.util.function.DoubleConsumer onProgress) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofMinutes(5))
            .GET()
            .build();
        HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() != 200) {
            try (InputStream ignored = resp.body()) {
                throw new IOException("Download failed (" + resp.statusCode() + ") for " + url);
            }
        }
        long total = resp.headers().firstValueAsLong("Content-Length").orElse(0);
        long got = 0;
        try (InputStream in = resp.body(); OutputStream out = Files.newOutputStream(dest)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) {
                out.write(buf, 0, r);
                got += r;
                if (onProgress != null && total > 0) onProgress.accept((double) got / total);
            }
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static void setExecutable(Path p) {
        if (!p.toFile().setExecutable(true, true)) {
            warn("[YtDlpImportService] Could not mark " + p + " executable");
        }
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
