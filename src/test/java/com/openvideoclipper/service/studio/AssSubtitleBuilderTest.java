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
            assertTrue(r.ass().contains("Dialogue: "), "template " + key);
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

    @Test
    void canvasFontScaleAndWidthBasedWrap() {
        AssSubtitleBuilder.Options opt = new AssSubtitleBuilder.Options();
        opt.template = "hustle";
        AssSubtitleBuilder.Result r = AssSubtitleBuilder.build(1080, 1920, 0, 6,
            List.of(new AssSubtitleBuilder.Word("EXTRAORDINARILY", 0, 0.5, 0),
                new AssSubtitleBuilder.Word("LONG", 0.6, 1.0, 1),
                new AssSubtitleBuilder.Word("WORDS", 1.1, 1.4, 2)), opt);
        // Canvas target size = round(W * 0.088 * scale * size/100) = 95; libass
        // style size is compensated for the measured Arial Black render ratio.
        assertTrue(r.ass().contains("Style: Caption,Arial Black,140,"), r.ass());
        assertTrue(r.ass().contains("\\N") || r.ass().contains("\\fs"), "long captions should wrap or fit");
        assertTrue(r.ass().contains("WrapStyle: 2"), "explicit wrapping avoids libass overflow");
        AssSubtitleBuilder.Options clean = new AssSubtitleBuilder.Options();
        clean.template = "clean";
        AssSubtitleBuilder.Result cr = AssSubtitleBuilder.build(1080, 1920, 0, 4, words(), clean);
        // Clean Canvas target = round(1080 * 0.088 * 0.78) = 74; Segoe UI ratio 0.75 => 99
        assertTrue(cr.ass().contains("Style: Caption,Segoe UI,99,"), cr.ass());
    }

    @Test
    void templateSpecificEffectsMatchWrappedTraits() {
        // Highlighter: active word gets its own tilted vector box, black text.
        AssSubtitleBuilder.Options hi = new AssSubtitleBuilder.Options();
        hi.template = "highlight";
        hi.upper = true;
        AssSubtitleBuilder.Result hr = AssSubtitleBuilder.build(1080, 1920, 0, 4, words(), hi);
        assertTrue(hr.ass().contains("\\p1"), "vector highlight box expected: " + hr.ass());
        assertTrue(hr.ass().contains("\\1c&H00000000&"), "active word should be black: " + hr.ass());
        assertTrue(hr.ass().contains("\\1c&H0000FFA6&"), "highlight box uses hi color: " + hr.ass());

        // Neon: glow duplicate layer with blur, active/keyword words.
        AssSubtitleBuilder.Options neon = new AssSubtitleBuilder.Options();
        neon.template = "neon";
        neon.upper = false;
        neon.keywordList = List.of("money");
        AssSubtitleBuilder.Result nr = AssSubtitleBuilder.build(1080, 1920, 0, 4, words(), neon);
        assertTrue(nr.ass().contains("Dialogue: 1,"), nr.ass());
        assertTrue(nr.ass().contains("\\blur"), nr.ass());
        assertTrue(nr.ass().contains("\\bord"), nr.ass());

        // Marker: keyword underline drawn as a vector shape on layer 0.
        AssSubtitleBuilder.Options marker = new AssSubtitleBuilder.Options();
        marker.template = "marker";
        marker.upper = false;
        marker.keywordList = List.of("money");
        AssSubtitleBuilder.Result mr = AssSubtitleBuilder.build(1080, 1920, 0, 4, words(), marker);
        assertTrue(mr.ass().contains("Dialogue: 0,"), mr.ass());
        assertTrue(mr.ass().contains("\\p1"), mr.ass());

        // Deep Dive: dim unspoken words + slide move entry.
        AssSubtitleBuilder.Options dd = new AssSubtitleBuilder.Options();
        dd.template = "deepdive";
        dd.upper = false;
        AssSubtitleBuilder.Result dr = AssSubtitleBuilder.build(1080, 1920, 0, 4, words(), dd);
        assertTrue(dr.ass().contains("\\1a&H8C&"), dr.ass());
        assertTrue(dr.ass().contains("\\move("), dr.ass());

        // Cinema: reveal words pop in at word start with scale animation.
        AssSubtitleBuilder.Options cinema = new AssSubtitleBuilder.Options();
        cinema.template = "cinema";
        cinema.upper = true;
        AssSubtitleBuilder.Result cr = AssSubtitleBuilder.build(1080, 1920, 0, 4, words(), cinema);
        assertTrue(cr.ass().contains("\\fscx41\\fscy50"), "cinema reveal pop + condensed width: " + cr.ass());

        // Bounce: group tilt uses \frz.
        AssSubtitleBuilder.Options bounce = new AssSubtitleBuilder.Options();
        bounce.template = "bounce";
        AssSubtitleBuilder.Result br = AssSubtitleBuilder.build(1080, 1920, 0, 4, words(), bounce);
        assertTrue(br.ass().contains("\\frz"), br.ass());
    }

    @Test
    void karaokeWipeAndEmojiPopInAndHookCta() {
        AssSubtitleBuilder.Options opt = new AssSubtitleBuilder.Options();
        opt.template = "karaoke";
        opt.upper = false;
        opt.keywordList = List.of("money");
        opt.emojiMap = Map.of("money", "💰");
        opt.hook = true;
        opt.hookText = "a long hook title that wraps across lines";
        opt.cta = true;
        opt.ctaText = "Follow for more";
        AssSubtitleBuilder.Result r = AssSubtitleBuilder.build(1080, 1920, 0, 5, words(), opt);
        assertTrue(r.ass().contains("\\kf"), r.ass());
        assertTrue(r.ass().contains("Dialogue: 3,"), "emoji on its own layer: " + r.ass());
        assertTrue(r.ass().contains("Segoe UI Emoji"), r.ass());
        assertTrue(r.ass().contains("Style: Hook"), r.ass());
        assertTrue(r.ass().contains("Style: CTA"), r.ass());
        // Hook text wraps into multiple \N lines when wider than 78% of width.
        assertTrue(r.ass().contains("\\N"), r.ass());
        assertTrue(r.ass().contains("\\move("), "CTA slides in: " + r.ass());
        assertTrue(r.ass().contains("\\p1"), "hook card + CTA pill vector shapes");
    }
}
