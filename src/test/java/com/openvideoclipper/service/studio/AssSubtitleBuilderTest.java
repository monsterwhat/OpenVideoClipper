package com.openvideoclipper.service.studio;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AssSubtitleBuilderTest {

    private List<AssSubtitleBuilder.Word> words() {
        return List.of(
            new AssSubtitleBuilder.Word("Hello", 0.0, 0.4, 0),
            new AssSubtitleBuilder.Word("money", 0.4, 0.9, 1),
            new AssSubtitleBuilder.Word("world", 0.9, 1.4, 2),
            new AssSubtitleBuilder.Word("again", 2.0, 2.5, 3),
            new AssSubtitleBuilder.Word("outside", 10.0, 10.5, 4)
        );
    }

    @Test
    void buildsAllNineTemplates() {
        for (String key : AssSubtitleBuilder.templateKeys()) {
            AssSubtitleBuilder.Options opt = new AssSubtitleBuilder.Options();
            opt.template = key;
            AssSubtitleBuilder.Result r = AssSubtitleBuilder.build(1080, 1920, 0, 5, words(), opt);
            assertNotNull(r.ass());
            assertTrue(r.ass().contains("PlayResX: 1080"), "template " + key);
            assertTrue(r.ass().contains("Dialogue: 0,"), "template " + key);
            assertTrue(r.captionGroups() >= 1, "groups for " + key);
        }
        assertEquals(9, AssSubtitleBuilder.templateKeys().size());
    }

    @Test
    void excludesWordsOutsideClipAndMakesSrt() {
        AssSubtitleBuilder.Options opt = new AssSubtitleBuilder.Options();
        opt.template = "hustle";
        AssSubtitleBuilder.Result r = AssSubtitleBuilder.build(1080, 1920, 0, 5, words(), opt);
        assertFalse(r.ass().contains("outside"), "word outside clip should be excluded");
        assertTrue(r.srt().contains("HELLO MONEY WORLD"), "uppercase SRT line: " + r.srt());
        assertTrue(r.srt().contains("00:00:00,000 -->"), r.srt());
        assertFalse(r.srt().contains("outside"));
    }

    @Test
    void keywordColorEmojiAndHookCta() {
        AssSubtitleBuilder.Options opt = new AssSubtitleBuilder.Options();
        opt.template = "hustle";
        opt.hi = "#ff0000";
        opt.hi2 = "#00ff00";
        opt.keywordList = List.of("money");
        opt.emojiMap = Map.of("money", "💰");
        opt.hook = true;
        opt.hookText = "secret revealed";
        opt.cta = true;
        opt.ctaText = "Follow for more";
        AssSubtitleBuilder.Result r = AssSubtitleBuilder.build(1080, 1920, 0, 5, words(), opt);
        // assColour #00ff00 => &H0000FF00 (BB GG RR = 00 FF 00) and inline \1c&H...
        assertTrue(r.ass().contains("\\1c&H0000FF00&".replace("0000FF00", "0000FF00")), "keyword color override expected");
        assertTrue(r.ass().contains("💰"), "emoji expected");
        assertTrue(r.ass().contains("SECRET REVEALED"), "hook upper text expected");
        assertTrue(r.ass().contains("Follow for more"), "cta expected");
        assertTrue(r.ass().contains("Style: Hook"), "hook style expected");
    }

    @Test
    void colourConversion() {
        assertEquals("&H00112233", AssSubtitleBuilder.assColour("#332211", "00"));
        assertEquals("&H800000FF", AssSubtitleBuilder.assColour("#ff0000", "80"));
        assertEquals("&H00FFFFFF", AssSubtitleBuilder.assColour("#fff", "00"));
        assertEquals("&H0000FF00&", AssSubtitleBuilder.assColourBgr("#00ff00"));
    }

    @Test
    void timeFormatting() {
        assertEquals("0:00:01.50", AssSubtitleBuilder.assTime(1.5));
        assertEquals("00:01:02,500", AssSubtitleBuilder.srtTime(62.5));
    }

    @Test
    void wordEditsUseGlobalIndex() {
        AssSubtitleBuilder.Options opt = new AssSubtitleBuilder.Options();
        opt.template = "clean";
        opt.wordEdits = Map.of("1", "MONEY!");
        AssSubtitleBuilder.Result r = AssSubtitleBuilder.build(1080, 1920, 0, 5, words(), opt);
        assertTrue(r.ass().contains("MONEY!"), "edited word expected");
        assertTrue(r.srt().contains("MONEY!"), "edited word in SRT expected");
    }
}
