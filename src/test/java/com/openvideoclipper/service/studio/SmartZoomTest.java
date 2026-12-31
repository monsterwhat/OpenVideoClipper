package com.openvideoclipper.service.studio;

import com.openvideoclipper.service.studio.AssSubtitleBuilder.Word;
import com.openvideoclipper.service.studio.StudioEditConfig.Piece;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmartZoomTest {

    private static Word w(String text, double start) {
        return new Word(text, start, start + 0.4, -1);
    }

    @Test
    void punchSelectsStrongestKeywordLinesAndSkipsHook() {
        List<Word> words = List.of(
            w("intro", 0.4), w("secret", 1.0),          // in hook (<1.6s) - excluded
            w("hello", 2.0), w("money", 2.6), w("now", 3.0),
            w("plain", 5.0), w("keyword", 5.4), w("here", 5.8),
            w("best", 9.0), w("thing", 9.4), w("ever", 9.8),
            w("tail", 15.2));
        List<SmartZoom.ZoomEvent> events = SmartZoom.plan(words,
            List.of("keyword", "money", "best"), true, "punch", 100, 16.5, List.of(), 3);
        assertFalse(events.isEmpty());
        assertTrue(events.stream().allMatch(e -> "punch".equals(e.kind())));
        assertTrue(events.stream().noneMatch(e -> e.start() < 1.5));
        // Max count = round(16.5/8) = 2; "money" and "best" score highest.
        assertEquals(2, events.size());
        assertEquals(2.55, events.get(0).start(), 0.02);
        assertEquals(1.12, events.get(0).scale(), 1e-6);
        assertEquals(8.95, events.get(1).start(), 0.02);
        // until = group end + 0.5
        assertTrue(events.get(0).until() > events.get(0).start() + 0.5);
    }

    @Test
    void punchSpacingHonoursFourSecondsAndIntensityScales() {
        List<Word> words = List.of(
            w("alpha", 2.0), w("beta", 4.5), w("gamma", 9.0), w("delta", 14.0));
        List<SmartZoom.ZoomEvent> events = SmartZoom.plan(words,
            List.of("alpha", "beta", "gamma", "delta"), true, "punch", 200, 20, List.of(), 2);
        // alpha picked; beta at 4.5 is within 4s; gamma/delta spaced. Max count round(20/8)=3 but spacing limits.
        assertEquals(1.24, events.get(0).scale(), 1e-6);
        for (int i = 1; i < events.size(); i++) {
            assertTrue(events.get(i).start() - events.get(i - 1).start() >= 4.0,
                "spacing: " + events);
        }
        List<SmartZoom.ZoomEvent> weak = SmartZoom.plan(words, List.of("alpha"), true, "punch", 50, 20, List.of(), 2);
        assertEquals(1.06, weak.get(0).scale(), 1e-6);
    }

    @Test
    void smartAddsTogglingZoomCutsAndRespectsSpacing() {
        List<Word> noWords = List.of();
        List<SmartZoom.ZoomEvent> cuts = SmartZoom.plan(noWords, List.of(), true, "smart", 100, 12,
            List.of(1.0, 2.0, 4.0, 5.0, 7.5, 11.9), 3);
        // 1.0 accepted (in 1.07); 2.0 skipped (<1.8 from 1.0); 4.0 accepted (out 1.0);
        // 5.0 skipped; 7.5 accepted (in 1.07); 11.9 skipped (>= total-0.3).
        assertEquals(3, cuts.size());
        assertEquals("cut", cuts.get(0).kind());
        assertEquals(1.07, cuts.get(0).scale(), 1e-6);
        assertEquals(4.0, cuts.get(1).start(), 1e-3);
        assertEquals(1.0, cuts.get(1).scale(), 1e-6);
        assertEquals(7.5, cuts.get(2).start(), 1e-3);
        assertEquals(1.07, cuts.get(2).scale(), 1e-6);
        // punch style has no zoom cuts
        assertTrue(SmartZoom.plan(noWords, List.of(), true, "punch", 100, 12,
            List.of(1.0, 4.0), 3).isEmpty());
        assertTrue(SmartZoom.plan(noWords, List.of(), true, "off", 100, 12,
            List.of(1.0, 4.0), 3).isEmpty());
    }

    @Test
    void scaleAtAndFfmpegExprReflectEaseAndSteps() {
        List<SmartZoom.ZoomEvent> events = List.of(
            new SmartZoom.ZoomEvent("cut", 2.0, 2.0, 1.08, "in"),
            new SmartZoom.ZoomEvent("punch", 5.0, 6.0, 1.12, "punch"));
        assertEquals(1.0, SmartZoom.scaleAt(events, 1.5), 1e-9);
        assertEquals(1.08, SmartZoom.scaleAt(events, 2.5), 1e-9);
        assertEquals(1.08, SmartZoom.scaleAt(events, 4.0), 1e-9);
        double atStart = SmartZoom.scaleAt(events, 5.0);
        assertEquals(1.08, atStart, 1e-6);
        double peak = SmartZoom.scaleAt(events, 5.28);
        assertEquals(1.08 * 1.12, peak, 1e-3);
        double fading = SmartZoom.scaleAt(events, 6.2);
        assertTrue(fading > 1.08 && fading < 1.08 * 1.12);
        assertEquals(1.08, SmartZoom.scaleAt(events, 6.5), 1e-6);

        assertEquals("1", SmartZoom.ffmpegExpr(List.of()));
        String expr = SmartZoom.ffmpegExpr(events);
        assertTrue(expr.contains("gte(t,2)"), expr);
        assertTrue(expr.contains("between(t,5,6.45)"), expr);
        assertTrue(expr.contains("pow(1-"), expr);
        assertTrue(expr.contains("0.12"), expr);
    }

    @Test
    void cutTimesFollowPieceSpeeds() {
        List<Piece> pieces = List.of(
            new Piece(0, 4, 1.0, 1.0),
            new Piece(10, 14, 2.0, 1.0),
            new Piece(20, 22, 1.0, 1.0));
        assertEquals(List.of(4.0, 6.0), SmartZoom.cutTimes(pieces));
        assertTrue(SmartZoom.cutTimes(List.of(new Piece(0, 2, 1, 1))).isEmpty());
    }

    @Test
    void keywordsDisabledMeansNoPunches() {
        List<Word> words = List.of(w("secret", 2.0), w("money", 6.0));
        assertTrue(SmartZoom.plan(words, List.of("secret", "money"), false, "smart", 100, 10,
            List.of(), 3).isEmpty());
    }
}
