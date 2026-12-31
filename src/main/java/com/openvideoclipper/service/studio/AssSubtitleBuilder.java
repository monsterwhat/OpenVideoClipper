package com.openvideoclipper.service.studio;

import com.openvideoclipper.utils.LogUtil;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleUnaryOperator;

/**
 * Generates ASS subtitle files (libass) and SRT sidecars from OVC word
 * timestamps. Caption template behaviour is adapted from Clipmint (MIT,
 * (c) 2026 Bennett Church) and mapped onto libass styles/override tags.
 *
 * <p>The wrapped Clipmint editor animates captions on a Canvas. This builder
 * mirrors the canvas layout rules (per-template font scale, word grouping,
 * 84% safe width wrapping, active-word scale/colour, keyword alternation,
 * Highlighter active-word boxes, Marker underline, Neon glow, reveal/slide/
 * fade/pop entries, emoji pop-in, hook card, CTA pill and progress styling)
 * using layered ASS events and override tags. Exact Canvas effects libass
 * cannot reproduce (true rounded Highlighter boxes, blurred Canvas shadows,
 * sine emoji wiggle) are approximated with the closest ASS primitives.</p>
 */
public class AssSubtitleBuilder {

    public record Word(String word, double start, double end, int globalIndex) {
        public Word(String word, double start, double end) {
            this(word, start, end, -1);
        }
    }

    public static class Options {
        public String template = "hustle";
        public String hi;        // optional override; null = template default
        public String hi2;
        public String fg = "#ffffff";
        public int pos = 70;     // caption vertical position, % of height
        public int size = 100;   // % scale
        public Boolean upper;    // null = template default
        public boolean keywords = true;
        public boolean emojis = true;
        public List<String> keywordList = List.of();
        public Map<String, String> emojiMap = Map.of();
        public Map<String, String> wordEdits = Map.of();
        public boolean hook = true;
        public String hookText = "";
        public boolean cta = false;
        public String ctaText = "";
        public String ctaColor = "#ffd600";
        /** When true, omit ASS emoji dialogue events and expose EmojiCue list for PNG overlays. */
        public boolean emojiAsOverlay = false;
        /** Optional runtime-calibrated per-family libass/AWT scale factors (null = measured defaults). */
        public Map<String, Double> fontScales = null;
    }

    /** One Canvas-style above-caption emoji cue, in output-frame coordinates/times. */
    public record EmojiCue(String emoji, double start, double end, int centerX, int centerY, int fontSize) {}

    public record Result(String ass, String srt, int captionGroups, List<EmojiCue> emojiCues) {
        public Result(String ass, String srt, int captionGroups) {
            this(ass, srt, captionGroups, List.of());
        }
    }

    private static class Tpl {
        final String key, name, font;
        final int per;
        final boolean upper, lower, bold;
        final double stroke, shadow, scale, activeScale, kwScale, spacing, lineHeight;
        final boolean box, boxTextBlack, glow, wipe, underline, pill, reveal, dim;
        final boolean activeColor, altKw, tilt;
        final String entry, hi, hi2;

        Tpl(String key, String name, String font, boolean bold, int per, boolean upper, boolean lower,
            double stroke, double shadow, String entry, double scale, double activeScale, double kwScale,
            double spacing, double lineHeight, boolean box, boolean boxTextBlack, boolean glow, boolean wipe,
            boolean underline, boolean pill, boolean reveal, boolean dim, boolean activeColor, boolean altKw,
            boolean tilt, String hi, String hi2) {
            this.key = key; this.name = name; this.font = font; this.bold = bold; this.per = per;
            this.upper = upper; this.lower = lower; this.stroke = stroke; this.shadow = shadow;
            this.entry = entry; this.scale = scale; this.activeScale = activeScale; this.kwScale = kwScale;
            this.spacing = spacing; this.lineHeight = lineHeight;
            this.box = box; this.boxTextBlack = boxTextBlack; this.glow = glow; this.wipe = wipe;
            this.underline = underline; this.pill = pill; this.reveal = reveal; this.dim = dim;
            this.activeColor = activeColor; this.altKw = altKw; this.tilt = tilt;
            this.hi = hi; this.hi2 = hi2;
        }
    }

    private static final Map<String, Tpl> TEMPLATES = new LinkedHashMap<>();
    static {
        // Mirrors TEMPLATES in vendored studio/app.js (v1.9.2). Font families are
        // the bundled OFL fonts under resources/fonts (extracted by NativeFonts).
        TEMPLATES.put("hustle", new Tpl("hustle", "Hustle", NativeFonts.MONTSERRAT_BLACK, true, 3, true, false,
            0.20, 0.06, "pop", 1.0, 0.10, 0, 0, 1.2,
            false, false, false, false, false, false, false, false, true, true, false,
            "#ffd600", "#2bff88"));
        TEMPLATES.put("bounce", new Tpl("bounce", "Bounce", NativeFonts.LUCKIEST_GUY, false, 2, true, false,
            0.24, 0.09, "pop", 1.12, 0.16, 0.10, 0, 1.2,
            false, false, false, false, false, false, false, false, true, true, true,
            "#ffe600", "#39ff6a"));
        TEMPLATES.put("highlight", new Tpl("highlight", "Highlighter", NativeFonts.ARCHIVO_BLACK, true, 3, true, false,
            0.13, 0, "pop", 1.0, 0.06, 0, 0, 1.2,
            true, true, false, false, false, false, false, false, false, false, false,
            "#a6ff00", "#ff6a3d"));
        TEMPLATES.put("neon", new Tpl("neon", "Neon", NativeFonts.POPPINS_EXTRABOLD, true, 3, false, false,
            0, 0.03, "fade", 1.0, 0.06, 0, 0, 1.2,
            false, false, true, false, false, false, false, false, true, false, false,
            "#00e5ff", "#ff3df0"));
        TEMPLATES.put("deepdive", new Tpl("deepdive", "Deep Dive", NativeFonts.POPPINS_BOLD, true, 6, false, true,
            0, 0.05, "slide", 0.86, 0, 0, 0, 1.22,
            false, false, false, false, false, false, false, true, true, false, false,
            "#6ef3ff", "#ffd23f"));
        TEMPLATES.put("karaoke", new Tpl("karaoke", "Karaoke", NativeFonts.MONTSERRAT_EXTRABOLD, true, 5, false, false,
            0.16, 0, "fade", 0.9, 0, 0, 0, 1.2,
            false, false, false, true, false, false, false, false, false, false, false,
            "#19e08a", "#ffd23f"));
        TEMPLATES.put("cinema", new Tpl("cinema", "Cinema", NativeFonts.BEBAS_NEUE, false, 3, true, false,
            0, 0.08, "none", 1.35, 0, 0, 0.04, 1.0,
            false, false, false, false, false, false, true, false, false, false, false,
            "#ffcc33", "#ff5a36"));
        TEMPLATES.put("marker", new Tpl("marker", "Marker", NativeFonts.PERMANENT_MARKER, false, 3, false, false,
            0.14, 0, "pop", 1.0, 0.08, 0, 0, 1.2,
            false, false, false, false, true, false, false, false, false, false, false,
            "#ffe14d", "#ff4d6d"));
        TEMPLATES.put("clean", new Tpl("clean", "Clean", NativeFonts.FIGTREE, true, 7, false, false,
            0, 0, "fade", 0.78, 0, 0, 0, 1.3,
            false, false, false, false, false, true, false, false, true, false, false,
            "#ffe14d", "#7dffb2"));
    }

    public static List<String> templateKeys() {
        return new ArrayList<>(TEMPLATES.keySet());
    }

    public static Map<String, String> templateNames() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Tpl t : TEMPLATES.values()) out.put(t.key, t.name);
        return out;
    }

    public static String templateLabel(String key) {
        Tpl t = TEMPLATES.getOrDefault(key, TEMPLATES.get("hustle"));
        return t.name;
    }

    /** Caption words-per-group limit for a template key (used by native smart zoom beat grouping). */
    public static int templateWordLimit(String key) {
        Tpl t = TEMPLATES.getOrDefault(key == null ? "hustle" : key.toLowerCase(Locale.ROOT),
            TEMPLATES.get("hustle"));
        return t.per;
    }

    /**
     * Shared template metadata used by the native Studio live preview (served
     * inside the studio boot JSON) so preview and renderer don't duplicate
     * template constants.
     */
    public static List<Map<String, Object>> templateSpecs() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Tpl t : TEMPLATES.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", t.key);
            m.put("name", t.name);
            m.put("per", t.per);
            m.put("upper", t.upper);
            m.put("lower", t.lower);
            m.put("font", t.font);
            m.put("previewFamily", previewFamily(t.font));
            m.put("previewWeight", previewWeight(t.font));
            m.put("scale", t.scale);
            m.put("stroke", t.stroke);
            m.put("shadow", t.shadow);
            m.put("entry", t.entry);
            m.put("activeScale", t.activeScale);
            m.put("kwScale", t.kwScale);
            m.put("spacing", t.spacing);
            m.put("lineHeight", t.lineHeight);
            m.put("box", t.box);
            m.put("boxTextBlack", t.boxTextBlack);
            m.put("glow", t.glow);
            m.put("wipe", t.wipe);
            m.put("underline", t.underline);
            m.put("pill", t.pill);
            m.put("reveal", t.reveal);
            m.put("dim", t.dim);
            m.put("activeColor", t.activeColor);
            m.put("altKw", t.altKw);
            m.put("tilt", t.tilt);
            m.put("hi", t.hi);
            m.put("hi2", t.hi2);
            out.add(m);
        }
        return out;
    }

    private static String previewFamily(String nativeFamily) {
        if (NativeFonts.MONTSERRAT_BLACK.equals(nativeFamily)
                || NativeFonts.MONTSERRAT_EXTRABOLD.equals(nativeFamily)) return "Montserrat";
        if (NativeFonts.POPPINS_BOLD.equals(nativeFamily)
                || NativeFonts.POPPINS_EXTRABOLD.equals(nativeFamily)) return "Poppins";
        return nativeFamily;
    }

    private static int previewWeight(String nativeFamily) {
        if (NativeFonts.MONTSERRAT_BLACK.equals(nativeFamily)) return 900;
        if (NativeFonts.MONTSERRAT_EXTRABOLD.equals(nativeFamily)) return 800;
        if (NativeFonts.POPPINS_BOLD.equals(nativeFamily)) return 700;
        if (NativeFonts.POPPINS_EXTRABOLD.equals(nativeFamily)) return 800;
        if (NativeFonts.FIGTREE.equals(nativeFamily)) return 700;
        return 400;
    }

    private static class CWord {
        final String raw;
        final String display;
        final String norm;
        final double start, end;
        final int globalIndex;
        boolean keyword;
        String keywordColor = "";
        String emoji;
        CWord(String raw, String display, String norm, double start, double end, int globalIndex) {
            this.raw = raw; this.display = display; this.norm = norm;
            this.start = start; this.end = end; this.globalIndex = globalIndex;
        }
    }

    private static class Group {
        final int index;
        final List<CWord> words = new ArrayList<>();
        double showStart, showEnd;
        Group(int index) { this.index = index; }
        double start() { return words.get(0).start; }
        double end() { return words.get(words.size() - 1).end; }
    }

    private interface TextMetrics {
        double width(String font, boolean bold, int size, String text, double spacingPx);
        void close();
    }

    private static final class AwtMetrics implements TextMetrics {
        private final Graphics2D g;
        private final Map<String, FontMetrics> cache = new LinkedHashMap<>();

        AwtMetrics() {
            BufferedImage img = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
            g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        }

        private FontMetrics fm(String family, boolean bold, int size) {
            String key = family + "|" + size;
            FontMetrics out = cache.get(key);
            if (out == null) {
                Font base = NativeFonts.awtFont(family);
                if (base == null) base = new Font(family, bold ? Font.BOLD : Font.PLAIN, 1);
                g.setFont(base.deriveFont((float) Math.max(1, size)));
                out = g.getFontMetrics();
                cache.put(key, out);
            }
            return out;
        }

        @Override
        public double width(String font, boolean bold, int size, String text, double spacingPx) {
            if (text == null || text.isEmpty()) return 0;
            double w = fm(font, bold, size).stringWidth(text);
            if (spacingPx != 0) w += spacingPx * Math.max(0, text.length() - 1);
            return w;
        }

        @Override
        public void close() {
            g.dispose();
        }
    }

    private static final class EstMetrics implements TextMetrics {
        @Override
        public double width(String font, boolean bold, int size, String text, double spacingPx) {
            if (text == null || text.isEmpty()) return 0;
            double factor = "Impact".equalsIgnoreCase(font) ? 0.48 : 0.58;
            return text.length() * size * factor + spacingPx * Math.max(0, text.length() - 1);
        }
        @Override
        public void close() {}
    }

    private static TextMetrics openMetrics() {
        try {
            return new AwtMetrics();
        } catch (Exception e) {
            LogUtil.warn("[AssSubtitleBuilder] AWT font metrics unavailable; using estimated caption widths: "
                + e.getMessage());
            return new EstMetrics();
        }
    }

    public static Result build(int width, int height, double clipStart, double clipEnd,
                               List<Word> words, Options opt) {
        if (opt == null) opt = new Options();
        Tpl tpl = TEMPLATES.getOrDefault(opt.template == null ? "hustle" : opt.template.toLowerCase(Locale.ROOT),
            TEMPLATES.get("hustle"));
        double outDur = Math.max(0.1, clipEnd - clipStart);
        boolean upper = opt.upper != null ? opt.upper : tpl.upper;
        boolean lower = !upper && tpl.lower;
        String hi = validColor(opt.hi, tpl.hi);
        String hi2 = validColor(opt.hi2, tpl.hi2);
        String fg = validColor(opt.fg, "#ffffff");

        List<CWord> clipWords = new ArrayList<>();
        if (words != null) {
            Set<String> kwSet = new HashSet<>();
            if (opt.keywordList != null) {
                for (String k : opt.keywordList) {
                    String n = normalizeWord(k);
                    if (!n.isEmpty()) kwSet.add(n);
                }
            }
            Map<String, String> emojiLookup = new LinkedHashMap<>();
            if (opt.emojiMap != null) {
                for (Map.Entry<String, String> e : opt.emojiMap.entrySet()) {
                    String n = normalizeWord(e.getKey());
                    if (!n.isEmpty() && e.getValue() != null && !e.getValue().isBlank()) {
                        emojiLookup.put(n, e.getValue());
                    }
                }
            }
            for (int i = 0; i < words.size(); i++) {
                Word w = words.get(i);
                if (w.end() <= clipStart || w.start() >= clipEnd) continue;
                String editKey = String.valueOf(w.globalIndex() >= 0 ? w.globalIndex() : i);
                String edited = opt.wordEdits != null && opt.wordEdits.containsKey(editKey)
                    ? opt.wordEdits.get(editKey) : w.word();
                if (edited == null || edited.isBlank()) continue;
                String trimmed = edited.trim();
                String display = upper ? trimmed.toUpperCase(Locale.ROOT)
                    : (lower ? trimmed.toLowerCase(Locale.ROOT) : trimmed);
                String norm = normalizeWord(trimmed);
                CWord cw = new CWord(trimmed, display, norm, w.start(), w.end(), w.globalIndex());
                boolean numeric = !norm.isEmpty() && norm.matches("\\d+");
                cw.keyword = opt.keywords && !norm.isEmpty() && (kwSet.contains(norm) || numeric);
                if (opt.emojis && emojiLookup.containsKey(norm)) cw.emoji = emojiLookup.get(norm);
                clipWords.add(cw);
            }
            // Match Clipmint's emoji cadence: one occurrence per emoji, spaced >4s, capped by clip length.
            int maxEmoji = Math.max(1, (int) Math.round(outDur / 7.0));
            Set<String> usedEmoji = new HashSet<>();
            double lastEmoji = -9;
            int emojiCount = 0;
            for (CWord cw : clipWords) {
                if (cw.emoji == null) continue;
                if (emojiCount >= maxEmoji || cw.start - lastEmoji <= 4 || !usedEmoji.add(cw.emoji)) {
                    cw.emoji = null;
                } else {
                    lastEmoji = cw.start;
                    emojiCount++;
                }
            }
        }

        List<Group> groups = groupWords(clipWords, tpl.per);
        for (int gi = 0; gi < groups.size(); gi++) {
            Group g = groups.get(gi);
            double gs = Math.max(0, g.start() - clipStart);
            double rawEnd = g.end() - clipStart;
            double nextStart = gi + 1 < groups.size()
                ? Math.max(0, groups.get(gi + 1).start() - clipStart) : rawEnd + 0.5;
            g.showStart = gs;
            g.showEnd = Math.min(outDur, Math.min(nextStart, rawEnd + 0.7));
            if (g.showEnd <= g.showStart + 0.02) g.showEnd = Math.min(outDur, g.showStart + 0.08);
        }

        // Canvas font size (px in the output frame). libass/FreeType renders these
        // system fonts smaller than Java AWT/browser metrics on this stack, so the
        // ASS style size is compensated per family while layout uses the Canvas
        // size as the width proxy.
        Map<String, Double> fontScales = opt.fontScales != null && !opt.fontScales.isEmpty()
            ? opt.fontScales : NATIVE_FONT_SCALE;
        int baseSize = (int) Math.round(width * 0.088 * (Math.max(1, opt.size) / 100.0) * tpl.scale);
        baseSize = Math.max(18, baseSize);
        int assSize = assFontSize(baseSize, tpl.font, fontScales);
        int marginH = (int) Math.round(width * 0.08);
        int marginV = (int) Math.round(height * 0.04);
        int posY = (int) Math.round(height * (Math.max(10, Math.min(95, opt.pos)) / 100.0));

        TextMetrics metrics = openMetrics();
        try {
            StringBuilder ass = new StringBuilder();
            ass.append("[Script Info]\n");
            ass.append("ScriptType: v4.00+\n");
            ass.append("PlayResX: ").append(width).append("\n");
            ass.append("PlayResY: ").append(height).append("\n");
            ass.append("WrapStyle: 2\n");
            ass.append("ScaledBorderAndShadow: yes\n\n");
            ass.append("[V4+ Styles]\n");
            ass.append("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, ")
               .append("Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, ")
               .append("Alignment, MarginL, MarginR, MarginV, Encoding\n");

            int outlinePx = tpl.stroke > 0 ? Math.max(1, (int) Math.round(baseSize * tpl.stroke * 0.5)) : 0;
            int shadowPx = (int) Math.round(baseSize * tpl.shadow);
            if (tpl.pill) { outlinePx = 0; shadowPx = 0; }
            String captionPrimary = tpl.wipe ? hi : fg;
            String captionSecondary = tpl.wipe ? fg : fg;
            appendStyle(ass, "Caption", tpl.font, assSize,
                assColour(captionPrimary, "00"), assColour(captionSecondary, "00"),
                assColour("#000000", "00"), "&H73000000", false, false,
                1, outlinePx, shadowPx, 5, marginH, marginH, marginV);
            appendStyle(ass, "Box", tpl.font, assSize,
                assColour("#000000", "00"), assColour("#000000", "00"),
                assColour(hi, "00"), "&H73000000", false, false,
                3, Math.max(2, (int) Math.round(baseSize * 0.28)), 0, 5, marginH, marginH, marginV);

            int hookSize = Math.max(16, (int) Math.round(width * 0.062));
            appendStyle(ass, "Hook", NativeFonts.ARCHIVO_BLACK, assFontSize(hookSize, NativeFonts.ARCHIVO_BLACK, fontScales),
                assColour("#0b0b0b", "00"), assColour("#0b0b0b", "00"),
                assColour("#000000", "00"), "&H00000000", false, false,
                1, 0, 0, 5, marginH, marginH, marginV);
            int ctaSize = Math.max(14, (int) Math.round(width * 0.05));
            appendStyle(ass, "CTA", NativeFonts.POPPINS_EXTRABOLD, assFontSize(ctaSize, NativeFonts.POPPINS_EXTRABOLD, fontScales),
                assColour("#0b0b0b", "00"), assColour("#0b0b0b", "00"),
                assColour("#000000", "00"), "&H00000000", false, false,
                1, 0, 0, 5, marginH, marginH, marginV);
            ass.append("\n[Events]\n");
            ass.append("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n");

            // ---- Hook title (first 3.2s, matches Canvas drawHook) ----
            if (opt.hook && opt.hookText != null && !opt.hookText.isBlank()) {
                double hookEnd = Math.min(outDur, 3.2);
                renderHook(ass, metrics, width, height, hookEnd, opt.hookText.trim(), hi, hookSize, fontScales);
            }
            // ---- CTA pill (last 2.4s, matches Canvas drawBrand) ----
            if (opt.cta && opt.ctaText != null && !opt.ctaText.isBlank() && outDur > 0.5) {
                double ctaStart = Math.max(0, outDur - 2.4);
                renderCta(ass, metrics, width, height, outDur, ctaStart, opt.ctaText.trim(),
                    validColor(opt.ctaColor, hi), ctaSize, fontScales);
            }

            // ---- Caption groups ----
            int dialogueGroups = 0;
            List<EmojiCue> emojiCues = new ArrayList<>();
            for (int gi = 0; gi < groups.size(); gi++) {
                Group g = groups.get(gi);
                if (g.showEnd <= g.showStart) continue;
                if (tpl.wipe) {
                    renderKaraokeGroup(ass, metrics, width, height, clipStart, outDur, g, tpl,
                        baseSize, fg, hi, hi2, marginH, marginV, posY, emojiCues, opt.emojiAsOverlay,
                        fontScales);
                } else {
                    renderGroup(ass, metrics, width, height, clipStart, outDur, g, tpl,
                        baseSize, fg, hi, hi2, marginH, marginV, posY, gi, emojiCues, opt.emojiAsOverlay,
                        fontScales);
                }
                dialogueGroups++;
            }

            String srt = buildSrt(groups, clipStart, clipEnd);
            return new Result(ass.toString(), srt, dialogueGroups, emojiCues);
        } finally {
            metrics.close();
        }
    }

    private static void renderHook(StringBuilder ass, TextMetrics metrics, int W, int H,
                                   double hookEnd, String text, String hi, int size,
                                   Map<String, Double> fontScales) {
        String upper = text.toUpperCase(Locale.ROOT);
        List<String> lines = wrapText(metrics, NativeFonts.ARCHIVO_BLACK, false, size,
            upper, W * 0.78, 0);
        double maxW = 0;
        for (String l : lines) maxW = Math.max(maxW, metrics.width(NativeFonts.ARCHIVO_BLACK, false, size, l, 0));
        int lineH = (int) Math.round(size * 1.18);
        int boxH = lines.size() * lineH + (int) Math.round(size * 0.9);
        int boxW = (int) Math.round(maxW + size * 1.4);
        if (boxW > W * 0.92) {
            int shrunk = Math.max(12, (int) Math.floor(size * (W * 0.92) / boxW));
            if (shrunk < size) {
                size = shrunk;
                lines = wrapText(metrics, NativeFonts.ARCHIVO_BLACK, false, size, upper, W * 0.78, 0);
                maxW = 0;
                for (String l : lines) maxW = Math.max(maxW, metrics.width(NativeFonts.ARCHIVO_BLACK, false, size, l, 0));
                lineH = (int) Math.round(size * 1.18);
                boxH = lines.size() * lineH + (int) Math.round(size * 0.9);
                boxW = (int) Math.round(maxW + size * 1.4);
            }
        }
        int cx = W / 2;
        int cy = (int) Math.round(H * 0.13 + boxH / 2.0);
        int radius = (int) Math.round(size * 0.4);
        double deg = -1.43;
        // White rounded card + accent underline bar.
        String whitePath = roundedRectPath(cx - boxW / 2.0, cy - boxH / 2.0, boxW, boxH, radius);
        shapeEvent(ass, 0, 0, hookEnd, whitePath, "#ffffff", "00", hookEnd >= 3.2 ? 400 : 0);
        int barH = Math.max(2, (int) Math.round(size * 0.22));
        String accentPath = roundedRectPath(cx - boxW / 2.0, cy + boxH / 2.0 - barH,
            boxW, barH, Math.max(1, (int) Math.round(size * 0.1)));
        shapeEvent(ass, 0, 0, hookEnd, accentPath, hi, "00", hookEnd >= 3.2 ? 400 : 0);
        String txt = String.join("\n", lines);
        String tags = "{\\an5\\pos(" + cx + "," + cy + ")\\frz" + fmt1(deg)
            + "\\fs" + assFontSize(size, NativeFonts.ARCHIVO_BLACK, fontScales)
            + scaleChainTags(u -> Math.max(0.05, easeOutBack(u)), 350)
            + "\\fad(120," + (hookEnd >= 3.2 ? 400 : 0) + ")}";
        ass.append("Dialogue: 2,").append(assTime(0)).append(",").append(assTime(hookEnd))
           .append(",Hook,,0,0,0,,").append(tags).append(escapeAss(txt)).append("\n");
    }

    private static void renderCta(StringBuilder ass, TextMetrics metrics, int W, int H,
                                  double outDur, double start, String text, String color, int size,
                                  Map<String, Double> fontScales) {
        double tw = metrics.width(NativeFonts.POPPINS_EXTRABOLD, false, size, text, 0);
        double maxTextW = W * 0.84;
        if (tw > maxTextW) {
            size = Math.max(10, (int) Math.floor(size * maxTextW / tw));
            tw = metrics.width(NativeFonts.POPPINS_EXTRABOLD, false, size, text, 0);
        }
        int boxW = (int) Math.round(tw + size * 1.6);
        int boxH = (int) Math.round(size * 2.0);
        int cx = W / 2;
        int cy = (int) Math.round(H * 0.86);
        String path = roundedRectPath(cx - boxW / 2.0, cy - boxH / 2.0, boxW, boxH, boxH / 2.0);
        shapeEvent(ass, 0, start, outDur, path, color, "00", 0);
        String tags = "{\\an5\\move(" + cx + "," + (cy + (int) Math.round(H * 0.08)) + ","
            + cx + "," + cy + ",0,400)\\fs" + assFontSize(size, NativeFonts.POPPINS_EXTRABOLD, fontScales) + "\\fad(250,0)}";
        ass.append("Dialogue: 2,").append(assTime(start)).append(",").append(assTime(outDur))
           .append(",CTA,,0,0,0,,").append(tags).append(escapeAss(text)).append("\n");
    }

    private static void renderKaraokeGroup(StringBuilder ass, TextMetrics metrics, int W, int H,
                                           double clipStart, double outDur, Group g, Tpl tpl,
                                           int size, String fg, String hi, String hi2,
                                           int marginH, int marginV, int posY,
                                           List<EmojiCue> emojiCues, boolean emojiAsOverlay,
                                           Map<String, Double> fontScales) {
        double gs = g.showStart, ge = g.showEnd;
        double cy = clampY(posY, 1, size * tpl.lineHeight, H, marginV);
        double space = metrics.width(tpl.font, tpl.bold, size, " ", 0) + size * tpl.activeScale * 1.3;
        space = Math.max(space, size * 0.28);
        double maxW = W * 0.84;
        List<List<CWord>> lines = layoutLines(metrics, g.words, tpl, size, space, maxW);
        int lh = (int) Math.round(size * tpl.lineHeight);
        double cyAdj = clampBlockY(cy, lines.size(), lh, H, marginV);
        int wIndex = 0;
        int prevCursorCs = 0;
        StringBuilder text = new StringBuilder();
        for (int li = 0; li < lines.size(); li++) {
            for (CWord cw : lines.get(li)) {
                double ws = Math.max(gs, cw.start - clipStart);
                double we = Math.min(ge, Math.max(ws + 0.08, cw.end - clipStart));
                int startCs = (int) Math.round((Math.max(0, ws - gs)) * 100);
                int gap = Math.max(0, startCs - prevCursorCs);
                int dur = Math.max(4, (int) Math.round((we - ws) * 100));
                // A visible space consumes the inter-word gap so the karaoke wipe
                // stays aligned with each word's real timing; on a line break the
                // trailing space is invisible before \N.
                if (wIndex > 0) {
                    text.append("{\\kf").append(gap).append("} ");
                }
                if (li > 0 && wIndex > 0 && lines.get(li).get(0) == cw) {
                    text.append("\\N");
                }
                String colorTag = cw.keyword
                    ? "\\1c" + assColourBgr(hi2) + "\\2c" + assColourBgr(hi2)
                    : "\\1c" + assColourBgr(hi) + "\\2c" + assColourBgr(fg);
                text.append("{").append(colorTag).append("\\kf").append(dur).append("}").append(escapeAss(cw.display));
                prevCursorCs = startCs + dur;
                wIndex++;
            }
        }
        int fade = "fade".equals(tpl.entry) ? 150 : 0;
        String tags = "{\\an5\\pos(" + (W / 2) + "," + (int) Math.round(cyAdj) + ")\\fad(" + fade + ",0)}";
        ass.append("Dialogue: 2,").append(assTime(gs)).append(",").append(assTime(ge))
           .append(",Caption,,0,0,0,,").append(tags).append(text).append("\n");
        emitEmoji(ass, W, size, lh, g, gs, ge, cyAdj, lines.size(), tpl, clipStart,
            emojiCues, emojiAsOverlay, fontScales);
    }

    private static void renderGroup(StringBuilder ass, TextMetrics metrics, int W, int H,
                                    double clipStart, double outDur, Group g, Tpl tpl,
                                    int size, String fg, String hi, String hi2,
                                    int marginH, int marginV, int posY, int groupIndex,
                                    List<EmojiCue> emojiCues, boolean emojiAsOverlay,
                                    Map<String, Double> fontScales) {
        double gs = g.showStart, ge = g.showEnd;
        double cy = clampY(posY, 1, size * tpl.lineHeight, H, marginV);
        double space = Math.max(metrics.width(tpl.font, tpl.bold, size, " ", 0), size * 0.28)
            + size * tpl.activeScale * 1.3;
        double maxW = W * 0.84;

        // Fit oversized lines/words inside the safe width.
        int localSize = size;
        List<List<CWord>> lines = layoutLines(metrics, g.words, tpl, localSize, space, maxW);
        double maxLineW = maxLineWidth(metrics, lines, tpl, localSize, space);
        if (maxLineW > maxW && maxLineW > 0) {
            double fit = maxW / maxLineW;
            int shrunk = Math.max(12, (int) Math.floor(localSize * fit));
            if (shrunk < localSize) {
                localSize = shrunk;
                space = Math.max(metrics.width(tpl.font, tpl.bold, localSize, " ", 0), localSize * 0.28)
                    + localSize * tpl.activeScale * 1.3;
                lines = layoutLines(metrics, g.words, tpl, localSize, space, maxW);
            }
        }
        size = localSize;
        int lh = (int) Math.round(size * tpl.lineHeight);
        double cyAdj = clampBlockY(cy, lines.size(), lh, H, marginV);
        double tiltRad = tpl.tilt ? (((groupIndex % 3) - 1) * 0.035) : 0.0;
        double tiltDeg = Math.toDegrees(tiltRad);

        // Pre-compute word widths/centres and keyword alternation colours.
        List<List<Double>> mws = new ArrayList<>();
        List<List<Double>> centers = new ArrayList<>();
        int kwIdx = 0;
        Map<CWord, String> kwColor = new LinkedHashMap<>();
        for (CWord cw : g.words) {
            if (cw.keyword) {
                String c = tpl.altKw && (kwIdx++ % 2 == 1) ? hi : hi2;
                kwColor.put(cw, c);
            }
        }
        for (int li = 0; li < lines.size(); li++) {
            List<CWord> line = lines.get(li);
            List<Double> lineMw = new ArrayList<>();
            double lineW = 0;
            for (CWord cw : line) {
                double mw = metrics.width(tpl.font, tpl.bold, size, cw.display, size * tpl.spacing);
                lineMw.add(mw);
                lineW += mw + space;
            }
            lineW = Math.max(0, lineW - space);
            double x = W / 2.0 - lineW / 2.0;
            List<Double> lineCenters = new ArrayList<>();
            for (double mw : lineMw) {
                lineCenters.add(x + mw / 2.0);
                x += mw + space;
            }
            mws.add(lineMw);
            centers.add(lineCenters);
        }

        // Clean pill behind the whole group.
        if (tpl.pill) {
            double pillW = Math.max(maxLineWidth(metrics, lines, tpl, size, space) + size * 1.2, size);
            double pillH = lines.size() * lh + size * 0.55;
            double firstY = cyAdj - (lines.size() - 1) * lh / 2.0;
            double top = firstY - lh / 2.0 - size * 0.28;
            String path = roundedRectPath((W - pillW) / 2.0, top, pillW, pillH, size * 0.35);
            shapeEvent(ass, 0, gs, ge, path, "#000000", "61", 0);
        }

        // Emoji above the line (first emoji word in group).
        int emojiIndex = -1;
        for (int i = 0; i < g.words.size(); i++) {
            if (g.words.get(i).emoji != null) { emojiIndex = i; break; }
        }
        double emojiX = W / 2.0;
        double emojiY = cyAdj - (lines.size() - 1) * lh / 2.0 - lh * 0.55 - size * 0.95;
        if (emojiIndex >= 0) {
            CWord em = g.words.get(emojiIndex);
            double es = Math.max(gs, em.start - clipStart - 0.05);
            if (es < ge) {
                addEmojiCueAndMaybeDialogue(ass, em, es, ge, emojiX, emojiY, size,
                    emojiCues, emojiAsOverlay, fontScales);
            }
        }

        int wi = 0;
        for (int li = 0; li < lines.size(); li++) {
            List<CWord> line = lines.get(li);
            double yBase = cyAdj - (lines.size() - 1) * lh / 2.0 + li * lh;
            for (int k = 0; k < line.size(); k++, wi++) {
                CWord cw = line.get(k);
                double x = centers.get(li).get(k);
                double[] tp = tiltPoint(x, yBase, W / 2.0, cyAdj, tiltRad);
                double tx = tp[0], ty = tp[1];
                double ws = Math.max(gs, cw.start - clipStart);
                double we = Math.min(ge, Math.max(ws + 0.08, cw.end - clipStart));
                double activeStart = Math.max(gs, ws);
                double activeEnd = Math.min(ge, we);
                String baseColor = cw.keyword ? kwColor.getOrDefault(cw, hi2) : fg;
                String activeColor = cw.keyword ? kwColor.getOrDefault(cw, hi2)
                    : (tpl.activeColor ? hi : (tpl.box ? hi : baseColor));
                boolean hasActive = tpl.box || tpl.activeColor || tpl.activeScale > 0;
                double baseScale = cw.keyword && tpl.kwScale > 0 ? 1.0 + tpl.kwScale : 1.0;

                if (tpl.reveal) {
                    // Cinema: words appear as they are spoken with a pop-in.
                    double start = ws;
                    if (start < ge) {
                        double bs = baseScale;
                        String tags = baseTags(tx, ty, tiltDeg, tpl, size,
                            scaleChainTags(u -> bs * (0.5 + 0.5 * easeOutBack(u)), 180)
                                + "\\fad(80,0)\\1c" + assColourBgr(baseColor));
                        emitWord(ass, 2, start, ge, tags, cw.display);
                    }
                    continue;
                }

                // Marker underline for spoken keywords (Canvas draws it from word start).
                if (tpl.underline && cw.keyword && ws < ge) {
                    double mw = mws.get(li).get(k);
                    String path = markerUnderlinePath(tx - mw / 2.0, ty + size * 0.55, mw, size * 0.11, size * 0.06);
                    shapeEvent(ass, 0, Math.max(gs, ws), ge, path, hi2, "00", 0);
                }

                if (!hasActive) {
                    if (tpl.dim && ws > gs) {
                        emitWordSegment(ass, 1, gs, Math.min(ws, ge), cw.display, tx, ty, tiltDeg,
                            tpl, size, gs, ge, baseScale, 0, baseColor, true, false);
                        emitWordSegment(ass, 2, Math.min(ws, ge), ge, cw.display, tx, ty, tiltDeg,
                            tpl, size, gs, ge, baseScale, 0, baseColor, false, false);
                    } else {
                        emitWordSegment(ass, 2, gs, ge, cw.display, tx, ty, tiltDeg,
                            tpl, size, gs, ge, baseScale, 0, baseColor, false, false);
                    }
                    if (tpl.glow && cw.keyword) {
                        emitGlow(ass, cw.display, tx, ty, tiltDeg, tpl, size, gs, ge,
                            baseScale, baseScale, baseColor, hi2);
                    }
                    continue;
                }

                // Pre-active segment.
                if (activeStart > gs + 0.01) {
                    if (tpl.dim) {
                        emitWordSegment(ass, 1, gs, activeStart, cw.display, tx, ty, tiltDeg,
                            tpl, size, gs, ge, baseScale, 0, baseColor, true, false);
                    } else {
                        emitWordSegment(ass, 2, gs, activeStart, cw.display, tx, ty, tiltDeg,
                            tpl, size, gs, ge, baseScale, 0, baseColor, false, false);
                    }
                }
                if (activeEnd > activeStart) {
                    double targetScale = baseScale * (1.0 + tpl.activeScale);
                    boolean box = tpl.box;
                    String activeCol = box ? (cw.keyword ? hi2 : hi) : activeColor;
                    if (tpl.glow && !cw.keyword) {
                        emitGlow(ass, cw.display, tx, ty, tiltDeg, tpl, size, activeStart, activeEnd,
                            baseScale, targetScale, activeCol, hi2);
                    }
                    if (box) {
                        // Highlighter active word: rounded, slightly tilted box behind black text
                        // (Canvas draws the box per active word, not around the whole line).
                        double mw = mws.get(li).get(k);
                        double bw = mw + size * 0.4;
                        double bh = size * 1.22;
                        String path = roundedRectPathRotated(tx, ty, bw, bh, size * 0.18, -0.03);
                        shapeEvent(ass, 0, activeStart, activeEnd, path, activeCol, "00", 0);
                        emitWordSegment(ass, 2, activeStart, activeEnd, cw.display, tx, ty, tiltDeg,
                            tpl, size, gs, ge, baseScale, targetScale, "#000000", false, false);
                    } else {
                        emitWordSegment(ass, 2, activeStart, activeEnd, cw.display, tx, ty, tiltDeg,
                            tpl, size, gs, ge, baseScale, targetScale, activeCol, false, false);
                    }
                }
                // Post-active segment.
                if (ge > activeEnd + 0.01) {
                    emitWordSegment(ass, 2, activeEnd, ge, cw.display, tx, ty, tiltDeg,
                        tpl, size, gs, ge, baseScale, 0, baseColor, false, false);
                }
                // Neon glow for keyword words across the whole group lifetime.
                if (tpl.glow && cw.keyword) {
                    emitGlow(ass, cw.display, tx, ty, tiltDeg, tpl, size, gs, ge,
                        baseScale, baseScale, baseColor, hi2);
                }
            }
        }
    }

    private static void emitWordSegment(StringBuilder ass, int layer, double start, double end,
                                        String text, double x, double y, double tiltDeg,
                                        Tpl tpl, int size, double gs, double ge,
                                        double baseScale, double targetScale, String color,
                                        boolean dim, boolean activeBox) {
        if (end <= start + 0.01) return;
        boolean atGroupStart = Math.abs(start - gs) < 0.02;
        boolean popEntry = atGroupStart && "pop".equals(tpl.entry);
        boolean fadeEntry = atGroupStart && "fade".equals(tpl.entry);
        boolean slideEntry = atGroupStart && "slide".equals(tpl.entry);
        boolean activePop = targetScale > 0 && Math.abs(targetScale - baseScale) > 1e-4;
        StringBuilder tags = new StringBuilder("{");
        tags.append("\\an5");
        if (slideEntry) {
            int dy = (int) Math.round(size * 0.6);
            tags.append("\\move(").append(Math.round(x)).append(",").append(Math.round(y + dy))
                .append(",").append(Math.round(x)).append(",").append(Math.round(y)).append(",0,220)");
        } else {
            tags.append("\\pos(").append(Math.round(x)).append(",").append(Math.round(y)).append(")");
        }
        if (Math.abs(tiltDeg) > 0.01) tags.append("\\frz").append(fmt1(tiltDeg));
        if (tpl.spacing > 0) tags.append("\\fsp").append(Math.round(size * tpl.spacing));
        if (popEntry || activePop) {
            double bs = baseScale;
            double activeAmt = activePop ? Math.max(0, targetScale / baseScale - 1.0) : 0.0;
            int dur = popEntry ? 220 : 160;
            tags.append(scaleChainTags(u -> {
                double b = easeOutBack(u);
                double entry = popEntry ? (0.75 + 0.25 * b) : 1.0;
                double active = activePop ? (1.0 + activeAmt * b) : 1.0;
                return bs * entry * active;
            }, dur));
        } else if (Math.abs(baseScale - 1.0) > 1e-4) {
            int pct = (int) Math.round(baseScale * 100);
            tags.append("\\fscx").append(pct).append("\\fscy").append(pct);
        }
        if (fadeEntry) tags.append("\\fad(150,0)");
        if (slideEntry) tags.append("\\fad(160,0)");
        if (dim) tags.append("\\1a&H8C&\\3a&H8C&\\4a&H8C&");
        if (activeBox) {
            // Highlighter: active word gets a box in OutlineColour and black text.
            String boxColor = color;
            tags.append("\\3c").append(assColourBgr(boxColor))
                .append("\\1c").append(assColourBgr("#000000"))
                .append("\\bord").append(Math.max(2, Math.round(size * 0.28)))
                .append("\\shad0");
            tags.append("}");
            ass.append("Dialogue: 2,").append(assTime(start)).append(",").append(assTime(end))
               .append(",Box,,0,0,0,,").append(tags).append(escapeAss(text)).append("\n");
            return;
        }
        tags.append("\\1c").append(assColourBgr(color)).append("}");
        ass.append("Dialogue: ").append(layer).append(",").append(assTime(start)).append(",").append(assTime(end))
           .append(",Caption,,0,0,0,,").append(tags).append(escapeAss(text)).append("\n");
    }

    private static void emitGlow(StringBuilder ass, String text, double x, double y,
                                 double tiltDeg, Tpl tpl, int size,
                                 double start, double end, double startScale, double endScale,
                                 String hi, String hi2) {
        if (end <= start + 0.01) return;
        if (startScale <= 0) startScale = 1;
        if (endScale <= 0) endScale = startScale;
        String glowColor = hi == null || hi.isEmpty() ? hi2 : hi;
        StringBuilder tags = new StringBuilder("{");
        tags.append("\\an5\\pos(").append(Math.round(x)).append(",").append(Math.round(y)).append(")");
        if (Math.abs(tiltDeg) > 0.01) tags.append("\\frz").append(fmt1(tiltDeg));
        if (tpl.spacing > 0) tags.append("\\fsp").append(Math.round(size * tpl.spacing));
        if (Math.abs(endScale - startScale) > 1e-4) {
            double ratio = endScale / Math.max(0.01, startScale);
            double ss = startScale;
            tags.append(scaleChainTags(u -> ss * (1.0 + (ratio - 1.0) * easeOutBack(u)), 160));
        } else if (Math.abs(startScale - 1.0) > 1e-4) {
            int sPct = (int) Math.round(startScale * 100);
            tags.append("\\fscx").append(sPct).append("\\fscy").append(sPct);
        }
        tags.append("\\1c").append(assColourBgr(glowColor))
            .append("\\3c").append(assColourBgr(glowColor))
            .append("\\bord").append(Math.max(3, Math.round(size * 0.24)))
            .append("\\blur").append(Math.max(2, Math.round(size * 0.35)))
            .append("\\shad0\\1a&H40&\\3a&H50&");
        tags.append("}");
        ass.append("Dialogue: 1,").append(assTime(start)).append(",").append(assTime(end))
           .append(",Caption,,0,0,0,,").append(tags).append(escapeAss(text)).append("\n");
    }

    private static String baseTags(double x, double y, double tiltDeg, Tpl tpl, int size, String extra) {
        StringBuilder tags = new StringBuilder("{");
        tags.append("\\an5\\pos(").append(Math.round(x)).append(",").append(Math.round(y)).append(")");
        if (Math.abs(tiltDeg) > 0.01) tags.append("\\frz").append(fmt1(tiltDeg));
        if (tpl.spacing > 0) tags.append("\\fsp").append(Math.round(size * tpl.spacing));
        tags.append(extra).append("}");
        return tags.toString();
    }

    private static void emitWord(StringBuilder ass, int layer, double start, double end,
                                 String tags, String display) {
        ass.append("Dialogue: ").append(layer).append(",").append(assTime(start)).append(",")
           .append(assTime(end)).append(",Caption,,0,0,0,,").append(tags)
           .append(escapeAss(display)).append("\n");
    }

    private static void emitEmoji(StringBuilder ass, int W, int size, int lh, Group g,
                                  double gs, double ge, double cyAdj, int lineCount,
                                  Tpl tpl, double clipStart,
                                  List<EmojiCue> emojiCues, boolean emojiAsOverlay,
                                  Map<String, Double> fontScales) {
        int emojiIndex = -1;
        for (int i = 0; i < g.words.size(); i++) {
            if (g.words.get(i).emoji != null) { emojiIndex = i; break; }
        }
        if (emojiIndex < 0) return;
        CWord em = g.words.get(emojiIndex);
        double es = Math.max(gs, em.start - clipStart - 0.05);
        if (es >= ge) return;
        double emojiX = W / 2.0;
        double emojiY = cyAdj - (lineCount - 1) * lh / 2.0 - lh * 0.55 - size * 0.95;
        addEmojiCueAndMaybeDialogue(ass, em, es, ge, emojiX, emojiY, size,
            emojiCues, emojiAsOverlay, fontScales);
    }

    private static void addEmojiCueAndMaybeDialogue(StringBuilder ass, CWord em,
                                                    double es, double ge,
                                                    double emojiX, double emojiY, int size,
                                                    List<EmojiCue> emojiCues,
                                                    boolean emojiAsOverlay,
                                                    Map<String, Double> fontScales) {
        if (emojiCues != null) {
            emojiCues.add(new EmojiCue(em.emoji, es, ge,
                (int) Math.round(emojiX), (int) Math.round(emojiY),
                Math.max(10, (int) Math.round(size * 1.5))));
        }
        if (emojiAsOverlay) return;
        String tags = "{\\an5\\pos(" + (int) Math.round(emojiX) + "," + (int) Math.round(emojiY)
            + ")\\fnSegoe UI Emoji\\fs" + assFontSize((int) Math.round(size * 1.6), "Segoe UI Emoji", fontScales)
            + "\\bord0\\shad0"
            + scaleChainTags(u -> Math.max(0.05, easeOutBack(u)), 300)
            + "\\frz-4\\fad(80,0)}";
        ass.append("Dialogue: 3,").append(assTime(es)).append(",").append(assTime(ge))
           .append(",Caption,,0,0,0,,").append(tags).append(escapeAss(em.emoji)).append("\n");
    }

    /**
     * FFmpeg/libass (DirectWrite/GDI on Windows) renders each TTF at a
     * font-specific fraction of the ASS style Fontsize (measured by rendering
     * "WELCOME" with our bundled fonts and comparing glyph bounds to the font's
     * design metrics). Map each bundled family's scale back to 1.0 so native
     * glyph advances and heights match the Canvas font size.
     */
    private static final Map<String, Double> NATIVE_FONT_SCALE = Map.ofEntries(
        Map.entry(NativeFonts.ANTON, 0.577),
        Map.entry(NativeFonts.ARCHIVO_BLACK, 0.743),
        Map.entry(NativeFonts.BANGERS, 0.568),
        Map.entry(NativeFonts.BEBAS_NEUE, 0.775),
        Map.entry(NativeFonts.FIGTREE, 0.837),
        Map.entry(NativeFonts.LUCKIEST_GUY, 0.815),
        Map.entry(NativeFonts.MONTSERRAT_BLACK, 0.641),
        Map.entry(NativeFonts.MONTSERRAT_EXTRABOLD, 0.643),
        Map.entry(NativeFonts.PERMANENT_MARKER, 0.706),
        Map.entry(NativeFonts.POPPINS_BOLD, 0.570),
        Map.entry(NativeFonts.POPPINS_EXTRABOLD, 0.567),
        Map.entry("Segoe UI Emoji", 0.75)
    );

    public static Map<String, Double> defaultFontScales() {
        return NATIVE_FONT_SCALE;
    }

    private static int assFontSize(int canvasSize, String font, Map<String, Double> fontScales) {
        double scale = NATIVE_FONT_SCALE.getOrDefault(font == null ? "" : font, 0.70);
        if (fontScales != null && font != null) {
            Double calibrated = fontScales.get(font);
            if (calibrated != null && calibrated > 0.05) scale = calibrated;
        }
        return Math.max(8, (int) Math.round(canvasSize / scale));
    }

    private static double easeOutBack(double x) {
        double t = Math.max(0, Math.min(1, x));
        double c1 = 1.70158, c3 = c1 + 1;
        return 1 + c3 * Math.pow(t - 1, 3) + c1 * Math.pow(t - 1, 2);
    }

    /**
     * Builds a multi-\t ASS scale animation sampled from {@code fn(x)} at
     * x=0,0.2,0.4,0.6,0.8,1. libass runs multiple sequential \t transforms,
     * giving easeOutBack overshoot instead of a linear ramp.
     */
    private static String scaleChainTags(DoubleUnaryOperator fn, int durationMs) {
        double[] xs = {0.0, 0.2, 0.4, 0.6, 0.8, 1.0};
        int[] pcts = new int[xs.length];
        for (int i = 0; i < xs.length; i++) {
            pcts[i] = Math.max(1, (int) Math.round(fn.applyAsDouble(xs[i]) * 100));
        }
        StringBuilder sb = new StringBuilder();
        sb.append("\\fscx").append(pcts[0]).append("\\fscy").append(pcts[0]);
        for (int i = 1; i < xs.length; i++) {
            if (pcts[i] == pcts[i - 1]) continue;
            int t0 = (int) Math.round(xs[i - 1] * durationMs);
            int t1 = (int) Math.round(xs[i] * durationMs);
            sb.append("\\t(").append(t0).append(",").append(t1)
              .append(",\\fscx").append(pcts[i]).append("\\fscy").append(pcts[i]).append(")");
        }
        return sb.toString();
    }

    private static double clampY(double posY, int lines, double lineHeight, int H, int marginV) {
        return clampBlockY(posY, lines, lineHeight, H, marginV);
    }

    private static double clampBlockY(double cy, int lines, double lineHeight, int H, int marginV) {
        double blockH = Math.max(1, lines) * lineHeight;
        double top = cy - blockH / 2.0;
        double bottom = cy + blockH / 2.0;
        double minY = marginV + blockH / 2.0;
        double maxY = H - marginV - blockH / 2.0;
        if (minY > maxY) return H / 2.0;
        return Math.max(minY, Math.min(maxY, cy));
    }

    private static double[] tiltPoint(double x, double y, double cx, double cy, double rad) {
        if (rad == 0) return new double[]{x, y};
        double dx = x - cx, dy = y - cy;
        double cos = Math.cos(rad), sin = Math.sin(rad);
        return new double[]{cx + dx * cos - dy * sin, cy + dx * sin + dy * cos};
    }

    private static List<List<CWord>> layoutLines(TextMetrics metrics, List<CWord> words, Tpl tpl,
                                                 int size, double space, double maxW) {
        List<List<CWord>> lines = new ArrayList<>();
        List<CWord> line = new ArrayList<>();
        double lw = 0;
        for (CWord cw : words) {
            double mw = metrics.width(tpl.font, tpl.bold, size, cw.display, size * tpl.spacing);
            if (lw + mw > maxW && !line.isEmpty()) {
                lines.add(line);
                line = new ArrayList<>();
                lw = 0;
            }
            line.add(cw);
            lw += mw + space;
        }
        if (!line.isEmpty()) lines.add(line);
        return lines;
    }

    private static double maxLineWidth(TextMetrics metrics, List<List<CWord>> lines, Tpl tpl,
                                       int size, double space) {
        double max = 0;
        for (List<CWord> line : lines) {
            double w = 0;
            for (CWord cw : line) {
                w += metrics.width(tpl.font, tpl.bold, size, cw.display, size * tpl.spacing) + space;
            }
            max = Math.max(max, Math.max(0, w - space));
        }
        return max;
    }

    private static List<String> wrapText(TextMetrics metrics, String font, boolean bold, int size,
                                         String text, double maxW, double spacing) {
        String[] words = text.split("\\s+");
        List<String> lines = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String w : words) {
            if (w.isEmpty()) continue;
            String test = cur.length() == 0 ? w : cur + " " + w;
            if (metrics.width(font, bold, size, test, spacing) > maxW && cur.length() > 0) {
                lines.add(cur.toString());
                cur = new StringBuilder(w);
            } else {
                cur = new StringBuilder(test);
            }
        }
        if (cur.length() > 0) lines.add(cur.toString());
        if (lines.isEmpty()) lines.add(text);
        return lines;
    }

    private static List<Group> groupWords(List<CWord> words, int per) {
        List<Group> groups = new ArrayList<>();
        int limit = Math.max(1, per);
        int i = 0;
        while (i < words.size()) {
            Group g = new Group(groups.size());
            while (i < words.size()) {
                CWord cw = words.get(i);
                g.words.add(cw);
                i++;
                if (g.words.size() >= limit) break;
                boolean punct = cw.raw.matches(".*[.!?,]$");
                if (punct && g.words.size() >= Math.min(2, limit)) break;
                if (i < words.size() && words.get(i).start - cw.end > 0.6) break;
            }
            if (!g.words.isEmpty()) groups.add(g);
        }
        return groups;
    }

    private static String buildSrt(List<Group> groups, double clipStart, double clipEnd) {
        StringBuilder sb = new StringBuilder();
        int idx = 0;
        for (Group g : groups) {
            double gs = Math.max(0, g.showStart);
            double ge = Math.min(Math.max(0.1, clipEnd - clipStart), g.showEnd);
            if (ge <= gs) continue;
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < g.words.size(); i++) {
                if (i > 0) line.append(' ');
                line.append(g.words.get(i).display);
            }
            idx++;
            sb.append(idx).append("\n");
            sb.append(srtTime(gs)).append(" --> ").append(srtTime(ge)).append("\n");
            sb.append(line.toString().trim()).append("\n\n");
        }
        return sb.toString();
    }

    private static void shapeEvent(StringBuilder ass, int layer, double start, double end,
                                   String path, String colorHex, String alphaHex, int fadeOutMs) {
        if (end <= start + 0.01 || path == null || path.isBlank()) return;
        StringBuilder tags = new StringBuilder("{");
        tags.append("\\an7\\pos(0,0)\\p1\\bord0\\shad0");
        tags.append("\\1c").append(assColourBgr(colorHex));
        if (!"00".equals(alphaHex)) tags.append("\\1a&H").append(alphaHex).append("&");
        if (fadeOutMs > 0) tags.append("\\fad(0,").append(fadeOutMs).append(")");
        tags.append("}");
        ass.append("Dialogue: ").append(layer).append(",").append(assTime(start)).append(",")
           .append(assTime(end)).append(",Caption,,0,0,0,,").append(tags).append(path).append("\n");
    }

    private static String roundedRectPath(double x, double y, double w, double h, double r) {
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2.0));
        double k = r * 0.5522847498;
        StringBuilder p = new StringBuilder();
        p.append("m ").append(i(x + r)).append(" ").append(i(y)).append(" ");
        p.append("l ").append(i(x + w - r)).append(" ").append(i(y)).append(" ");
        p.append("b ").append(i(x + w - r + k)).append(" ").append(i(y)).append(" ")
            .append(i(x + w)).append(" ").append(i(y + r - k)).append(" ")
            .append(i(x + w)).append(" ").append(i(y + r)).append(" ");
        p.append("l ").append(i(x + w)).append(" ").append(i(y + h - r)).append(" ");
        p.append("b ").append(i(x + w)).append(" ").append(i(y + h - r + k)).append(" ")
            .append(i(x + w - r + k)).append(" ").append(i(y + h)).append(" ")
            .append(i(x + w - r)).append(" ").append(i(y + h)).append(" ");
        p.append("l ").append(i(x + r)).append(" ").append(i(y + h)).append(" ");
        p.append("b ").append(i(x + r - k)).append(" ").append(i(y + h)).append(" ")
            .append(i(x)).append(" ").append(i(y + h - r + k)).append(" ")
            .append(i(x)).append(" ").append(i(y + h - r)).append(" ");
        p.append("l ").append(i(x)).append(" ").append(i(y + r)).append(" ");
        p.append("b ").append(i(x)).append(" ").append(i(y + r - k)).append(" ")
            .append(i(x + r - k)).append(" ").append(i(y)).append(" ")
            .append(i(x + r)).append(" ").append(i(y)).append(" ");
        return p.toString().trim();
    }

    private static String roundedRectPathRotated(double cx, double cy, double w, double h,
                                                 double r, double radians) {
        double rw = Math.max(1, w / 2.0), rh = Math.max(1, h / 2.0);
        r = Math.max(0, Math.min(r, Math.min(rw, rh)));
        double cos = Math.cos(radians), sin = Math.sin(radians);
        List<double[]> pts = new ArrayList<>();
        // four corner arcs, sampled with 5 points each
        double[][] corners = {
            {rw - r, -(rh - r), -Math.PI / 2, 0},
            {rw - r, rh - r, 0, Math.PI / 2},
            {-(rw - r), rh - r, Math.PI / 2, Math.PI},
            {-(rw - r), -(rh - r), Math.PI, 3 * Math.PI / 2}
        };
        for (double[] c : corners) {
            for (int s = 0; s <= 5; s++) {
                double a = c[2] + (c[3] - c[2]) * s / 5.0;
                double px = c[0] + Math.cos(a) * r;
                double py = c[1] + Math.sin(a) * r;
                pts.add(new double[]{cx + px * cos - py * sin, cy + px * sin + py * cos});
            }
        }
        StringBuilder p = new StringBuilder();
        for (int i = 0; i < pts.size(); i++) {
            p.append(i == 0 ? "m " : " l ").append(i(pts.get(i)[0])).append(" ").append(i(pts.get(i)[1]));
        }
        return p.toString().trim();
    }

    private static String markerUnderlinePath(double x0, double y0, double w, double thick, double wobble) {
        StringBuilder p = new StringBuilder();
        int steps = 12;
        double topY = y0 - thick / 2.0;
        // upper edge left->right
        p.append("m ").append(i(x0)).append(" ").append(i(topY));
        for (int s = 1; s <= steps; s++) {
            double xx = x0 + w * s / steps;
            double yy = topY + Math.sin(s * 1.3) * wobble;
            p.append(" l ").append(i(xx)).append(" ").append(i(yy));
        }
        // lower edge right->left
        for (int s = steps; s >= 0; s--) {
            double xx = x0 + w * s / steps;
            double yy = topY + thick + Math.sin(s * 1.3) * wobble;
            p.append(" l ").append(i(xx)).append(" ").append(i(yy));
        }
        return p.toString().trim();
    }

    private static int i(double v) {
        return (int) Math.round(v);
    }

    private static String fmt1(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static void appendStyle(StringBuilder ass, String name, String font, int size,
                                    String primary, String secondary, String outlineColour, String backColour,
                                    boolean bold, boolean underline, int borderStyle, int outline, int shadow,
                                    int alignment, int marginL, int marginR, int marginV) {
        ass.append("Style: ").append(name).append(",").append(font).append(",").append(size).append(",")
           .append(primary).append(",").append(secondary).append(",").append(outlineColour).append(",")
           .append(backColour).append(",").append(bold ? -1 : 0).append(",0,")
           .append(underline ? -1 : 0).append(",0,100,100,0,0,").append(borderStyle).append(",")
           .append(outline).append(",").append(shadow).append(",").append(alignment).append(",")
           .append(marginL).append(",").append(marginR).append(",").append(marginV).append(",1\n");
    }

    /** Converts #rrggbb or #rgb to ASS &HAABBGGRR. */
    public static String assColour(String hex, String alphaHex) {
        String h = hex == null ? "#ffffff" : hex.trim();
        if (!h.startsWith("#")) h = "#ffffff";
        h = h.substring(1);
        if (h.length() == 3) {
            h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
        }
        if (h.length() != 6) h = "ffffff";
        h = h.toUpperCase(Locale.ROOT);
        String r = h.substring(0, 2), g = h.substring(2, 4), b = h.substring(4, 6);
        return "&H" + alphaHex.toUpperCase(Locale.ROOT) + b + g + r;
    }

    /** Returns the &HBBGGRR& part used inline with \\1c / \\c. */
    public static String assColourBgr(String hex) {
        return assColour(hex, "00") + "&"; // &HBBGGRR&
    }

    private static String validColor(String candidate, String fallback) {
        if (candidate == null) return fallback;
        String c = candidate.trim();
        if (c.matches("#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})")) return c;
        return fallback;
    }

    public static String normalizeWord(String w) {
        if (w == null) return "";
        return w.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}']", "");
    }

    private static String escapeAss(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("{", "(")
                .replace("}", ")")
                .replace("\r", "")
                .replace("\n", "\\N");
    }

    public static String assTime(double seconds) {
        double s = Math.max(0, seconds);
        int h = (int) (s / 3600);
        int m = (int) ((s % 3600) / 60);
        double sec = s % 60;
        return String.format(Locale.ROOT, "%d:%02d:%05.2f", h, m, sec);
    }

    public static String srtTime(double seconds) {
        double s = Math.max(0, seconds);
        int h = (int) (s / 3600);
        int m = (int) ((s % 3600) / 60);
        int sec = (int) (s % 60);
        int ms = (int) Math.round((s - Math.floor(s)) * 1000);
        if (ms >= 1000) { sec++; ms = 0; }
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", h, m, sec, ms);
    }
}
