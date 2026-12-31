package com.openvideoclipper.service.studio;

import com.openvideoclipper.utils.LogUtil;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

/**
 * Runtime libass font-size self-calibration. Renders a single sample ASS sheet
 * with libass via FFmpeg (one row per bundled TTF), measures the rendered ink
 * bounds in Java, and compares them against AWT glyph bounds for the same TTF.
 * The derived per-family scale factors replace the Windows/DirectWrite
 * measured constants on Linux/macOS (or any host) and are cached per OS.
 */
public final class FontCalibrator {

    public static final String SAMPLE_TEXT = "WELCOME";
    public static final int SAMPLE_SIZE = 200;
    public static final int CELL_W = 1600;
    public static final int CELL_H = 360;
    private static final double MIN_SCALE = 0.30;
    private static final double MAX_SCALE = 1.20;

    private FontCalibrator() {}

    /** Derives the libass/AWT scale factor from measured pixel and AWT bounds. */
    public static double deriveScale(double renderedW, double renderedH,
                                     double awtW, double awtH, double fallback) {
        if (renderedW <= 0 || renderedH <= 0 || awtW <= 0 || awtH <= 0) return fallback;
        double rw = renderedW / awtW;
        double rh = renderedH / awtH;
        double avg = (rw + rh) / 2.0;
        if (!Double.isFinite(avg) || avg <= 0) return fallback;
        avg = Math.max(MIN_SCALE, Math.min(MAX_SCALE, avg));
        return Math.round(avg * 10000.0) / 10000.0;
    }

    /** Ink bounding box [minX, minY, maxX, maxY] within row bounds; null when blank. */
    public static int[] inkBounds(BufferedImage img, int y0, int y1, int threshold) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = -1, maxY = -1;
        int top = Math.max(0, y0), bottom = Math.min(img.getHeight() - 1, y1);
        for (int y = top; y <= bottom; y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
                if (r + g + b > threshold) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < 0) return null;
        return new int[]{minX, minY, maxX, maxY};
    }

    public static Path defaultCachePath() {
        String os = System.getProperty("os.name", "unknown").toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (os.isEmpty()) os = "unknown";
        return Path.of(System.getProperty("user.home", "."), ".ovc", "font-calibration-" + os + ".properties");
    }

    public static Map<String, Double> calibrate(Map<String, Path> fontFiles, Path fontsDir,
                                                Path workDir, Path cacheFile) {
        Map<String, Double> scales = new LinkedHashMap<>(AssSubtitleBuilder.defaultFontScales());
        Path cache = cacheFile != null ? cacheFile : defaultCachePath();
        Map<String, Double> cached = loadCache(cache);
        scales.putAll(cached);
        if (fontFiles == null || fontFiles.isEmpty() || workDir == null || fontsDir == null
                || !Files.isDirectory(fontsDir)) {
            return scales;
        }
        List<String> todo = new ArrayList<>();
        for (Map.Entry<String, Path> e : fontFiles.entrySet()) {
            if (cached.containsKey(e.getKey())) continue;
            if (e.getValue() == null || !Files.exists(e.getValue())) continue;
            if (NativeFonts.awtFont(e.getKey()) == null) continue;
            todo.add(e.getKey());
        }
        if (todo.isEmpty()) return scales;
        try {
            Map<String, Double> measured = measureWithLibass(fontFiles, fontsDir, workDir, todo);
            if (!measured.isEmpty()) {
                scales.putAll(measured);
                saveCache(cache, scales);
                LogUtil.info("[FontCalibrator] Calibrated " + measured.size() + " font(s) on "
                    + System.getProperty("os.name", "unknown") + ": " + measured);
            }
        } catch (Exception e) {
            LogUtil.warn("[FontCalibrator] Libass font calibration failed; keeping measured defaults: "
                + e.getMessage());
        }
        return scales;
    }

    private static Map<String, Double> measureWithLibass(Map<String, Path> fontFiles, Path fontsDir,
                                                         Path workDir, List<String> families) throws Exception {
        Path ass = workDir.resolve("font-calib.ass");
        Path png = workDir.resolve("font-calib.png");
        StringBuilder sb = new StringBuilder();
        sb.append("[Script Info]\nScriptType: v4.00+\n");
        int playW = CELL_W;
        int playH = Math.max(1, families.size()) * CELL_H;
        sb.append("PlayResX: ").append(playW).append("\n");
        sb.append("PlayResY: ").append(playH).append("\n");
        sb.append("WrapStyle: 2\nScaledBorderAndShadow: yes\n\n");
        sb.append("[V4+ Styles]\n");
        sb.append("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, ")
          .append("Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, ")
          .append("Alignment, MarginL, MarginR, MarginV, Encoding\n");
        for (int i = 0; i < families.size(); i++) {
            sb.append("Style: CAL").append(i).append(",").append(families.get(i)).append(",")
              .append(SAMPLE_SIZE).append(",&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,")
              .append("0,0,0,0,100,100,0,0,1,0,0,5,0,0,0,1\n");
        }
        sb.append("\n[Events]\n");
        sb.append("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n");
        for (int i = 0; i < families.size(); i++) {
            int cy = i * CELL_H + CELL_H / 2;
            sb.append("Dialogue: 0,0:00:00.00,0:00:01.00,CAL").append(i)
              .append(",,0,0,0,,{\\an5\\pos(").append(playW / 2).append(",").append(cy)
              .append(")\\bord0\\shad0}").append(SAMPLE_TEXT).append("\n");
        }
        Files.writeString(ass, sb.toString(), StandardCharsets.UTF_8);
        String fontsArg;
        try {
            Path rel = workDir.relativize(fontsDir);
            fontsArg = rel.toString().replace('\\', '/');
        } catch (Exception e) {
            fontsArg = fontsDir.toAbsolutePath().toString().replace('\\', '/');
        }
        String filter = "ass=" + ass.getFileName() + ":fontsdir='" + fontsArg.replace("'", "\\'") + "'";
        List<String> cmd = List.of("ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
            "-f", "lavfi", "-i", "color=c=black:s=" + playW + "x" + playH + ":d=0.04",
            "-vf", filter, "-frames:v", "1", png.getFileName().toString());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        StringBuilder out = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (out.length() < 4000) out.append(line).append('\n');
            }
        }
        boolean done = p.waitFor(30, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
            throw new IllegalStateException("ffmpeg libass calibration timed out");
        }
        if (p.exitValue() != 0 || !Files.exists(png)) {
            throw new IllegalStateException("ffmpeg libass sample failed: "
                + out.toString().replace('\n', ' ').trim());
        }
        BufferedImage img = ImageIO.read(png.toFile());
        if (img == null) throw new IllegalStateException("could not read calibration PNG");
        Map<String, Double> result = new LinkedHashMap<>();
        FontRenderContext frc = new FontRenderContext(null, true, true);
        for (int i = 0; i < families.size(); i++) {
            String family = families.get(i);
            int y0 = i * CELL_H;
            int y1 = y0 + CELL_H - 1;
            int[] b = inkBounds(img, y0, y1, 60);
            if (b == null) {
                LogUtil.warn("[FontCalibrator] No ink rendered for " + family + "; keeping default scale");
                continue;
            }
            double rw = b[2] - b[0] + 1;
            double rh = b[3] - b[1] + 1;
            Font awt = loadFontFile(fontFiles.get(family));
            double aw, ah;
            if (awt != null) {
                Font sized = awt.deriveFont((float) SAMPLE_SIZE);
                TextLayout tl = new TextLayout(SAMPLE_TEXT, sized, frc);
                Rectangle2D bounds = tl.getPixelBounds(frc, 0, 0);
                aw = bounds.getWidth();
                ah = bounds.getHeight();
            } else {
                aw = 0;
                ah = 0;
            }
            double fallback = AssSubtitleBuilder.defaultFontScales()
                .getOrDefault(family, 0.70);
            double scale = deriveScale(rw, rh, aw, ah, fallback);
            result.put(family, scale);
            LogUtil.info("[FontCalibrator] " + family + ": rendered " + (int) rw + "x" + (int) rh
                + " / awt " + Math.round(aw) + "x" + Math.round(ah) + " -> scale " + scale);
        }
        return result;
    }

    private static Font loadFontFile(Path file) {
        if (file == null || !Files.exists(file)) return null;
        try {
            return Font.createFont(Font.TRUETYPE_FONT, file.toFile());
        } catch (Exception e) {
            LogUtil.warn("[FontCalibrator] Could not load TTF " + file + ": " + e.getMessage());
            return null;
        }
    }

    private static Map<String, Double> loadCache(Path cache) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (cache == null || !Files.exists(cache)) return out;
        Properties props = new Properties();
        try (var in = Files.newInputStream(cache)) {
            props.load(in);
            for (String name : props.stringPropertyNames()) {
                if (!name.startsWith("scale.")) continue;
                try {
                    double v = Double.parseDouble(props.getProperty(name).trim());
                    if (v >= MIN_SCALE && v <= MAX_SCALE) {
                        out.put(name.substring("scale.".length()), v);
                    }
                } catch (NumberFormatException e) {
                    LogUtil.warn("[FontCalibrator] Ignoring invalid cached scale " + name + "=" + props.getProperty(name));
                }
            }
        } catch (Exception e) {
            LogUtil.warn("[FontCalibrator] Ignoring unreadable font calibration cache " + cache + ": " + e.getMessage());
        }
        return out;
    }

    private static void saveCache(Path cache, Map<String, Double> scales) {
        if (cache == null) return;
        try {
            Path parent = cache.getParent();
            if (parent != null) Files.createDirectories(parent);
            Properties props = new Properties();
            props.setProperty("schema", "1");
            props.setProperty("os", System.getProperty("os.name", "unknown"));
            props.setProperty("os.version", System.getProperty("os.version", ""));
            for (Map.Entry<String, Double> e : scales.entrySet()) {
                props.setProperty("scale." + e.getKey(), String.valueOf(e.getValue()));
            }
            try (var out = Files.newOutputStream(cache)) {
                props.store(out, "OVC libass font calibration");
            }
        } catch (Exception e) {
            LogUtil.warn("[FontCalibrator] Could not save calibration cache " + cache + ": " + e.getMessage());
        }
    }
}
