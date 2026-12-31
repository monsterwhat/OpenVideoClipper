package com.openvideoclipper.service.studio;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Platform-agnostic hardware H.264 encoding providers. Pure logic (candidate
 * order, selection/fallback, encoder/decode args, probe command) so it can be
 * unit-tested on any OS with mocked probes. Process execution lives in
 * {@link HwAccelService}; filters (libass captions, drawtext, xfade, overlay)
 * still run on CPU in all cases.
 */
public enum HwAccelProvider {
    NVENC("nvenc", "NVIDIA NVENC", "h264_nvenc"),
    QSV("qsv", "Intel Quick Sync (QSV)", "h264_qsv"),
    AMF("amf", "AMD AMF", "h264_amf"),
    VIDEOTOOLBOX("videotoolbox", "Apple VideoToolbox", "h264_videotoolbox"),
    VAAPI("vaapi", "VAAPI", "h264_vaapi"),
    NONE("none", "Software (libx264)", "libx264");

    public static final String AUTO = "auto";
    public static final String VAAPI_DEFAULT_DEVICE = "/dev/dri/renderD128";

    private static final Map<String, HwAccelProvider> BY_CONFIG = Map.of(
        "nvenc", NVENC,
        "qsv", QSV,
        "amf", AMF,
        "videotoolbox", VIDEOTOOLBOX,
        "vaapi", VAAPI,
        "none", NONE
    );

    private final String configValue;
    private final String label;
    private final String encoder;

    HwAccelProvider(String configValue, String label, String encoder) {
        this.configValue = configValue;
        this.label = label;
        this.encoder = encoder;
    }

    public String configValue() { return configValue; }
    public String label() { return label; }
    public String encoder() { return encoder; }
    public boolean isHardware() { return this != NONE; }

    /** Probe callback (mocked in unit tests). */
    public interface Probe {
        boolean works(HwAccelProvider provider);
    }

    /** Result of selection: active provider plus runtime fallback chain ending in NONE. */
    public record Selection(String requestedMode, HwAccelProvider active,
                            List<HwAccelProvider> chain, List<HwAccelProvider> working,
                            List<String> notes) {}

    /** One runtime encode attempt: provider + whether optional hardware decode is enabled. */
    public record Attempt(HwAccelProvider provider, boolean useHwDecode) {}

    public static String normalizeMode(String raw) {
        if (raw == null) return AUTO;
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if (v.isEmpty() || AUTO.equals(v)) return AUTO;
        HwAccelProvider p = BY_CONFIG.get(v);
        return p != null ? p.configValue : AUTO;
    }

    public static boolean isValidMode(String raw) {
        if (raw == null) return true;
        String v = raw.trim().toLowerCase(Locale.ROOT);
        return v.isEmpty() || AUTO.equals(v) || BY_CONFIG.containsKey(v);
    }

    /** Returns null for auto/blank/invalid; NONE for "none". */
    public static HwAccelProvider explicitOrNull(String raw) {
        String v = normalizeMode(raw);
        if (AUTO.equals(v)) return null;
        return BY_CONFIG.get(v);
    }

    public static List<HwAccelProvider> platformOrder(String osName) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (os.contains("win")) return List.of(NVENC, QSV, AMF);
        if (os.contains("mac") || os.contains("darwin")) return List.of(VIDEOTOOLBOX);
        if (os.contains("linux")) return List.of(NVENC, QSV, VAAPI);
        return List.of(NVENC, QSV, AMF, VIDEOTOOLBOX, VAAPI);
    }

    public static String platformLabel(String osName) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (os.contains("win")) return "Windows";
        if (os.contains("mac") || os.contains("darwin")) return "macOS";
        if (os.contains("linux")) return "Linux";
        return "this platform";
    }

    /**
     * Resolves the requested mode into a runtime fallback chain ending with NONE.
     * Platform candidates are probed (tiny encode) to confirm drivers actually work.
     * Auto: first working candidate in platform order. Explicit: that provider first
     * when supported and working, otherwise logs a note and falls back to auto.
     */
    public static Selection select(String requestedMode, String osName, Probe probe) {
        List<String> notes = new ArrayList<>();
        boolean invalidInput = requestedMode != null && !requestedMode.isBlank() && !isValidMode(requestedMode);
        String mode = normalizeMode(requestedMode);
        if (invalidInput) {
            notes.add("Unknown render.hw-accel value '" + requestedMode + "'; using auto selection");
        }
        if (NONE.configValue.equals(mode)) {
            return new Selection(mode, NONE, List.of(NONE), List.of(), notes);
        }
        List<HwAccelProvider> candidates = platformOrder(osName);
        HwAccelProvider explicit = explicitOrNull(mode);
        List<HwAccelProvider> working = new ArrayList<>();
        Set<HwAccelProvider> failed = EnumSet.noneOf(HwAccelProvider.class);

        if (explicit != null) {
            if (!candidates.contains(explicit)) {
                notes.add("Requested hardware encoder " + explicit.configValue + " is not supported on "
                    + platformLabel(osName) + "; falling back to auto selection");
            } else if (!probe.works(explicit)) {
                failed.add(explicit);
                notes.add("Requested hardware encoder " + explicit.configValue + " failed probe on "
                    + platformLabel(osName) + "; falling back to auto selection");
            } else {
                working.add(explicit);
                for (HwAccelProvider p : candidates) {
                    if (p == explicit) continue;
                    if (probe.works(p)) working.add(p);
                }
                List<HwAccelProvider> chain = new ArrayList<>(working);
                chain.add(NONE);
                notes.add("Selected hardware encoder " + explicit.configValue
                    + " (working: " + names(working) + "; fallback chain: " + names(chain) + ")");
                return new Selection(mode, explicit, List.copyOf(chain), List.copyOf(working), notes);
            }
        }

        for (HwAccelProvider p : candidates) {
            if (failed.contains(p)) continue;
            if (probe.works(p)) working.add(p);
        }
        if (working.isEmpty()) {
            notes.add("No working hardware H.264 encoder detected on " + platformLabel(osName)
                + "; using libx264 software encoding");
            return new Selection(mode, NONE, List.of(NONE), List.of(), notes);
        }
        List<HwAccelProvider> chain = new ArrayList<>(working);
        chain.add(NONE);
        notes.add("Auto-selected hardware encoder " + working.get(0).configValue
            + " (working: " + names(working) + "; fallback chain: " + names(chain) + ")");
        return new Selection(mode, working.get(0), List.copyOf(chain), List.copyOf(working), notes);
    }

    /** Expands a provider chain into runtime attempts (hardware decode first, then software decode). */
    public static List<Attempt> attempts(List<HwAccelProvider> chain) {
        List<Attempt> out = new ArrayList<>();
        boolean sawNone = false;
        if (chain != null) {
            for (HwAccelProvider p : chain) {
                if (p == null) continue;
                if (p.hasHwDecode()) {
                    out.add(new Attempt(p, true));
                    out.add(new Attempt(p, false));
                } else {
                    out.add(new Attempt(p, false));
                }
                if (p == NONE) sawNone = true;
            }
        }
        if (!sawNone) out.add(new Attempt(NONE, false));
        return List.copyOf(out);
    }

    /** Video encoder arguments (quality presets mapped per vendor); audio args are added separately. */
    public static List<String> encoderArgs(HwAccelProvider provider) {
        HwAccelProvider p = provider == null ? NONE : provider;
        return switch (p) {
            case NVENC -> List.of(
                "-c:v", "h264_nvenc",
                "-preset", "p5",
                "-tune", "hq",
                "-rc", "vbr",
                "-cq", "20",
                "-b:v", "0",
                "-pix_fmt", "yuv420p");
            case QSV -> List.of(
                "-c:v", "h264_qsv",
                "-preset", "medium",
                "-global_quality", "20",
                "-pix_fmt", "nv12");
            case AMF -> List.of(
                "-c:v", "h264_amf",
                "-quality", "quality",
                "-rc", "cqp",
                "-qp_i", "20",
                "-qp_p", "22",
                "-qp_b", "24",
                "-pix_fmt", "yuv420p");
            case VIDEOTOOLBOX -> List.of(
                "-c:v", "h264_videotoolbox",
                "-profile:v", "high",
                "-q:v", "65",
                "-pix_fmt", "yuv420p");
            case VAAPI -> List.of(
                "-c:v", "h264_vaapi",
                "-profile:v", "high",
                "-qp", "20");
            case NONE -> List.of(
                "-c:v", "libx264",
                "-preset", "veryfast",
                "-crf", "20",
                "-pix_fmt", "yuv420p");
        };
    }

    /**
     * Optional hardware decode input flags (placed before the main source input).
     * VAAPI decode is omitted because CPU filter graphs (libass/drawtext/xfade)
     * would require downloading frames again; VAAPI hardware upload is used at encode.
     */
    public static List<String> hwDecodeArgs(HwAccelProvider provider) {
        if (provider == null) return List.of();
        return switch (provider) {
            case NVENC -> List.of("-hwaccel", "cuda");
            case QSV -> List.of("-hwaccel", "qsv");
            case AMF -> List.of("-hwaccel", "d3d11va");
            case VIDEOTOOLBOX -> List.of("-hwaccel", "videotoolbox");
            case VAAPI, NONE -> List.of();
        };
    }

    public boolean hasHwDecode() { return !hwDecodeArgs(this).isEmpty(); }

    /** Tiny 4-frame black encode command used to confirm an encoder really works. */
    public static List<String> probeCommand(HwAccelProvider provider, String ffmpegCmd, String vaapiDevice) {
        HwAccelProvider p = provider == null ? NONE : provider;
        String ffmpeg = ffmpegCmd == null || ffmpegCmd.isBlank() ? "ffmpeg" : ffmpegCmd;
        String device = vaapiDevice == null || vaapiDevice.isBlank() ? VAAPI_DEFAULT_DEVICE : vaapiDevice;
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpeg);
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-nostdin");
        if (p == VAAPI) {
            cmd.add("-vaapi_device");
            cmd.add(device);
        }
        cmd.add("-f");
        cmd.add("lavfi");
        cmd.add("-i");
        cmd.add("color=c=black:s=320x180:r=30:d=0.3");
        cmd.add("-frames:v");
        cmd.add("4");
        cmd.add("-an");
        if (p == VAAPI) {
            cmd.add("-vf");
            cmd.add("format=nv12,hwupload");
        }
        cmd.addAll(encoderArgs(p));
        cmd.add("-f");
        cmd.add("null");
        cmd.add("-");
        return cmd;
    }

    private static String names(List<HwAccelProvider> list) {
        List<String> out = new ArrayList<>();
        for (HwAccelProvider p : list) out.add(p.configValue);
        return String.join(", ", out);
    }
}
