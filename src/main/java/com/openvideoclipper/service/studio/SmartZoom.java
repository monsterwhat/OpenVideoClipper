package com.openvideoclipper.service.studio;

import com.openvideoclipper.service.studio.AssSubtitleBuilder.Word;
import com.openvideoclipper.service.studio.SfxScheduler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Port of Clipmint's smart zoom beat logic (web_app.js editPlan/zoomAt):
 * punch-ins on the strongest keyword lines (never in the hook, ~4s apart, about
 * one per 8s of finished clip) plus stepped zoom cuts toggling framing at jump
 * cuts for zoomStyle=smart. Pure/time-aware so it is unit-testable and drives
 * FFmpeg scale/crop expressions in RenderCommandBuilder.
 */
public final class SmartZoom {

    public static final String SMART = "smart";
    public static final String PUNCH = "punch";
    public static final String OFF = "off";

    public static final double PUNCH_SCALE = 1.12;
    public static final double CUT_SCALE = 1.07;
    public static final double EASE_IN_SEC = 0.28;
    public static final double EASE_OUT_SEC = 0.45;

    private static final Pattern POWER_WORD =
        Pattern.compile("^(money|million|never|secret|truth|biggest|worst|best|double|doubled|free)$");

    private SmartZoom() {}

    /** One zoom event on the output timeline. kind = "punch" or "cut". */
    public record ZoomEvent(String kind, double start, double until, double scale, String label) {}

    private record Group(String text, double start, double end, List<Word> words) {}

    private record Candidate(Word word, Group group, double score) {}

    public static String normalizeStyle(String style) {
        String s = style == null ? "" : style.trim().toLowerCase(Locale.ROOT);
        if (PUNCH.equals(s) || OFF.equals(s) || SMART.equals(s)) return s;
        return SMART;
    }

    public static List<ZoomEvent> plan(List<Word> wordsOut, List<String> keywords, boolean keywordsEnabled,
                                       String zoomStyle, double intensityPct, double totalOut,
                                       List<Double> cutTimes, int per) {
        List<ZoomEvent> events = new ArrayList<>();
        String style = normalizeStyle(zoomStyle);
        if (OFF.equals(style) || totalOut <= 0.1) return events;
        double factor = Math.max(0.5, Math.min(2.0, (intensityPct <= 0 ? 100 : intensityPct) / 100.0));
        double punchScale = 1.0 + (PUNCH_SCALE - 1.0) * factor;
        double cutScale = 1.0 + (CUT_SCALE - 1.0) * factor;

        // 1) Punch-ins on the strongest keyword lines.
        if (wordsOut != null && !wordsOut.isEmpty()) {
            List<Group> groups = groups(wordsOut, Math.max(1, per));
            Set<String> kw = new HashSet<>();
            if (keywords != null) {
                for (String k : keywords) {
                    String n = AssSubtitleBuilder.normalizeWord(k);
                    if (!n.isEmpty()) kw.add(n);
                }
            }
            List<Candidate> candidates = new ArrayList<>();
            if (keywordsEnabled) {
                for (Group g : groups) {
                    for (Word w : g.words()) {
                        if (w.start() < 1.6 || totalOut - w.start() < 1.2) continue;
                        String norm = AssSubtitleBuilder.normalizeWord(w.word());
                        if (norm.isEmpty()) continue;
                        boolean keyword = kw.contains(norm) || norm.matches("\\d+");
                        if (!keyword) continue;
                        double sc = 1.0;
                        if (norm.matches(".*\\d.*") || POWER_WORD.matcher(norm).matches()) sc += 2.0;
                        String raw = w.word() == null ? "" : w.word().trim();
                        if (raw.matches(".*[!?.]$")) sc += 1.0;
                        if (g.words().size() <= 3) sc += 0.5;
                        candidates.add(new Candidate(w, g, sc));
                    }
                }
            }
            candidates.sort((a, b) -> Double.compare(b.score(), a.score()));
            int max = Math.max(1, (int) Math.round(totalOut / 8.0));
            List<Candidate> picked = new ArrayList<>();
            for (Candidate c : candidates) {
                if (picked.size() >= max) break;
                boolean tooClose = false;
                for (Candidate p : picked) {
                    if (Math.abs(p.word().start() - c.word().start()) < 4.0) { tooClose = true; break; }
                }
                if (tooClose) continue;
                picked.add(c);
            }
            picked.sort(Comparator.comparingDouble(c -> c.word().start()));
            for (Candidate c : picked) {
                double start = Math.max(0, c.word().start() - 0.05);
                double until = Math.min(totalOut, c.group().end() + 0.5);
                if (until <= start + 0.05) continue;
                String clean = c.word().word() == null ? "" : c.word().word().replaceAll("[^\\p{L}\\p{N}$%']", "");
                events.add(new ZoomEvent("punch", round3(start), round3(until), round4(punchScale),
                    "Punch-in on \"" + clean + "\""));
            }
        }

        // 2) Zoom cuts: every jump cut toggles framing (smart only).
        if (SMART.equals(style) && cutTimes != null && !cutTimes.isEmpty()) {
            boolean state = false;
            double last = -9;
            List<Double> sorted = new ArrayList<>();
            for (Double ct : cutTimes) if (ct != null) sorted.add(ct);
            sorted.sort(Double::compare);
            for (double y : sorted) {
                if (y - last < 1.8 || y >= totalOut - 0.3) continue;
                state = !state;
                last = y;
                events.add(new ZoomEvent("cut", round3(y), round3(y), state ? round4(cutScale) : 1.0,
                    state ? "Zoom cut (in)" : "Zoom cut (out)"));
            }
        }
        events.sort(Comparator.comparingDouble(ZoomEvent::start));
        return events;
    }

    /** Output-timeline times where effective pieces jump (end of each piece except the last). */
    public static List<Double> cutTimes(List<StudioEditConfig.Piece> pieces) {
        List<Double> out = new ArrayList<>();
        if (pieces == null || pieces.size() < 2) return out;
        double acc = 0;
        for (int i = 0; i < pieces.size() - 1; i++) {
            StudioEditConfig.Piece p = pieces.get(i);
            acc += Math.max(0.05, (p.end - p.start) / Math.max(0.5, p.speed));
            out.add(round3(acc));
        }
        return out;
    }

    /** Zoom factor at output time t (punch easing + stepped zoom cuts, multiplied as in Clipmint). */
    public static double scaleAt(List<ZoomEvent> events, double t) {
        if (events == null || events.isEmpty()) return 1.0;
        double z = 1.0;
        for (ZoomEvent e : events) {
            if ("cut".equals(e.kind()) && e.start() <= t) z = e.scale();
        }
        for (ZoomEvent e : events) {
            if (!"punch".equals(e.kind())) continue;
            if (t < e.start() || t >= e.until() + EASE_OUT_SEC) continue;
            double kIn = easeOut((t - e.start()) / EASE_IN_SEC);
            double kOut = 1.0 - easeInOut((t - e.until()) / EASE_OUT_SEC);
            z *= 1.0 + (e.scale() - 1.0) * kIn * (t > e.until() ? kOut : 1.0);
        }
        return z;
    }

    /** FFmpeg expression (variable t) for the combined zoom factor <= 1 always. */
    public static String ffmpegExpr(List<ZoomEvent> events) {
        if (events == null || events.isEmpty()) return "1";
        List<ZoomEvent> cuts = new ArrayList<>();
        List<ZoomEvent> punches = new ArrayList<>();
        for (ZoomEvent e : events) {
            if ("cut".equals(e.kind())) cuts.add(e);
            else if ("punch".equals(e.kind())) punches.add(e);
        }
        cuts.sort(Comparator.comparingDouble(ZoomEvent::start));
        StringBuilder expr = new StringBuilder();
        String base = "1";
        if (!cuts.isEmpty()) {
            double delta = Math.max(0, cuts.get(0).scale() - 1.0);
            if (delta > 0.0001) {
                StringBuilder terms = new StringBuilder();
                int n = 0;
                for (ZoomEvent c : cuts) {
                    if (n > 0) terms.append(n % 2 == 1 ? "-" : "+");
                    terms.append("gte(t,").append(f(c.start())).append(")");
                    n++;
                }
                base = "1+" + f(delta) + "*(" + terms + ")";
            }
        }
        expr.append("(").append(base).append(")");
        for (ZoomEvent p : punches) {
            double gain = Math.max(0, p.scale() - 1.0);
            if (gain <= 0.0001) continue;
            String u = "clip((t-" + f(p.start()) + ")/" + f(EASE_IN_SEC) + ",0,1)";
            String eo = "(1-pow(1-" + u + ",3))";
            String x = "clip((t-" + f(p.until()) + ")/" + f(EASE_OUT_SEC) + ",0,1)";
            String eio = "if(lt(" + x + ",0.5),4*" + x + "*" + x + "*" + x
                + ",1-pow(-2*" + x + "+2,3)/2)";
            String gate = "between(t," + f(p.start()) + "," + f(p.until() + EASE_OUT_SEC) + ")";
            expr.append("*(1+").append(f(gain)).append("*").append(eo)
                .append("*(1-").append(eio).append(")*").append(gate).append(")");
        }
        return expr.toString();
    }

    private static List<Group> groups(List<Word> words, int per) {
        List<Group> groups = new ArrayList<>();
        List<Word> cur = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            cur.add(w);
            Word next = i + 1 < words.size() ? words.get(i + 1) : null;
            boolean punct = w.word() != null && w.word().matches(".*[.!?,]$");
            boolean gap = next != null && next.start() - w.end() > 0.6;
            if (cur.size() >= per || (punct && cur.size() >= Math.min(2, per)) || gap) {
                groups.add(toGroup(cur));
                cur = new ArrayList<>();
            }
        }
        if (!cur.isEmpty()) groups.add(toGroup(cur));
        return groups;
    }

    private static Group toGroup(List<Word> ws) {
        StringBuilder sb = new StringBuilder();
        for (Word w : ws) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(w.word() == null ? "" : w.word());
        }
        return new Group(sb.toString(), ws.get(0).start(), ws.get(ws.size() - 1).end(), new ArrayList<>(ws));
    }

    private static double easeOut(double x) {
        double t = Math.max(0, Math.min(1, x));
        return 1.0 - Math.pow(1.0 - t, 3);
    }

    private static double easeInOut(double x) {
        double t = Math.max(0, Math.min(1, x));
        return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2.0;
    }

    private static double clamp01(double v) { return Math.max(0, Math.min(1, v)); }
    private static double round3(double v) { return Math.round(v * 1000.0) / 1000.0; }
    private static double round4(double v) { return Math.round(v * 10000.0) / 10000.0; }

    private static String f(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9) return String.valueOf((long) Math.rint(v));
        String s = String.format(Locale.ROOT, "%.4f", v);
        s = s.replaceAll("0+$", "").replaceAll("\\.$", "");
        return s.isEmpty() ? "0" : s;
    }
}
