package com.openvideoclipper.service;

import static com.openvideoclipper.utils.LogUtil.error;
import com.openvideoclipper.config.OvcConfig;
import com.openvideoclipper.entity.*;
import com.openvideoclipper.processing.JobExecutionManager;
import com.openvideoclipper.repository.ClipRepository;
import com.openvideoclipper.repository.VideoJobRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@ApplicationScoped
public class VideoClippingService {

    @Inject
    OvcConfig config;

    @Inject
    VideoJobRepository jobRepo;

    @Inject
    ClipRepository clipRepo;

    @Inject
    JobExecutionManager executionManager;

    private void trackProcess(UUID jobId, Process p) {
        if (jobId != null && p != null) {
            executionManager.trackProcess(jobId, p);
        }
    }

    @Transactional
    public void generateClips(UUID jobId) {
        VideoJob job = jobRepo.findById(jobId);
        if (job == null) throw new IllegalArgumentException("Job not found: " + jobId);

        job.setStatus(JobStatus.CLIPPING);
        jobRepo.persist(job);

        try {
            Path inputVideo = Path.of(job.getFilePath());
            int clipIndex = 0;

            for (ClipSuggestion suggestion : job.getSuggestions()) {
                if (!Boolean.TRUE.equals(suggestion.getIsSelected())) continue;

                String clipName = String.format("clip_%02d.mp4", clipIndex++);
                Path outputPath = config.getProjectClipsPath(jobId).resolve(clipName);

                runFfmpeg(jobId, inputVideo, outputPath,
                    suggestion.getStartTimeSeconds(),
                    suggestion.getEndTimeSeconds());

                Clip clip = new Clip();
                clip.setJob(job);
                clip.setSuggestion(suggestion);
                clip.setFilePath(outputPath.toAbsolutePath().toString());
                clip.setFileSize(Files.size(outputPath));
                clipRepo.persist(clip);
            }

            job.setStatus(JobStatus.COMPLETED);
        } catch (Exception e) {
            job.setStatus(JobStatus.FAILED);
            job.setErrorMessage("Clipping failed: " + e.getMessage());
        }
        jobRepo.persist(job);
    }

    private static final Pattern TIME_PATTERN = Pattern.compile("time=(\\d+):(\\d+):(\\d+)\\.(\\d+)");

    public Path extractAudio(UUID jobId, Path videoPath, Path destDir) {
        return extractAudio(jobId, videoPath, destDir, 0, null);
    }

    public Path extractAudio(UUID jobId, Path videoPath, Path destDir, double durationSeconds, Consumer<Integer> progressCallback) {
        Process p = null;
        try {
            String audioName = "audio.wav";
            Path outputPath = destDir.resolve(audioName);

            if (outputPath.toFile().exists()) {
                if (progressCallback != null) progressCallback.accept(100);
                return outputPath;
            }

            List<String> cmd = List.of(
                findFfmpeg(), "-i", videoPath.toAbsolutePath().toString(),
                "-vn", "-acodec", "pcm_s16le", "-ar", "16000", "-ac", "1",
                "-y", outputPath.toAbsolutePath().toString()
            );

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            trackProcess(jobId, p);

            StringBuilder log = new StringBuilder();
            try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    log.append(line).append("\n");
                    if (progressCallback != null && durationSeconds > 0) {
                        Matcher m = TIME_PATTERN.matcher(line);
                        if (m.find()) {
                            double elapsed = Integer.parseInt(m.group(1)) * 3600
                                           + Integer.parseInt(m.group(2)) * 60
                                           + Integer.parseInt(m.group(3))
                                           + Integer.parseInt(m.group(4)) / 100.0;
                            int pct = Math.min(99, (int) (elapsed / durationSeconds * 100));
                            progressCallback.accept(pct);
                        }
                    }
                }
            }

            boolean done = p.waitFor(5, TimeUnit.MINUTES);
            if (!done || p.exitValue() != 0) {
                p.destroyForcibly();
                throw new IOException("FFmpeg audio extraction failed:\n" + log);
            }

            if (progressCallback != null) progressCallback.accept(100);
            return outputPath;
        } catch (IOException | InterruptedException e) {
            if (p != null && p.isAlive()) p.destroyForcibly();
            throw new RuntimeException("Failed to extract audio", e);
        }
    }

    /**
     * Probes width, height, fps and duration via ffprobe. Returns sensible
     * defaults when the probe fails (caller logs the reason).
     */
    public java.util.Map<String, Object> probeMediaInfo(Path videoPath) {
        java.util.Map<String, Object> info = new java.util.LinkedHashMap<>();
        double duration = 0;
        int width = 0;
        int height = 0;
        double fps = 0;
        try {
            List<String> cmd = List.of(
                findFfprobe(), "-v", "error",
                "-select_streams", "v:0",
                "-show_entries", "stream=width,height,r_frame_rate:format=duration",
                "-of", "json",
                videoPath.toAbsolutePath().toString()
            );
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            StringBuilder output = new StringBuilder();
            try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append("\n");
                }
            }
            boolean done = p.waitFor(30, TimeUnit.SECONDS);
            if (done && p.exitValue() == 0) {
                var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                var root = mapper.readTree(output.toString());
                var streams = root.get("streams");
                if (streams != null && streams.isArray() && !streams.isEmpty()) {
                    var s = streams.get(0);
                    width = s.path("width").asInt(0);
                    height = s.path("height").asInt(0);
                    String rate = s.path("r_frame_rate").asText("");
                    if (rate.contains("/")) {
                        String[] parts = rate.split("/");
                        try {
                            double num = Double.parseDouble(parts[0]);
                            double den = Double.parseDouble(parts[1]);
                            if (den > 0) fps = num / den;
                        } catch (NumberFormatException nfe) {
                            error("[VideoClippingService] Could not parse frame rate '" + rate + "': " + nfe.getMessage());
                        }
                    }
                }
                var format = root.get("format");
                if (format != null) {
                    duration = format.path("duration").asDouble(0);
                }
            } else {
                error("[VideoClippingService] ffprobe media info failed for " + videoPath
                    + (done ? " (exit " + p.exitValue() + ")" : " (timeout)"));
            }
        } catch (Exception e) {
            error("[VideoClippingService] Failed to probe media info for " + videoPath + ": " + e.getMessage(), e);
        }
        if (duration <= 0) duration = getVideoDuration(videoPath);
        if (width <= 0 || height <= 0) {
            width = 1280;
            height = 720;
        }
        if (fps <= 0) fps = 30.0;
        info.put("width", width);
        info.put("height", height);
        info.put("fps", Math.round(fps * 100.0) / 100.0);
        info.put("duration", duration);
        return info;
    }

    public double getVideoDuration(Path videoPath) {
        try {
            List<String> cmd = List.of(
                findFfprobe(), "-v", "error",
                "-show_entries", "format=duration",
                "-of", "default=nw=1:nk=1",
                videoPath.toAbsolutePath().toString()
            );
            ProcessBuilder pb = new ProcessBuilder(cmd);
            Process p = pb.start();

            StringBuilder output = new StringBuilder();
            try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append("\n");
                }
            }

            boolean done = p.waitFor(30, TimeUnit.SECONDS);
            if (done && p.exitValue() == 0) {
                String value = output.toString().trim();
                if (!value.isEmpty()) {
                    return Double.parseDouble(value);
                }
            }
        } catch (Exception e) {
            error("[VideoClippingService] ffprobe duration probe failed, falling back to ffmpeg: " + e.getMessage());
        }
        return getVideoDurationFallback(videoPath);
    }

    private double getVideoDurationFallback(Path videoPath) {
        try {
            List<String> cmd = List.of(
                findFfmpeg(), "-i", videoPath.toAbsolutePath().toString(),
                "-f", "null", "-"
            );
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();

            StringBuilder output = new StringBuilder();
            try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append("\n");
                }
            }

            p.waitFor(30, TimeUnit.SECONDS);

            String log = output.toString();
            int idx = log.indexOf("Duration: ");
            if (idx >= 0) {
                String durStr = log.substring(idx + 10, idx + 21).trim();
                String[] parts = durStr.split(":");
                double hours = Double.parseDouble(parts[0]);
                double mins = Double.parseDouble(parts[1]);
                double secs = Double.parseDouble(parts[2]);
                return hours * 3600 + mins * 60 + secs;
            }
            return 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public record FrameSample(double timestampSeconds, Path imagePath) {}

    public List<FrameSample> extractFrames(UUID jobId, Path videoPath, Path destDir, double intervalSeconds, int maxFrames, Consumer<Integer> progressCallback) {
        if (maxFrames <= 0 || intervalSeconds <= 0) {
            return List.of();
        }

        Process p = null;
        try {
            Files.createDirectories(destDir);
            try (var stream = Files.list(destDir)) {
                for (Path f : stream.filter(f -> f.getFileName().toString().matches("frame_\\d{6}\\.jpg")).toList()) {
                    Files.deleteIfExists(f);
                }
            }

            List<String> cmd = List.of(
                findFfmpeg(), "-i", videoPath.toAbsolutePath().toString(),
                "-vf", "fps=1/" + intervalSeconds,
                "-frames:v", String.valueOf(maxFrames),
                "-q:v", "2",
                "-y", destDir.resolve("frame_%06d.jpg").toAbsolutePath().toString()
            );

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            trackProcess(jobId, p);

            StringBuilder log = new StringBuilder();
            try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    log.append(line).append("\n");
                    if (progressCallback != null) {
                        Matcher m = TIME_PATTERN.matcher(line);
                        if (m.find()) {
                            double elapsed = Integer.parseInt(m.group(1)) * 3600
                                           + Integer.parseInt(m.group(2)) * 60
                                           + Integer.parseInt(m.group(3))
                                           + Integer.parseInt(m.group(4)) / 100.0;
                            int pct = Math.min(99, (int) (elapsed / (maxFrames * intervalSeconds) * 100));
                            progressCallback.accept(pct);
                        }
                    }
                }
            }

            boolean done = p.waitFor(5, TimeUnit.MINUTES);
            if (!done || p.exitValue() != 0) {
                p.destroyForcibly();
                throw new IOException("FFmpeg frame extraction failed:\n" + log);
            }

            if (progressCallback != null) progressCallback.accept(100);

            try (var stream = Files.list(destDir)) {
                return stream
                    .filter(f -> f.getFileName().toString().matches("frame_\\d{6}\\.jpg"))
                    .map(f -> {
                        String name = f.getFileName().toString();
                        int idx = Integer.parseInt(name.replaceAll("\\D", ""));
                        return new FrameSample((idx - 1) * intervalSeconds, f);
                    })
                    .sorted((a, b) -> Double.compare(a.timestampSeconds(), b.timestampSeconds()))
                    .toList();
            }
        } catch (IOException | InterruptedException e) {
            if (p != null && p.isAlive()) p.destroyForcibly();
            throw new RuntimeException("Failed to extract frames", e);
        }
    }

    private void runFfmpeg(UUID jobId, Path input, Path output, double start, double end) throws IOException, InterruptedException {
        double duration = end - start;

        String clipCodec = config.getClipCodec();
        List<String> cmd;
        if (clipCodec == null || clipCodec.isBlank() || "copy".equalsIgnoreCase(clipCodec)) {
            cmd = List.of(
                findFfmpeg(), "-ss", formatTime(start),
                "-i", input.toAbsolutePath().toString(),
                "-t", formatTime(duration),
                "-c", "copy",
                "-avoid_negative_ts", "make_zero",
                "-y", output.toAbsolutePath().toString()
            );
        } else {
            cmd = List.of(
                findFfmpeg(), "-ss", formatTime(start),
                "-i", input.toAbsolutePath().toString(),
                "-t", formatTime(duration),
                "-c:v", clipCodec, "-c:a", "copy",
                "-avoid_negative_ts", "make_zero",
                "-y", output.toAbsolutePath().toString()
            );
        }

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        trackProcess(jobId, p);

        StringBuilder log = new StringBuilder();
        try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                log.append(line).append("\n");
            }
        }

        boolean done = p.waitFor(5, TimeUnit.MINUTES);
        if (!done || p.exitValue() != 0) {
            if (p.isAlive()) p.destroyForcibly();
            throw new IOException("FFmpeg clipping failed:\n" + log);
        }
    }

    private String formatTime(double seconds) {
        int h = (int) seconds / 3600;
        int m = ((int) seconds % 3600) / 60;
        double s = seconds % 60;
        return String.format("%02d:%02d:%06.3f", h, m, s);
    }

    private String findFfmpeg() {
        return "ffmpeg";
    }

    private String findFfprobe() {
        return "ffprobe";
    }
}
