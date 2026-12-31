package com.openvideoclipper.service.studio;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Typed view of the studio edit-config JSON shared by the wrapped Clipmint
 * editor and the native OVC renderer. Pure (no Quarkus dependencies) so it can
 * be unit tested and reused from services.
 */
public class StudioEditConfig {

    public static class Box {
        public double x, y, w, h;
        public Box(double x, double y, double w, double h) { this.x = x; this.y = y; this.w = w; this.h = h; }
        public double x() { return x; }
        public double y() { return y; }
        public double w() { return w; }
        public double h() { return h; }
    }

    public static class Piece {
        public double start, end;
        public double speed = 1.0;
        public double volume = 1.0;
        public Piece(double start, double end, double speed, double volume) {
            this.start = start; this.end = end; this.speed = speed; this.volume = volume;
        }
    }

    public static class Overlay {
        public String type = "text";
        public String text = "";
        public double start = 0, end = 5;
        public String color = "#ffffff";
        public String background = "";
        public int xPct = 50, yPct = 20;
        public int sizePct = 5;
        public String assetId;
        public String position = "center";
        public String textCase = "";
        public double opacity = 1.0;
        /** Media overlays: full-screen cutaway vs picture-in-picture. */
        public boolean fullscreen = false;
        /** Media overlays: "kenburns" (slow zoom / gentle motion) or "none". */
        public String motion = "kenburns";
    }

    // Overall
    public String aspect = "9:16";
    public String layout = "auto";          // auto/fill/fit/split
    public String resolution = "1080p";     // 1080p/720p
    public String transition = "zoom";      // zoom/flash/whip/glitch/dip/none
    public String style = "";               // Clipmint style preset name (cosmetic)
    public String zoomStyle = "smart";
    public double zoom = 100;               // manual zoom %
    public double zoomIntensity = 100;      // smart zoom punch-in strength % (50-200)
    public double start = -1;               // optional trim override
    public double end = -1;

    // Caption
    public String template = "hustle";
    public String hi = "#ffd600";
    public String hi2 = "#2bff88";
    public String fg = "#ffffff";
    public int pos = 70;
    public int size = 100;
    public boolean upper = true;
    public boolean keywords = true;
    public boolean emojis = true;
    public List<String> keywordList = new ArrayList<>();
    public Map<String, String> emojiMap = new LinkedHashMap<>();
    public Map<String, String> wordEdits = new LinkedHashMap<>();

    // Hook / progress / cuts
    public boolean hook = true;
    public String hookText = "";
    public boolean progressBar = true;
    public boolean cutPauses = true;
    public boolean filler = false;
    public String sfxLevel = "subtle";

    // Look
    public String lookPreset = "none";
    public double brightness = 100;
    public double contrast = 100;
    public double saturation = 100;
    public double vignette = 0;
    public double grain = 0;
    public boolean bars = false;

    // Audio
    public boolean enhance = true;
    public boolean music = false;
    public double musicVolume = 22;
    public boolean ducking = true;
    public String musicAssetId = "";

    // Brand
    public String logoAssetId = "";
    public String logoPos = "tr";
    public double logoSize = 14;
    public double logoOpacity = 90;
    public boolean ctaOn = false;
    public String cta = "Follow for more";

    // Layout boxes
    public boolean splitCamTop = true;
    public int camSplitPct = 50;
    public Box camBox = null;
    public Box gameBox = null;

    // Export
    public String format = "mp4";
    public boolean includeSrt = true;
    public boolean includeCover = true;

    // Timeline pieces / overlays
    public List<Piece> pieces = new ArrayList<>();
    public List<Overlay> overlays = new ArrayList<>();

    public static final List<String> LOOK_PRESETS = List.of(
        "none", "vivid", "pop", "warm", "cool", "cinematic", "vintage", "noir", "fresh"
    );

    public static StudioEditConfig fromMap(Map<String, Object> raw) {
        StudioEditConfig c = new StudioEditConfig();
        if (raw == null) return c;
        Map<String, Object> m = raw;
        Map<String, Object> clipmint = asMap(m.get("clipmint"));
        Map<String, Object> caption = asMap(m.get("caption"));
        Map<String, Object> look = asMap(m.get("look"));
        Map<String, Object> audio = asMap(m.get("audio"));
        Map<String, Object> export = asMap(m.get("export"));

        c.aspect = str(first(m.get("aspect"), clipmint.get("aspect"), "9:16"), "9:16");
        if (!isValidAspect(c.aspect)) c.aspect = "9:16";
        c.layout = str(first(m.get("layout"), clipmint.get("layout"), "auto"), "auto");
        if (!List.of("auto", "fill", "fit", "split").contains(c.layout)) c.layout = "auto";
        c.resolution = str(first(export.get("resolution"), m.get("resolution"), "1080p"), "1080p");
        if (!List.of("1080p", "720p").contains(c.resolution)) c.resolution = "1080p";
        c.transition = str(first(clipmint.get("trans"), m.get("transition"), "zoom"), "zoom");
        c.style = str(first(m.get("style"), ""), "");
        c.zoomStyle = str(first(m.get("zoomStyle"), clipmint.get("zoomStyle"), "smart"), "smart");
        c.zoom = dbl(first(m.get("zoom"), clipmint.get("zoom"), 100), 100);
        c.zoomIntensity = Math.max(50, Math.min(200,
            dbl(first(m.get("zoomIntensity"), clipmint.get("zoomIntensity"), 100), 100)));
        c.start = dbl(first(m.get("start"), -1), -1);
        c.end = dbl(first(m.get("end"), -1), -1);

        c.template = str(first(caption.get("template"), m.get("template"), clipmint.get("tpl"), "hustle"), "hustle");
        c.hi = color(first(caption.get("hi"), clipmint.get("hi"), null));
        c.hi2 = color(first(caption.get("hi2"), clipmint.get("hi2"), null));
        c.fg = color(first(caption.get("fg"), clipmint.get("fg"), "#ffffff"));
        c.pos = clampInt((int) dbl(first(caption.get("pos"), clipmint.get("pos"), 70), 70), 10, 95);
        c.size = clampInt((int) dbl(first(caption.get("size"), clipmint.get("size"), 100), 100), 40, 220);
        c.upper = bool(first(caption.get("upper"), clipmint.get("upper")), true);
        c.keywords = bool(first(caption.get("keywords"), clipmint.get("keywords")), true);
        c.emojis = bool(first(caption.get("emojis"), clipmint.get("emojis")), true);
        c.keywordList = stringList(caption.get("keywordList"));
        c.emojiMap = emojiMap(caption.get("emojisList"));
        Map<String, Object> edits = asMap(m.get("wordEdits"));
        for (Map.Entry<String, Object> e : edits.entrySet()) c.wordEdits.put(e.getKey(), String.valueOf(e.getValue()));

        c.hook = bool(first(m.get("hook"), clipmint.get("hook")), true);
        c.hookText = str(first(m.get("hookText"), clipmint.get("hookText"), ""), "");
        c.progressBar = bool(first(m.get("progressBar"), clipmint.get("prog")), true);
        c.cutPauses = bool(first(m.get("cutPauses"), clipmint.get("cutPauses")), true);
        c.filler = bool(first(clipmint.get("filler"), false), false);
        c.sfxLevel = str(first(m.get("sfxLevel"), clipmint.get("sfxLevel"), "subtle"), "subtle");

        c.lookPreset = str(first(look.get("preset"), clipmint.get("look"), "none"), "none");
        c.brightness = dbl(first(look.get("brightness"), clipmint.get("bri"), 100), 100);
        c.contrast = dbl(first(look.get("contrast"), clipmint.get("con"), 100), 100);
        c.saturation = dbl(first(look.get("saturation"), clipmint.get("sat"), 100), 100);
        c.vignette = dbl(first(look.get("vignette"), clipmint.get("vig"), 0), 0);
        c.grain = dbl(first(look.get("grain"), clipmint.get("grain"), 0), 0);
        c.bars = bool(first(look.get("bars"), clipmint.get("bars")), false);

        c.enhance = bool(first(audio.get("enhance"), clipmint.get("enhance")), true);
        c.music = bool(first(audio.get("music"), clipmint.get("music")), false);
        c.musicVolume = dbl(first(audio.get("musicVolume"), clipmint.get("musicVol"), 22), 22);
        c.ducking = bool(first(audio.get("ducking"), true), true);
        c.musicAssetId = str(first(audio.get("musicAssetId"), m.get("musicAssetId"), ""), "");

        c.logoAssetId = str(first(m.get("logoAssetId"), clipmint.get("logoAssetId"), ""), "");
        c.logoPos = str(first(m.get("logoPos"), clipmint.get("logoPos"), "tr"), "tr");
        c.logoSize = dbl(first(m.get("logoSize"), clipmint.get("logoSize"), 14), 14);
        c.logoOpacity = dbl(first(m.get("logoOpacity"), clipmint.get("logoOp"), 90), 90);
        c.ctaOn = bool(first(m.get("ctaOn"), clipmint.get("ctaOn")), false);
        c.cta = str(first(m.get("cta"), clipmint.get("cta"), "Follow for more"), "Follow for more");

        Object camPos = first(m.get("camPos"), clipmint.get("camPos"));
        c.splitCamTop = !"bottom".equalsIgnoreCase(str(camPos, "top"));
        c.camSplitPct = clampInt((int) dbl(first(m.get("camSplit"), clipmint.get("camSplit"), 50), 50), 30, 80);
        c.camBox = parseBox(first(m.get("camBox"), clipmint.get("camBox")));
        c.gameBox = parseBox(first(m.get("gameBox"), clipmint.get("gameBox")));

        c.format = str(first(export.get("format"), clipmint.get("format"), "mp4"), "mp4").toLowerCase(Locale.ROOT);
        if (!List.of("mp4", "webm").contains(c.format)) c.format = "mp4";
        c.includeSrt = bool(export.get("includeSrt"), true);
        c.includeCover = bool(export.get("includeCover"), true);

        // Pieces: normalized "pieces" or Clipmint segs [{a,b,speed,vol}]
        List<?> rawPieces = firstList(m.get("pieces"), clipmint.get("segs"));
        if (rawPieces != null) {
            for (Object o : rawPieces) {
                Map<String, Object> p = asMap(o);
                double ps = dbl(first(p.get("start"), p.get("a"), 0), 0);
                double pe = dbl(first(p.get("end"), p.get("b"), 0), 0);
                double sp = dbl(first(p.get("speed"), 1), 1);
                double vol = p.containsKey("volume") ? dbl(p.get("volume"), 1) : dbl(p.get("vol"), 100) / 100.0;
                if (pe > ps) {
                    c.pieces.add(new Piece(ps, pe, Math.max(0.5, Math.min(3.0, sp)), Math.max(0, Math.min(2, vol))));
                }
            }
        }

        List<?> rawOverlays = firstList(m.get("overlays"), null);
        if (rawOverlays != null) {
            for (Object o : rawOverlays) {
                Map<String, Object> om = asMap(o);
                Overlay ov = new Overlay();
                ov.type = str(om.get("type"), "text");
                ov.text = str(om.get("text"), "");
                ov.start = dbl(om.get("start"), 0);
                ov.end = dbl(om.get("end"), 5);
                ov.color = str(om.get("color"), "#ffffff");
                ov.background = str(om.get("background"), "");
                ov.xPct = clampInt((int) dbl(om.get("xPct"), 50), 0, 100);
                ov.yPct = clampInt((int) dbl(om.get("yPct"), 20), 0, 100);
                // Text/shape overlays use percentage-of-height font sizes (2..20);
                // media overlays use width percentage for PiP/full-screen (up to 100).
                boolean mediaOverlay = ov.type != null
                    && java.util.regex.Pattern.matches("image|video|broll|logo", ov.type);
                ov.sizePct = mediaOverlay
                    ? clampInt((int) dbl(om.get("sizePct"), 45), 2, 100)
                    : clampInt((int) dbl(om.get("sizePct"), 5), 2, 20);
                ov.assetId = str(om.get("assetId"), null);
                ov.position = str(om.get("position"), "center");
                ov.textCase = str(om.get("textCase"), "");
                ov.opacity = dbl(om.get("opacity"), 1.0);
                ov.fullscreen = bool(om.get("fullscreen"), false);
                ov.motion = str(om.get("motion"), "kenburns");
                c.overlays.add(ov);
            }
        }
        return c;
    }

    public boolean isVerticalLike() {
        return !"16:9".equals(aspect);
    }

    /** Output pixel dimensions for the selected aspect + resolution preset. */
    public int[] targetSize() {
        boolean hd = "720p".equals(resolution);
        return switch (aspect) {
            case "16:9" -> new int[]{ hd ? 1280 : 1920, hd ? 720 : 1080 };
            case "1:1" -> new int[]{ hd ? 720 : 1080, hd ? 720 : 1080 };
            default -> new int[]{ hd ? 720 : 1080, hd ? 1280 : 1920 };
        };
    }

    public double totalOutputDuration() {
        double d = 0;
        for (Piece p : pieces) {
            if (p.end > p.start) d += (p.end - p.start) / p.speed;
        }
        return d;
    }

    private static boolean isValidAspect(String a) {
        return "9:16".equals(a) || "1:1".equals(a) || "16:9".equals(a);
    }

    private static Box parseBox(Object o) {
        Map<String, Object> b = asMap(o);
        if (b.isEmpty()) return null;
        Box box = new Box(
            clamp01(dbl(b.get("x"), 0)), clamp01(dbl(b.get("y"), 0)),
            clamp01(dbl(b.get("w"), 0.5)), clamp01(dbl(b.get("h"), 0.5)));
        if (box.w <= 0.01 || box.h <= 0.01) return null;
        return box;
    }

    private static double clamp01(double v) { return Math.max(0, Math.min(1, v)); }
    private static int clampInt(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private static Object first(Object... vals) {
        for (Object v : vals) if (v != null) return v;
        return null;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
            return out;
        }
        return new LinkedHashMap<>();
    }

    private static List<?> firstList(Object a, Object b) {
        if (a instanceof List<?> l) return l;
        if (b instanceof List<?> l) return l;
        return null;
    }

    private static String str(Object v, String def) {
        if (v == null) return def;
        String s = String.valueOf(v);
        return s.isBlank() ? def : s;
    }

    private static double dbl(Object v, double def) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s.trim()); } catch (NumberFormatException ignored) { return def; }
        }
        return def;
    }

    private static boolean bool(Object v, boolean def) {
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) {
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        if (v instanceof Number n) return n.intValue() != 0;
        return def;
    }

    private static String color(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) return null;
        if (s.startsWith("#") && (s.length() == 7 || s.length() == 4)) return s;
        return null;
    }

    private static List<String> stringList(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> l) {
            for (Object o : l) {
                if (o != null) {
                    String s = String.valueOf(o).trim();
                    if (!s.isEmpty()) out.add(s);
                }
            }
        } else if (v instanceof String s) {
            for (String part : s.split("[,\\n]")) {
                String t = part.trim();
                if (!t.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    private static Map<String, String> emojiMap(Object v) {
        Map<String, String> out = new LinkedHashMap<>();
        if (v instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> m = asMap(o);
                String word = str(m.get("word"), null);
                String emoji = str(m.get("emoji"), null);
                if (word != null && emoji != null) out.put(word.toLowerCase(Locale.ROOT), emoji);
            }
        }
        return out;
    }
}
