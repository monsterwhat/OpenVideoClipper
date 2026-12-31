package com.openvideoclipper.service.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openvideoclipper.utils.LogUtil;
import jakarta.enterprise.context.ApplicationScoped;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

/**
 * Renders color emoji PNGs with Pillow + the OS color emoji font for native
 * FFmpeg overlay compositing. Degrades gracefully (empty result + warning) so
 * AssSubtitleBuilder falls back to ASS glyphs when Pillow/fonts are missing.
 */
@ApplicationScoped
public class EmojiRenderService {

    public record RenderedEmoji(Path png, Path framePattern, int frameCount, int fps,
                                int width, int height,
                                double start, double end, int centerX, int centerY) {
        public boolean animated() {
            return framePattern != null && frameCount > 1 && fps > 0;
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();

    public List<RenderedEmoji> render(List<AssSubtitleBuilder.EmojiCue> cues, Path workDir) {
        if (cues == null || cues.isEmpty() || workDir == null) return List.of();
        Path script = resolveScript();
        if (script == null) {
            LogUtil.warn("[EmojiRenderService] scripts/render_emoji.py not found; using ASS emoji fallback");
            return List.of();
        }
        try {
            Files.createDirectories(workDir);
            List<Map<String, Object>> items = new ArrayList<>();
            for (int i = 0; i < cues.size(); i++) {
                AssSubtitleBuilder.EmojiCue cue = cues.get(i);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("emoji", cue.emoji());
                item.put("size", cue.fontSize());
                item.put("out", workDir.resolve("emoji-" + i + ".png").toAbsolutePath().toString());
                item.put("animate", true);
                item.put("duration", Math.max(0.1, cue.end() - cue.start()));
                item.put("fps", 15);
                item.put("maxAnim", 2.5);
                item.put("framesPrefix", workDir.resolve("emoji-" + i + "-").toAbsolutePath().toString());
                items.add(item);
            }
            Path plan = workDir.resolve("emoji-plan.json").toAbsolutePath();
            mapper.writeValue(plan.toFile(), Map.of("items", items));
            Process p = null;
            try {
                ProcessBuilder pb = new ProcessBuilder(findPython(), script.toString(), plan.toString());
                pb.redirectErrorStream(true);
                p = pb.start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) out.append(line).append('\n');
                }
                boolean done = p.waitFor(90, TimeUnit.SECONDS);
                if (!done) {
                    p.destroyForcibly();
                    LogUtil.warn("[EmojiRenderService] emoji render timed out; using ASS emoji fallback");
                    return List.of();
                }
                if (p.exitValue() != 0) {
                    LogUtil.warn("[EmojiRenderService] emoji render unavailable/skipped: "
                        + abbreviate(out.toString()));
                    return List.of();
                }
                JsonNode complete = lastJson(out.toString());
                if (complete == null || !"complete".equals(complete.path("type").asText())) {
                    LogUtil.warn("[EmojiRenderService] No emoji render result: " + abbreviate(out.toString()));
                    return List.of();
                }
                Map<Integer, JsonNode> byIndex = new LinkedHashMap<>();
                for (JsonNode item : complete.path("items")) {
                    byIndex.put(item.path("index").asInt(-1), item);
                }
                List<RenderedEmoji> result = new ArrayList<>();
                for (int i = 0; i < cues.size(); i++) {
                    AssSubtitleBuilder.EmojiCue cue = cues.get(i);
                    JsonNode node = byIndex.get(i);
                    if (node == null) {
                        LogUtil.warn("[EmojiRenderService] Missing rendered emoji #" + i + "; using ASS fallback");
                        return List.of();
                    }
                    Path png = workDir.resolve("emoji-" + i + ".png").toAbsolutePath();
                    if (!Files.exists(png)) {
                        LogUtil.warn("[EmojiRenderService] Emoji PNG missing: " + png + "; using ASS fallback");
                        return List.of();
                    }
                    int frameCount = node.path("frameCount").asInt(0);
                    int fps = node.path("fps").asInt(0);
                    Path framePattern = null;
                    if (frameCount > 1 && fps > 0) {
                        Path candidate = workDir.resolve("emoji-" + i + "-%03d.png").toAbsolutePath();
                        if (Files.exists(frameFile(candidate, 0))
                                && Files.exists(frameFile(candidate, frameCount - 1))) {
                            framePattern = candidate;
                        } else {
                            LogUtil.warn("[EmojiRenderService] Animated frames incomplete for emoji #" + i
                                + "; using static PNG");
                        }
                    }
                    int w = node.path("width").asInt(0);
                    int h = node.path("height").asInt(0);
                    if (framePattern == null) {
                        int sw = node.path("staticWidth").asInt(0);
                        int sh = node.path("staticHeight").asInt(0);
                        if (sw > 0 && sh > 0) { w = sw; h = sh; }
                    }
                    if (w <= 0 || h <= 0) {
                        BufferedImage img = ImageIO.read(png.toFile());
                        if (img == null) {
                            LogUtil.warn("[EmojiRenderService] Could not read emoji PNG dimensions: " + png);
                            return List.of();
                        }
                        w = img.getWidth();
                        h = img.getHeight();
                    }
                    result.add(new RenderedEmoji(png, framePattern,
                        framePattern == null ? 0 : frameCount, framePattern == null ? 0 : fps,
                        w, h, cue.start(), cue.end(), cue.centerX(), cue.centerY()));
                }
                long animatedCount = result.stream().filter(RenderedEmoji::animated).count();
                LogUtil.info("[EmojiRenderService] Rendered " + result.size() + " color emoji overlay(s)"
                    + (animatedCount > 0 ? " (" + animatedCount + " animated)" : ""));
                return result;
            } finally {
                if (p != null && p.isAlive()) p.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LogUtil.warn("[EmojiRenderService] Emoji render interrupted; using ASS fallback");
            return List.of();
        } catch (Exception e) {
            LogUtil.error("[EmojiRenderService] Emoji render failed: " + e.getMessage(), e);
            return List.of();
        }
    }

    private static Path frameFile(Path pattern, int index) {
        return Path.of(String.format(pattern.toString(), index));
    }

    private static JsonNode lastJson(String output) {
        String[] lines = output.split("\\r?\\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (line.startsWith("{")) {
                try {
                    return new ObjectMapper().readTree(line);
                } catch (Exception e) {
                    LogUtil.warn("[EmojiRenderService] Ignoring malformed emoji script JSON: " + e.getMessage());
                }
            }
        }
        return null;
    }

    private static String abbreviate(String s) {
        String t = s == null ? "" : s.replace('\n', ' ').trim();
        return t.length() > 300 ? t.substring(0, 300) + "..." : t;
    }

    private Path resolveScript() {
        String userDir = System.getProperty("user.dir", ".");
        Path p = Path.of(userDir, "scripts", "render_emoji.py");
        if (p.toFile().exists()) return p;
        Path parent = Path.of(userDir, "..", "scripts", "render_emoji.py");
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
                LogUtil.info("[EmojiRenderService] Python probe failed for " + cmd + ": " + e.getMessage());
            }
        }
        return "python";
    }
}
