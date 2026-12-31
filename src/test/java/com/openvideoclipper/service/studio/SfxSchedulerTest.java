package com.openvideoclipper.service.studio;

import com.openvideoclipper.service.studio.SfxScheduler.Cue;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SfxSchedulerTest {

    private List<WordTimestamp> words() {
        return List.of(
            new WordTimestamp("Hello", 0.2, 0.5),
            new WordTimestamp("money", 1.2, 1.6),
            new WordTimestamp("here", 2.0, 2.4),
            new WordTimestamp("secret", 3.6, 4.0),
            new WordTimestamp("world", 5.0, 5.4),
            new WordTimestamp("money", 6.2, 6.6),
            new WordTimestamp("again", 8.0, 8.4));
    }

    @Test
    void offLevelProducesNoCues() {
        assertTrue(SfxScheduler.plan(words(), List.of(new StudioEditConfig.Piece(0, 10, 1, 1)),
            List.of("money"), "off", true, 10).isEmpty());
    }

    @Test
    void subtleVsPunchyVolumesAndTypes() {
        List<StudioEditConfig.Piece> pieces = List.of(new StudioEditConfig.Piece(0, 10, 1, 1));
        List<Cue> subtle = SfxScheduler.plan(words(), pieces, List.of("money", "secret"), "subtle", true, 10);
        List<Cue> punchy = SfxScheduler.plan(words(), pieces, List.of("money", "secret"), "punchy", true, 10);
        assertFalse(subtle.isEmpty());
        assertTrue(subtle.stream().anyMatch(c -> c.type().equals("whoosh") && c.time() < 0.2), "hook whoosh expected");
        assertTrue(subtle.stream().anyMatch(c -> c.type().equals("pop")));
        double subtleVol = subtle.stream().filter(c -> c.type().equals("pop")).findFirst().orElseThrow().volume();
        double punchyVol = punchy.stream().filter(c -> c.type().equals("pop")).findFirst().orElseThrow().volume();
        assertTrue(punchyVol > subtleVol, "punchy should be louder");
        assertTrue(punchy.size() >= subtle.size());
        for (int i = 1; i < punchy.size(); i++) {
            assertTrue(punchy.get(i).time() >= punchy.get(i - 1).time(), "cues sorted");
            assertTrue(punchy.get(i).time() - punchy.get(i - 1).time() >= 0.25, "min spacing");
        }
    }

    @Test
    void pieceStartsScheduleDingAndKeywordsRespectSpeed() {
        List<StudioEditConfig.Piece> pieces = List.of(
            new StudioEditConfig.Piece(0, 4, 2.0, 1),   // output 0-2
            new StudioEditConfig.Piece(5, 9, 1.0, 1));  // output 2-6
        List<Cue> cues = SfxScheduler.plan(words(), pieces, List.of("money"), "subtle", false, 6);
        assertTrue(cues.stream().anyMatch(c -> c.type().equals("ding") && Math.abs(c.time() - 2.0) < 0.3),
            "piece start ding expected: " + cues);
        // keyword "money" at source 1.2 in piece 1 (speed 2) => output 0.6
        assertTrue(cues.stream().anyMatch(c -> c.type().equals("pop") && Math.abs(c.time() - 0.6) < 0.1), "" + cues);
        // second money at source 6.2 in piece 2 => output 2 + (6.2-5) = 3.2
        assertTrue(cues.stream().anyMatch(c -> c.type().equals("pop") && Math.abs(c.time() - 3.2) < 0.1), "" + cues);
    }
}
