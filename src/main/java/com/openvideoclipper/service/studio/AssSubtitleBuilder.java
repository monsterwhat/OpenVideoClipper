package com.openvideoclipper.service.studio;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates ASS subtitle files (libass) and SRT sidecars from OVC word
 * timestamps. Caption template behaviour is adapted from Clipmint (MIT,
 * (c) 2026 Bennett Church) and mapped onto libass styles/override tags.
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
    }

    public record Result(String ass, String srt, int captionGroups) {}

    private static class Tpl {
        final String key, name, font;
        final int per;
        final boolean upper, box, glow, wipe, underline, pill, reveal, dim;
        final double scale;
        final int outline;
        final double shadow;
        final String hi, hi2;
        final boolean boxTextBlack;

        Tpl(String key, String name, String font, int per, boolean upper, int outline, double shadow,
            double scale, boolean box, boolean glow, boolean wipe, boolean underline, boolean pill,
            boolean reveal, boolean dim, String hi, String hi2, boolean boxTextBlack) {
            this.key = key; this.name = name; this.font = font; this.per = per; this.upper = upper;
            this.outline = outline; this.shadow = shadow; this.scale = scale; this.box = box;
            this.glow = glow; this.wipe = wipe; this.underline = underline; this.pill = pill;
            this.reveal = reveal; this.dim = dim; this.hi = hi; this.hi2 = hi2;
            this.boxTextBlack = boxTextBlack;
        }
    }

    private static final Map<String, Tpl> TEMPLATES = new LinkedHashMap<>();
    static {
        TEMPLATES.put("hustle", new Tpl("hustle", "Hustle", "Arial Black", 3, true, 6, 2, 1.0,
            false, false, true, false, false, false, false, "#ffd600", "#2bff88", false));
        TEMPLATES.put("bounce", new Tpl("bounce", "Bounce", "Impact", 2, true, 8, 3, 1.12,
            false, false, true, false, false, false, false, "#ffe600", "#39ff6a", false));
        TEMPLATES.put("highlight", new Tpl("highlight", "Highlighter", "Arial Black", 3, true, 4, 0, 1.0,
            true, false, false, false, false, false, false, "#a6ff00", "#ff6a3d", true));
        TEMPLATES.put("neon", new Tpl("neon", "Neon", "Segoe UI", 3, false, 5, 0, 1.0,
            false, true, true, false, false, false, false, "#00e5ff", "#ff3df0", false));
        TEMPLATES.put("deepdive", new Tpl("deepdive", "Deep Dive", "Segoe UI", 6, false, 4, 2, 0.86,
            false, false, true, false, false, false, true, "#6ef3ff", "#ffd23f", false));
        TEMPLATES.put("karaoke", new Tpl("karaoke", "Karaoke", "Arial", 5, false, 5, 1, 0.9,
            false, false, true, false, false, false, false, "#19e08a", "#ffd23f", false));
        TEMPLATES.put("cinema", new Tpl("cinema", "Cinema", "Impact", 3, true, 3, 3, 1.35,
            false, false, false, false, false, true, false, "#ffcc33", "#ff5a36", false));
        TEMPLATES.put("marker", new Tpl("marker", "Marker", "Comic Sans MS", 3, false, 4, 1, 1.0,
            false, false, false, true, false, false, false, "#ffe14d", "#ff4d6d", false));
        TEMPLATES.put("clean", new Tpl("clean", "Clean", "Segoe UI", 7, false, 10, 0, 0.78,
            false, false, true, false, true, false, false, "#ffe14d", "#7dffb2", false));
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

    private record Group(double start, double end, List<Word> words) {}

    public static Result build(int width, int height, double clipStart, double clipEnd,
                               List<Word> words, Options opt) {
        if (opt == null) opt = new Options();
        Tpl tpl = TEMPLATES.getOrDefault(opt.template == null ? "hustle" : opt.template.toLowerCase(Locale.ROOT),
            TEMPLATES.get("hustle"));
        double outDur = Math.max(0.1, clipEnd - clipStart);
        boolean upper = opt.upper != null ? opt.upper : tpl.upper;
        String hi = validColor(opt.hi, tpl.hi);
        String hi2 = validColor(opt.hi2, tpl.hi2);
        String fg = validColor(opt.fg, "#ffffff");
        int fontSize = (int) Math.max(24, Math.min(height * 0.2, Math.min(width, height) * 0.072 * tpl.scale * (opt.size / 100.0)));
        int marginH = (int) Math.max(20, width * 0.05);

        List<Word> clipWords = new ArrayList<>();
        if (words != null) {
            for (int i = 0; i < words.size(); i++) {
                Word w = words.get(i);
                double mid = (w.start() + w.end()) / 2.0;
                if (mid < clipStart - 0.05 || mid > clipEnd + 0.05) continue;
                String editKey = String.valueOf(w.globalIndex() >= 0 ? w.globalIndex() : i);
                String text = opt.wordEdits != null && opt.wordEdits.containsKey(editKey)
                    ? opt.wordEdits.get(editKey) : w.word();
                if (text == null || text.isBlank()) continue;
                clipWords.add(new Word(text, w.start(), w.end(), w.globalIndex()));
            }
        }
        List<Group> groups = groupWords(clipWords, clipStart, clipEnd, tpl.per);

        StringBuilder ass = new StringBuilder();
        ass.append("[Script Info]\n");
        ass.append("ScriptType: v4.00+\n");
        ass.append("PlayResX: ").append(width).append("\n");
        ass.append("PlayResY: ").append(height).append("\n");
        ass.append("WrapStyle: 0\n");
        ass.append("ScaledBorderAndShadow: yes\n\n");
        ass.append("[V4+ Styles]\n");
        ass.append("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, ")
           .append("Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, ")
           .append("Alignment, MarginL, MarginR, MarginV, Encoding\n");

        String primary = tpl.wipe ? hi : fg;
        if (tpl.boxTextBlack) primary = "#000000";
        String secondary = tpl.wipe ? fg : primary;
        String outlineColour = tpl.glow ? hi : (tpl.box ? (opt.hi != null ? hi : tpl.hi) : "#000000");
        if (tpl.pill) outlineColour = "#000000";
        String outline = assColour(outlineColour, tpl.pill ? "70" : "00");
        int borderStyle = (tpl.box || tpl.pill) ? 3 : 1;
        int outlinePx = (tpl.box || tpl.pill) ? (int) Math.round(fontSize * 0.32) : Math.max(2, tpl.outline);
        int shadowPx = (int) Math.round(tpl.shadow * 10);
        if (tpl.glow) { outlinePx = Math.max(3, tpl.outline); shadowPx = 0; }

        appendStyle(ass, "Caption", tpl.font, fontSize,
            assColour(primary, "00"), assColour(secondary, "00"), outline, "&H80000000",
            !tpl.glow, tpl.underline, borderStyle, outlinePx, shadowPx, 5, marginH);
        appendStyle(ass, "Hook", "Arial Black", (int) Math.round(fontSize * 1.05),
            assColour("#ffffff", "00"), assColour("#ffffff", "00"), assColour(hi, "00"), "&H80000000",
            true, false, 3, (int) Math.round(fontSize * 0.28), 0, 8, marginH);
        appendStyle(ass, "CTA", "Arial Black", (int) Math.round(fontSize * 0.72),
            assColour("#0b0b0b", "00"), assColour("#0b0b0b", "00"), assColour(validColor(opt.ctaColor, hi), "00"),
            "&H80000000", true, false, 3, (int) Math.round(fontSize * 0.26), 0, 2, marginH);
        ass.append("\n[Events]\n");
        ass.append("Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n");

        int posY = (int) Math.round(height * (Math.max(10, Math.min(95, opt.pos)) / 100.0));
        int cx = width / 2;

        // Hook title (first 3.2s max)
        if (opt.hook && opt.hookText != null && !opt.hookText.isBlank()) {
            double hookEnd = Math.min(outDur, 3.2);
            String hookTxt = escapeAss(opt.hookText.trim().toUpperCase(Locale.ROOT));
            ass.append("Dialogue: 0,").append(assTime(0)).append(",").append(assTime(hookEnd))
               .append(",Hook,,0,0,0,,{\\an8\\pos(").append(cx).append(",")
               .append((int) Math.round(height * 0.10)).append(")\\fad(140,180)\\fscx88\\fscy88\\t(0,140,\\fscx100\\fscy100)}")
               .append(hookTxt).append("\n");
        }

        // CTA (last 2.4s)
        if (opt.cta && opt.ctaText != null && !opt.ctaText.isBlank() && outDur > 0.5) {
            double ctaStart = Math.max(0, outDur - 2.4);
            String ctaTxt = escapeAss(opt.ctaText.trim());
            ass.append("Dialogue: 0,").append(assTime(ctaStart)).append(",").append(assTime(outDur))
               .append(",CTA,,0,0,0,,{\\an2\\pos(").append(cx).append(",")
               .append((int) Math.round(height * 0.86)).append(")\\fad(160,120)\\fscx80\\fscy80\\t(0,160,\\fscx100\\fscy100)}")
               .append(ctaTxt).append("\n");
        }

        // Caption groups
        String mainFont = tpl.font;
        for (Group g : groups) {
            double gs = Math.max(0, g.start - clipStart);
            double ge = Math.min(outDur, g.end - clipStart);
            if (ge <= gs) continue;
            StringBuilder text = new StringBuilder();
            if (tpl.reveal) text.append("{\\fad(120,80)}");
            double wStart = gs;
            for (int wi = 0; wi < g.words.size(); wi++) {
                Word w = g.words.get(wi);
                double ws = Math.max(gs, w.start - clipStart);
                double we = Math.min(ge, w.end - clipStart);
                if (we <= ws) we = Math.min(ge, ws + 0.08);
                long cs = Math.max(4, Math.round((we - ws) * 100));
                long off = Math.max(0, Math.round((ws - gs) * 1000));
                String display = upper ? w.word().toUpperCase(Locale.ROOT) : w.word();
                String norm = normalizeWord(w.word());
                boolean isKeyword = opt.keywords && !norm.isEmpty() && matchesKeyword(norm, opt.keywordList);
                String wordColor = isKeyword ? hi2 : null;
                if (wi > 0) text.append(' ');
                text.append("{\\fscx100\\fscy100");
                if (wordColor != null && !tpl.wipe) text.append("\\1c").append(assColourBgr(wordColor));
                if (wordColor != null && tpl.wipe) text.append("\\1c").append(assColourBgr(wordColor));
                if (tpl.underline) text.append("\\u1");
                // active-word pop/scale using absolute times relative to group start
                text.append("\\t(").append(off).append(",").append(off + 90)
                    .append(",\\fscx").append(Math.round(100 * (tpl.scale > 1.05 ? 1.22 : 1.14)))
                    .append("\\fscy").append(Math.round(100 * (tpl.scale > 1.05 ? 1.22 : 1.14))).append(")");
                text.append("\\t(").append(off + 90).append(",").append(off + 210).append(",\\fscx100\\fscy100)");
                text.append("\\kf").append(cs).append("}");
                text.append(escapeAss(display));
                if (opt.emojis && !norm.isEmpty() && opt.emojiMap != null && opt.emojiMap.containsKey(norm)) {
                    text.append("{\\k0\\fnSegoe UI Emoji}").append(opt.emojiMap.get(norm))
                        .append("{\\fn").append(mainFont).append("}");
                }
                wStart = we;
            }
            String fade = tpl.reveal ? "" : "\\fad(60,60)";
            ass.append("Dialogue: 0,").append(assTime(gs)).append(",").append(assTime(ge))
               .append(",Caption,,0,0,0,,{\\an5\\pos(").append(cx).append(",").append(posY).append(")")
               .append(fade).append("}").append(text).append("\n");
        }

        String srt = buildSrt(groups, clipStart, clipEnd, upper);
        return new Result(ass.toString(), srt, groups.size());
    }

    /** Groups words into caption lines like Clipmint: per words, line break also on gaps/limits. */
    private static List<Group> groupWords(List<Word> words, double clipStart, double clipEnd, int per) {
        List<Group> groups = new ArrayList<>();
        int limit = Math.max(1, per);
        int i = 0;
        while (i < words.size()) {
            int j = i;
            double gStart = words.get(i).start();
            while (j + 1 < words.size() && (j - i + 1) < limit) {
                Word next = words.get(j + 1);
                double gap = next.start() - words.get(j).end();
                if (gap > 0.7) break;
                if ((next.end() - gStart) > 3.4 && (j - i + 1) >= Math.max(1, limit / 2)) break;
                j++;
            }
            List<Word> gw = new ArrayList<>();
            for (int k = i; k <= j; k++) gw.add(words.get(k));
            double gEnd = Math.min(clipEnd, words.get(j).end() + 0.22);
            if (j + 1 < words.size()) gEnd = Math.min(gEnd, words.get(j + 1).start());
            gStart = Math.max(clipStart, gStart);
            if (gEnd <= gStart) gEnd = gStart + 0.12;
            groups.add(new Group(gStart, gEnd, gw));
            i = j + 1;
        }
        return groups;
    }

    private static String buildSrt(List<Group> groups, double clipStart, double clipEnd, boolean upper) {
        StringBuilder sb = new StringBuilder();
        int idx = 0;
        for (Group g : groups) {
            double gs = Math.max(0, g.start - clipStart);
            double ge = Math.min(Math.max(0.1, clipEnd - clipStart), g.end - clipStart);
            if (ge <= gs) continue;
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < g.words.size(); i++) {
                if (i > 0) line.append(' ');
                String w = g.words.get(i).word();
                line.append(upper ? w.toUpperCase(Locale.ROOT) : w);
            }
            idx++;
            sb.append(idx).append("\n");
            sb.append(srtTime(gs)).append(" --> ").append(srtTime(ge)).append("\n");
            sb.append(line.toString().trim()).append("\n\n");
        }
        return sb.toString();
    }

    private static void appendStyle(StringBuilder ass, String name, String font, int size,
                                    String primary, String secondary, String outlineColour, String backColour,
                                    boolean bold, boolean underline, int borderStyle, int outline, int shadow,
                                    int alignment, int marginH) {
        ass.append("Style: ").append(name).append(",").append(font).append(",").append(size).append(",")
           .append(primary).append(",").append(secondary).append(",").append(outlineColour).append(",")
           .append(backColour).append(",").append(bold ? -1 : 0).append(",0,")
           .append(underline ? -1 : 0).append(",0,100,100,0,0,").append(borderStyle).append(",")
           .append(outline).append(",").append(shadow).append(",").append(alignment).append(",")
           .append(marginH).append(",").append(marginH).append(",40,1\n");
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

    private static boolean matchesKeyword(String normWord, List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) return false;
        for (String k : keywords) {
            String nk = normalizeWord(k);
            if (!nk.isEmpty() && (nk.equals(normWord) || (nk.length() >= 4 && normWord.startsWith(nk)))) return true;
        }
        return false;
    }

    public static String normalizeWord(String w) {
        if (w == null) return "";
        return w.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9']", "");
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
