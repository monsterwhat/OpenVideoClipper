package com.openvideoclipper.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SRT/VTT parser (Clipmint subtitle-import behaviour ported to Java). */
public final class SubtitleParser {

    private SubtitleParser() {}

    public record Cue(double start, double end, String text) {}

    private static final Pattern TIME_LINE = Pattern.compile(
        "(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})\\s*-->\\s*(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})");

    public static List<Cue> parse(String content) {
        List<Cue> cues = new ArrayList<>();
        if (content == null) return cues;
        String normalized = content.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n");
        int i = 0;
        // Skip WEBVTT header and metadata blocks
        while (i < lines.length) {
            String line = lines[i].trim();
            Matcher m = TIME_LINE.matcher(line);
            if (m.find()) {
                double start = time(m, 1, 2, 3, 4);
                double end = time(m, 5, 6, 7, 8);
                i++;
                StringBuilder text = new StringBuilder();
                while (i < lines.length) {
                    String tl = lines[i].trim();
                    if (tl.isEmpty()) { i++; break; }
                    if (TIME_LINE.matcher(tl).find() || tl.matches("^\\d+$")) {
                        // next cue index or timing line (without blank separator)
                        if (tl.matches("^\\d+$") && i + 1 < lines.length && TIME_LINE.matcher(lines[i + 1]).find()) {
                            i++;
                        }
                        break;
                    }
                    if (!text.isEmpty()) text.append(' ');
                    text.append(stripTags(tl));
                    i++;
                }
                String t = text.toString().trim();
                if (end > start && !t.isEmpty()) {
                    cues.add(new Cue(start, end, t));
                }
                continue;
            }
            i++;
        }
        return cues;
    }

    private static double time(Matcher m, int h, int min, int sec, int ms) {
        double hh = m.group(h) == null ? 0 : Double.parseDouble(m.group(h));
        double mm = Double.parseDouble(m.group(min));
        double ss = Double.parseDouble(m.group(sec));
        String frac = m.group(ms);
        double millis = Double.parseDouble((frac + "000").substring(0, 3));
        return hh * 3600 + mm * 60 + ss + millis / 1000.0;
    }

    private static String stripTags(String s) {
        if (s == null) return "";
        String noTags = s.replaceAll("<[^>]+>", "");
        return noTags.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&nbsp;", " ").replaceAll("\\s+", " ").trim();
    }
}
