package com.openvideoclipper.service.studio;

import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.warn;

import jakarta.enterprise.context.ApplicationScoped;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects available FFmpeg hardware H.264 encoders at runtime and probes each
 * with a tiny test encode (drivers/containers can list encoders that fail).
 * Processes are executed here; pure selection/args logic lives in
 * {@link HwAccelProvider} so it is unit-testable on any OS.
 */
@ApplicationScoped
public class HwAccelService {

    private static final Pattern ENCODER_LINE = Pattern.compile(
        "\\b(h264_nvenc|h264_qsv|h264_amf|h264_videotoolbox|h264_vaapi)\\b");

    private final Map<HwAccelProvider, Boolean> probeCache = new ConcurrentHashMap<>();
    private volatile List<HwAccelProvider> listedCache = null;

    public record Status(String configured, String osName,
                         List<HwAccelProvider> listed, List<HwAccelProvider> working,
                         List<HwAccelProvider> chain, HwAccelProvider active,
                         List<String> notes) {
        public String summary() {
            String activeText = active == HwAccelProvider.NONE
                ? "Software (libx264)"
                : active.label() + " (" + active.encoder() + ")";
            List<String> labels = new ArrayList<>();
            for (HwAccelProvider p : chain) labels.add(p == HwAccelProvider.NONE ? "libx264" : p.configValue());
            return "Requested " + configured + " -> active " + activeText
                + " · fallback: " + String.join(" -> ", labels);
        }

        public String detectedText() {
            if (listed == null || listed.isEmpty()) {
                return "No hardware H.264 encoders listed by FFmpeg";
            }
            List<String> enc = new ArrayList<>();
            for (HwAccelProvider p : listed) enc.add(p.encoder());
            return String.join(", ", enc);
        }

        public String workingText() {
            if (working == null || working.isEmpty()) {
                return "none (all probes failed or no GPU/driver; libx264 will be used)";
            }
            List<String> labels = new ArrayList<>();
            for (HwAccelProvider p : working) labels.add(p.label() + " / " + p.encoder());
            return String.join(", ", labels);
        }
    }

    public String osName() {
        return System.getProperty("os.name", "");
    }

    public String vaapiDevice() {
        String env = System.getenv("OVC_VAAPI_DEVICE");
        return env != null && !env.isBlank() ? env.trim() : HwAccelProvider.VAAPI_DEFAULT_DEVICE;
    }

    /** Hardware H.264 encoders listed by `ffmpeg -hide_banner -encoders` (cached). */
    public List<HwAccelProvider> listedEncoders() {
        List<HwAccelProvider> cached = listedCache;
        if (cached != null) return cached;
        synchronized (this) {
            if (listedCache != null) return listedCache;
            listedCache = loadListedEncoders();
            return listedCache;
        }
    }

    private List<HwAccelProvider> loadListedEncoders() {
        List<HwAccelProvider> found = new ArrayList<>();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("ffmpeg", "-hide_banner", "-encoders");
            pb.redirectErrorStream(true);
            p = pb.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (out.length() < 200_000) out.append(line).append('\n');
                }
            }
            boolean done = p.waitFor(15, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                warn("[HwAccelService] ffmpeg -encoders timed out; assuming no hardware encoders");
                return List.of();
            }
            String text = out.toString();
            boolean hasNvenc = false, hasQsv = false, hasAmf = false, hasVt = false, hasVaapi = false;
            Matcher m = ENCODER_LINE.matcher(text);
            while (m.find()) {
                switch (m.group(1)) {
                    case "h264_nvenc" -> hasNvenc = true;
                    case "h264_qsv" -> hasQsv = true;
                    case "h264_amf" -> hasAmf = true;
                    case "h264_videotoolbox" -> hasVt = true;
                    case "h264_vaapi" -> hasVaapi = true;
                    default -> { }
                }
            }
            if (hasNvenc) found.add(HwAccelProvider.NVENC);
            if (hasQsv) found.add(HwAccelProvider.QSV);
            if (hasAmf) found.add(HwAccelProvider.AMF);
            if (hasVt) found.add(HwAccelProvider.VIDEOTOOLBOX);
            if (hasVaapi) found.add(HwAccelProvider.VAAPI);
            info("[HwAccelService] FFmpeg lists hardware encoders: "
                + (found.isEmpty() ? "none" : String.join(", ", found.stream().map(HwAccelProvider::encoder).toList())));
            return List.copyOf(found);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (p != null && p.isAlive()) p.destroyForcibly();
            warn("[HwAccelService] ffmpeg -encoders interrupted");
            return List.of();
        } catch (Exception e) {
            warn("[HwAccelService] Could not list FFmpeg encoders: " + e.getMessage());
            if (p != null && p.isAlive()) p.destroyForcibly();
            return List.of();
        }
    }

    /** Probes one encoder with a tiny 4-frame encode; results cached per process. */
    public boolean probe(HwAccelProvider provider) {
        if (provider == null || provider == HwAccelProvider.NONE) return true;
        Boolean cached = probeCache.get(provider);
        if (cached != null) return cached;
        boolean ok = runProbe(provider);
        probeCache.put(provider, ok);
        if (ok) {
            info("[HwAccelService] Probe OK: " + provider.encoder() + " (" + provider.label() + ")");
        } else {
            warn("[HwAccelService] Probe failed: " + provider.encoder()
                + " (" + provider.label() + ") is unavailable; treating as unsupported");
        }
        return ok;
    }

    private boolean runProbe(HwAccelProvider provider) {
        Process p = null;
        try {
            List<String> cmd = HwAccelProvider.probeCommand(provider, "ffmpeg", vaapiDevice());
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (out.length() < 4000) out.append(line).append('\n');
                }
            }
            boolean done = p.waitFor(20, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                info("[HwAccelService] Probe timed out for " + provider.encoder());
                return false;
            }
            if (p.exitValue() != 0) {
                info("[HwAccelService] Probe output for " + provider.encoder() + ": " + abbreviate(out.toString(), 240));
                return false;
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (p != null && p.isAlive()) p.destroyForcibly();
            warn("[HwAccelService] Probe interrupted for " + provider.encoder());
            return false;
        } catch (Exception e) {
            warn("[HwAccelService] Probe could not start for " + provider.encoder() + ": " + e.getMessage());
            if (p != null && p.isAlive()) p.destroyForcibly();
            return false;
        }
    }

    /** Resolves selection and logs selection/fallback notes (used by render execution). */
    public HwAccelProvider.Selection select(String requestedMode) {
        if (requestedMode != null && !requestedMode.isBlank() && !HwAccelProvider.isValidMode(requestedMode)) {
            warn("[HwAccelService] Invalid ovc.render.hw-accel value '" + requestedMode + "'; using auto");
        }
        HwAccelProvider.Selection sel = HwAccelProvider.select(requestedMode, osName(), this::probe);
        for (String note : sel.notes()) {
            String lower = note.toLowerCase(Locale.ROOT);
            if (lower.contains("failed") || lower.contains("not supported") || lower.contains("unknown")
                    || lower.contains("no working")) {
                warn("[HwAccelService] " + note);
            } else {
                info("[HwAccelService] " + note);
            }
        }
        return sel;
    }

    /** Current status for Setup/Settings UI and the status API (does not spam selection logs). */
    public Status status(String requestedMode) {
        List<HwAccelProvider> listed = listedEncoders();
        String mode = HwAccelProvider.normalizeMode(requestedMode);
        HwAccelProvider.Selection sel = HwAccelProvider.select(requestedMode, osName(), this::probe);
        return new Status(mode, osName(), listed, sel.working(), sel.chain(), sel.active(), sel.notes());
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > max ? t.substring(0, max) + "..." : t;
    }
}
