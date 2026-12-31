package com.openvideoclipper.service.studio;

import com.openvideoclipper.service.studio.StudioEditConfig.Piece;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Schedules synthesized sound effects across the output timeline from word
 * timings, keyword hits and piece boundaries. Pure (unit-testable).
 */
public final class SfxScheduler {

    private SfxScheduler() {}

    public record Cue(String type, double time, double volume) {}

    /**
     * @param words clip words (source timeline) in order
     * @param pieces effective timeline pieces
     * @param keywords keyword list (normalized/lowercase compared)
     * @param level subtle | punchy | off
     * @param hook whether a hook title is shown at the start
     */
    public static List<Cue> plan(List<WordTimestamp> words, List<Piece> pieces, List<String> keywords,
                                 String level, boolean hook, double totalOut) {
        List<Cue> cues = new ArrayList<>();
        if (level == null || "off".equalsIgnoreCase(level.trim())) return cues;
        boolean punchy = "punchy".equalsIgnoreCase(level.trim());
        double baseVol = punchy ? 0.65 : 0.35;
        double minGap = punchy ? 0.75 : 1.6;
        double keyGap = punchy ? 0.5 : 1.1;
        List<Piece> eff = pieces == null ? List.of() : pieces;
        if (eff.isEmpty()) return cues;

        Set<String> kw = new HashSet<>();
        if (keywords != null) {
            for (String k : keywords) {
                String n = AssSubtitleBuilder.normalizeWord(k);
                if (!n.isEmpty()) kw.add(n);
            }
        }

        if (hook && totalOut > 0.5) {
            cues.add(new Cue("whoosh", 0.02, baseVol * 0.8));
        }
        // Segment/piece starts (skip the very first if hook already covered it)
        double acc = 0;
        for (int i = 0; i < eff.size(); i++) {
            Piece p = eff.get(i);
            double speed = Math.max(0.5, Math.min(3.0, p.speed));
            double d = (p.end - p.start) / speed;
            if (i > 0 && d > 0.6) {
                cues.add(new Cue("ding", round2(acc), baseVol * 0.55));
            }
            acc += d;
        }

        // Keyword hits: pop (+ ding for emphasis) at keyword word starts
        double lastKey = -10;
        double lastAny = -10;
        int keyHits = 0;
        double acc2 = 0;
        List<WordTimestamp> sorted = new ArrayList<>();
        if (words != null) sorted.addAll(words);
        sorted.sort(Comparator.comparingDouble(WordTimestamp::start));
        for (Piece p : eff) {
            double speed = Math.max(0.5, Math.min(3.0, p.speed));
            double d = (p.end - p.start) / speed;
            for (WordTimestamp w : sorted) {
                double mid = (w.start() + w.end()) / 2.0;
                if (mid < p.start || mid > p.end) continue;
                double outT = acc2 + Math.max(0, (w.start() - p.start) / speed);
                String norm = AssSubtitleBuilder.normalizeWord(w.word());
                if (!norm.isEmpty() && kw.contains(norm)) {
                    if (outT - lastKey >= keyGap && outT - lastAny >= minGap && keyHits < 7) {
                        if (keyHits % 3 == 2) {
                            cues.add(new Cue("ding", round2(outT), baseVol * 0.7));
                        } else {
                            cues.add(new Cue("pop", round2(outT), baseVol));
                        }
                        lastKey = outT;
                        lastAny = outT;
                        keyHits++;
                    }
                }
            }
            acc2 += d;
        }

        // Zoom beat / stronger lines: gentle impact around 1/3 and 2/3 through longer clips (punchy adds more)
        if (totalOut > 6) {
            double[] beats = punchy ? new double[]{0.25, 0.55, 0.8} : new double[]{0.4, 0.72};
            for (double frac : beats) {
                double t = totalOut * frac;
                boolean near = false;
                for (Cue c : cues) if (Math.abs(c.time() - t) < minGap) { near = true; break; }
                if (!near) cues.add(new Cue("impact", round2(t), baseVol * (punchy ? 0.8 : 0.45)));
            }
        }

        cues.sort(Comparator.comparingDouble(Cue::time));
        // Enforce minimum spacing across all cues (drop overlapping ones, keep earlier)
        List<Cue> spaced = new ArrayList<>();
        for (Cue c : cues) {
            if (c.time() < 0 || (totalOut > 0 && c.time() > totalOut - 0.05)) continue;
            if (!spaced.isEmpty() && c.time() - spaced.get(spaced.size() - 1).time() < 0.25) continue;
            spaced.add(c);
        }
        return spaced;
    }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
