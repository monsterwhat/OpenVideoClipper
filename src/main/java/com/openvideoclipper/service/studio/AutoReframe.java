package com.openvideoclipper.service.studio;

import com.openvideoclipper.service.studio.FaceTrackService.Face;
import com.openvideoclipper.service.studio.FaceTrackService.Sample;
import com.openvideoclipper.service.studio.FaceTrackService.TrackResult;
import com.openvideoclipper.service.studio.StudioEditConfig.Piece;
import com.openvideoclipper.service.studio.StudioEditConfig.Box;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure logic for continuous per-frame auto-reframe crop tracks and split-screen
 * box selection. No Quarkus/IO dependencies (unit-testable).
 */
public final class AutoReframe {

    private AutoReframe() {}

    /** One crop keyframe in output-timeline seconds with normalized crop-center fractions. */
    public record CropKeyframe(double t, double left, double top) {}

    public record SplitBoxes(Box cam, Box game, String source) {}

    /**
     * Converts tracked face samples to output-timeline crop keyframes.
     * Returns an empty list when there is no confident tracking data (caller
     * falls back to center crop).
     */
    public static List<CropKeyframe> cropKeyframes(List<Sample> samples, List<Piece> pieces,
                                                   double sourceW, double sourceH,
                                                   int targetW, int targetH, int maxKeyframes) {
        if (samples == null || samples.isEmpty()) return List.of();
        List<Piece> eff = (pieces == null || pieces.isEmpty())
            ? List.of(new Piece(0, 1e9, 1.0, 1.0)) : pieces;

        // light smoothing + map source time to output time
        List<double[]> mapped = new ArrayList<>(); // [outT, left, top]
        double scale = Math.max(targetW / Math.max(1, sourceW), targetH / Math.max(1, sourceH));
        double scaledW = sourceW * scale;
        double scaledH = sourceH * scale;
        for (int i = 0; i < samples.size(); i++) {
            Sample s = samples.get(i);
            if (s.confidence() <= 0.05) continue;
            Double outT = sourceToOutput(s.t(), eff);
            if (outT == null) continue;
            // track_faces.py already confidence-smooths positions; use them directly
            // to avoid double-smoothing lag on fast pans.
            double cx = s.x();
            double cy = s.y();
            double left = scaledW > targetW + 0.5
                ? clamp01((cx * scaledW - targetW / 2.0) / (scaledW - targetW)) : 0.5;
            double top = scaledH > targetH + 0.5
                ? clamp01((cy * scaledH - targetH / 2.0) / (scaledH - targetH)) : 0.5;
            mapped.add(new double[]{outT, left, top});
        }
        if (mapped.isEmpty()) return List.of();
        mapped.sort(Comparator.comparingDouble(a -> a[0]));

        // Also add a fallback keyframe at t=0 and t=max if first/last are late
        double totalOut = 0;
        for (Piece p : eff) totalOut += Math.max(0.05, (p.end - p.start) / Math.max(0.5, p.speed));
        if (mapped.get(0)[0] > 0.05) mapped.add(0, new double[]{0, mapped.get(0)[1], mapped.get(0)[2]});
        double lastT = mapped.get(mapped.size() - 1)[0];
        if (lastT < totalOut - 0.05) mapped.add(new double[]{totalOut, mapped.get(mapped.size() - 1)[1], mapped.get(mapped.size() - 1)[2]});

        int limit = Math.max(2, maxKeyframes);
        if (mapped.size() <= limit) {
            return toKeyframes(mapped);
        }
        // Bucket average in time to limit expression size
        List<CropKeyframe> out = new ArrayList<>();
        double startT = mapped.get(0)[0];
        double endT = mapped.get(mapped.size() - 1)[0];
        double span = Math.max(0.01, endT - startT);
        for (int b = 0; b < limit; b++) {
            double bStart = startT + span * b / limit;
            double bEnd = startT + span * (b + 1) / limit;
            double sw = 0, sl = 0, st = 0, tt = 0;
            for (double[] m : mapped) {
                if (m[0] >= bStart && (m[0] < bEnd || (b == limit - 1 && m[0] <= bEnd + 1e-6))) {
                    sw += 1; sl += m[1]; st += m[2]; tt += m[0];
                }
            }
            if (sw > 0) {
                out.add(new CropKeyframe(round3(tt / sw), round4(sl / sw), round4(st / sw)));
            }
        }
        if (out.isEmpty()) return toKeyframes(mapped);
        return out;
    }

    private static List<CropKeyframe> toKeyframes(List<double[]> mapped) {
        List<CropKeyframe> out = new ArrayList<>();
        for (double[] m : mapped) out.add(new CropKeyframe(round3(m[0]), round4(m[1]), round4(m[2])));
        return out;
    }

    private static Double sourceToOutput(double t, List<Piece> pieces) {
        double acc = 0;
        // pieces may be out of order; use sorted copy
        List<Piece> sorted = new ArrayList<>(pieces);
        sorted.sort(Comparator.comparingDouble(p -> p.start));
        for (Piece p : sorted) {
            double speed = Math.max(0.5, Math.min(3.0, p.speed));
            double d = (p.end - p.start) / speed;
            if (t < p.start) return null; // gap (e.g. trimmed gap) has no output time
            if (t <= p.end) return acc + (t - p.start) / speed;
            acc += d;
        }
        return null;
    }

    /**
     * Chooses webcam/gameplay boxes for split layout:
     * manual boxes > auto-detected corner webcam > two-speaker face clusters > single face + full gameplay > defaults.
     */
    public static SplitBoxes splitBoxes(TrackResult track, StudioEditConfig cfg) {
        Box full = new Box(0, 0, 1, 1);
        if (cfg != null && cfg.camBox != null) {
            return new SplitBoxes(clampBox(cfg.camBox), cfg.gameBox != null ? clampBox(cfg.gameBox) : full, "manual");
        }
        if (track != null && track.webcamBox() != null) {
            FaceTrackService.Box wb = track.webcamBox();
            return new SplitBoxes(clampBox(new Box(wb.x(), wb.y(), wb.w(), wb.h())), full, "webcam-detect");
        }
        if (track != null && track.samples() != null && !track.samples().isEmpty()) {
            List<double[]> centers = new ArrayList<>(); // face centers (cx, cy, w, h)
            int faceSamples = 0;
            int multiFaceSamples = 0;
            for (Sample s : track.samples()) {
                if (s.confidence() <= 0.05) continue;
                int detected = 0;
                if (s.faces() != null && !s.faces().isEmpty()) {
                    for (Face f : s.faces()) {
                        if (f.w() >= 0.08 && f.h() >= 0.08) {
                            centers.add(new double[]{f.x() + f.w() / 2.0, f.y() + f.h() / 2.0,
                                Math.max(f.w(), 0.12), Math.max(f.h(), 0.12)});
                            detected++;
                        }
                    }
                } else {
                    centers.add(new double[]{s.x(), s.y(), 0.2, 0.2});
                    detected = 1;
                }
                if (detected > 0) faceSamples++;
                if (detected >= 2) multiFaceSamples++;
            }
            if (!centers.isEmpty()) {
                // A single moving face splits into spatial clusters too; only treat
                // as two speakers when two faces actually co-occur in the footage.
                boolean coOccurring = faceSamples > 0
                    && multiFaceSamples >= Math.max(1, Math.round(faceSamples * 0.15));
                double[][] clusters = coOccurring ? kMeans2(centers) : null;
                if (clusters != null) {
                    double[] a = clusters[0], b = clusters[1];
                    // assign top cluster to whichever slot is physically on top
                    double[] upper = a[1] <= b[1] ? a : b;
                    double[] lower = a[1] <= b[1] ? b : a;
                    boolean camTop = cfg == null || cfg.splitCamTop;
                    double[] camC = camTop ? upper : lower;
                    double[] gameC = camTop ? lower : upper;
                    return new SplitBoxes(boxAround(camC[0], camC[1]), boxAround(gameC[0], gameC[1]), "two-speaker");
                }
                double[] mean = clusterMean(centers);
                return new SplitBoxes(boxAround(mean[0], mean[1]), full, "face");
            }
        }
        return new SplitBoxes(new Box(0.25, 0.02, 0.5, 0.42), new Box(0, 0.35, 1, 0.65), "default");
    }

    private static Box boxAround(double cx, double cy) {
        double w = 0.5, h = 0.55;
        double x = clamp01(cx - w / 2.0);
        double y = clamp01(cy - h / 2.0);
        if (x + w > 1) x = 1 - w;
        if (y + h > 1) y = 1 - h;
        return new Box(round4(x), round4(y), w, h);
    }

    private static Box clampBox(Box b) {
        double w = Math.max(0.05, Math.min(1, b.w()));
        double h = Math.max(0.05, Math.min(1, b.h()));
        double x = Math.max(0, Math.min(1 - w, b.x()));
        double y = Math.max(0, Math.min(1 - h, b.y()));
        return new Box(round4(x), round4(y), round4(w), round4(h));
    }

    private static double[] clusterMean(List<double[]> pts) {
        double sx = 0, sy = 0;
        for (double[] p : pts) { sx += p[0]; sy += p[1]; }
        return new double[]{sx / pts.size(), sy / pts.size()};
    }

    /** Simple deterministic 2-means on (x,y). Returns [centerA, centerB] or null when not separable. */
    private static double[][] kMeans2(List<double[]> pts) {
        if (pts.size() < 4) return null;
        double[] c0 = {pts.get(0)[0], pts.get(0)[1]};
        // initialize second center at the farthest point from c0
        double[] c1 = c0;
        double bestDist = -1;
        for (double[] p : pts) {
            double d = Math.hypot(p[0] - c0[0], p[1] - c0[1]);
            if (d > bestDist) { bestDist = d; c1 = new double[]{p[0], p[1]}; }
        }
        if (bestDist < 0.15) return null;
        List<double[]> a = new ArrayList<>(), b = new ArrayList<>();
        for (int iter = 0; iter < 4; iter++) {
            a.clear(); b.clear();
            for (double[] p : pts) {
                double da = Math.hypot(p[0] - c0[0], p[1] - c0[1]);
                double db = Math.hypot(p[0] - c1[0], p[1] - c1[1]);
                if (da <= db) a.add(p); else b.add(p);
            }
            if (a.isEmpty() || b.isEmpty()) return null;
            c0 = clusterMean(a);
            c1 = clusterMean(b);
        }
        int minCount = Math.max(2, (int) Math.round(pts.size() * 0.12));
        if (a.size() < minCount || b.size() < minCount) return null;
        if (Math.hypot(c0[0] - c1[0], c0[1] - c1[1]) < 0.18) return null;
        return new double[][]{c0, c1};
    }

    private static double clamp01(double v) { return Math.max(0, Math.min(1, v)); }
    private static double round3(double v) { return Math.round(v * 1000.0) / 1000.0; }
    private static double round4(double v) { return Math.round(v * 10000.0) / 10000.0; }
}
