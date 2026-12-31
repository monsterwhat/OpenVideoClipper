package com.openvideoclipper.service.studio;

import org.junit.jupiter.api.Test;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class StudioEditConfigTest {

    @Test
    void defaultsAreSensible() {
        StudioEditConfig c = StudioEditConfig.fromMap(Map.of());
        assertEquals("9:16", c.aspect);
        assertEquals("auto", c.layout);
        assertEquals("1080p", c.resolution);
        assertEquals("hustle", c.template);
        assertArrayEquals(new int[]{1080, 1920}, c.targetSize());
        assertEquals("mp4", c.format);
        assertTrue(c.includeSrt);
        assertTrue(c.enhance);
        assertTrue(c.cutPauses);
    }

    @Test
    void parsesNormalizedConfig() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("aspect", "16:9");
        m.put("layout", "split");
        m.put("transition", "whip");
        m.put("template", "neon");
        m.put("start", 2.5);
        m.put("end", 12.5);
        m.put("hookText", "Big hook");
        m.put("caption", Map.of("hi", "#ff0000", "hi2", "#00ff00", "pos", 60, "size", 120,
            "upper", true, "keywordList", List.of("money"), "emojisList", List.of(Map.of("word", "money", "emoji", "💰"))));
        m.put("look", Map.of("preset", "cinematic", "brightness", 110, "vignette", 30, "bars", true));
        m.put("audio", Map.of("enhance", false, "music", true, "musicVolume", 15));
        m.put("pieces", List.of(
            Map.of("start", 2.5, "end", 6.0, "speed", 2.0, "volume", 0.5),
            Map.of("start", 8.0, "end", 12.5, "speed", 5.0, "volume", 1.0)));
        m.put("overlays", List.of(Map.of("type", "title", "text", "Hello", "start", 0, "end", 2, "xPct", 50, "yPct", 10, "sizePct", 8)));
        m.put("export", Map.of("format", "webm", "resolution", "720p", "includeSrt", false));
        m.put("camPos", "bottom");
        m.put("camSplit", 60);
        m.put("zoomStyle", "punch");
        m.put("zoomIntensity", 150);
        m.put("camBox", Map.of("x", 0.1, "y", 0.2, "w", 0.3, "h", 0.4));
        m.put("gameBox", Map.of("x", 0.0, "y", 0.5, "w", 1.0, "h", 0.5));

        StudioEditConfig c = StudioEditConfig.fromMap(m);
        assertEquals("16:9", c.aspect);
        assertEquals("split", c.layout);
        assertArrayEquals(new int[]{1280, 720}, c.targetSize());
        assertEquals("neon", c.template);
        assertEquals(2.5, c.start);
        assertEquals(12.5, c.end);
        assertEquals("Big hook", c.hookText);
        assertEquals("#ff0000", c.hi);
        assertEquals("#00ff00", c.hi2);
        assertEquals(60, c.pos);
        assertEquals(120, c.size);
        assertEquals(1, c.keywordList.size());
        assertEquals("💰", c.emojiMap.get("money"));
        assertEquals("cinematic", c.lookPreset);
        assertEquals(110, c.brightness);
        assertEquals(30, c.vignette);
        assertTrue(c.bars);
        assertFalse(c.enhance);
        assertTrue(c.music);
        assertEquals(15, c.musicVolume);
        assertEquals(2, c.pieces.size());
        assertEquals(2.0, c.pieces.get(0).speed);
        assertEquals(0.5, c.pieces.get(0).volume);
        assertEquals(3.0, c.pieces.get(1).speed, "speed clamped to 3x");
        assertEquals(1, c.overlays.size());
        assertEquals("title", c.overlays.get(0).type);
        assertEquals("webm", c.format);
        assertEquals("720p", c.resolution);
        assertFalse(c.includeSrt);
        assertFalse(c.splitCamTop);
        assertEquals(60, c.camSplitPct);
        assertEquals("punch", c.zoomStyle);
        assertEquals(150, c.zoomIntensity);
        assertNotNull(c.camBox);
        assertEquals(0.1, c.camBox.x());
        assertEquals(0.4, c.camBox.h());
        assertNotNull(c.gameBox);
        assertEquals(1.0, c.gameBox.w());
        assertEquals(3.25, c.totalOutputDuration(), 0.01); // 1.75s at 2x + 1.5s (3x clamp) for the second piece
    }

    @Test
    void parsesWrappedClipmintConfig() {
        Map<String, Object> cm = new LinkedHashMap<>();
        cm.put("tpl", "clean");
        cm.put("hi", "#a6ff00");
        cm.put("hi2", "#ff6a3d");
        cm.put("pos", 75);
        cm.put("size", 90);
        cm.put("upper", false);
        cm.put("trans", "dip");
        cm.put("camBox", Map.of("x", 0.7, "y", 0.02, "w", 0.28, "h", 0.3));
        cm.put("gameBox", Map.of("x", 0.0, "y", 0.3, "w", 1.0, "h", 0.7));
        cm.put("zoomStyle", "smart");
        cm.put("zoomIntensity", 120);
        cm.put("segs", List.of(
            Map.of("a", 0.0, "b", 4.0, "speed", 1.0, "vol", 100),
            Map.of("a", 5.0, "b", 9.0, "speed", 1.5, "vol", 50)));
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("aspect", "1:1");
        wrapper.put("clipmint", cm);
        StudioEditConfig c = StudioEditConfig.fromMap(wrapper);
        assertEquals("1:1", c.aspect);
        assertEquals("clean", c.template);
        assertEquals("#a6ff00", c.hi);
        assertEquals(75, c.pos);
        assertEquals("dip", c.transition);
        assertEquals(2, c.pieces.size());
        assertEquals(0.5, c.pieces.get(1).volume);
        assertEquals(1.5, c.pieces.get(1).speed);
        assertNotNull(c.camBox);
        assertEquals(0.7, c.camBox.x());
        assertNotNull(c.gameBox);
        assertEquals(0.7, c.gameBox.h());
        assertEquals("smart", c.zoomStyle);
        assertEquals(120, c.zoomIntensity);
    }

    @Test
    void mediaOverlaysAllowLargeSizeAndMotionFlags() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("overlays", List.of(
            Map.of("type", "broll", "assetId", "a1", "start", 1, "end", 3, "fullscreen", true,
                "motion", "kenburns", "sizePct", 100),
            Map.of("type", "broll", "assetId", "v1", "start", 4, "end", 6,
                "motion", "none", "sizePct", 42),
            Map.of("type", "title", "text", "Hi", "sizePct", 99)));
        StudioEditConfig c = StudioEditConfig.fromMap(m);
        assertEquals(3, c.overlays.size());
        assertTrue(c.overlays.get(0).fullscreen);
        assertEquals("kenburns", c.overlays.get(0).motion);
        assertEquals(100, c.overlays.get(0).sizePct);
        assertFalse(c.overlays.get(1).fullscreen);
        assertEquals("none", c.overlays.get(1).motion);
        assertEquals(42, c.overlays.get(1).sizePct);
        assertEquals(20, c.overlays.get(2).sizePct, "text overlays still clamp to 20");
    }

    @Test
    void invalidValuesFallBackToDefaults() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("aspect", "bogus");
        m.put("layout", "unknown");
        m.put("resolution", "4k");
        m.put("caption", Map.of("hi", "rgba(0,0,0)", "pos", 500, "size", 1));
        StudioEditConfig c = StudioEditConfig.fromMap(m);
        assertEquals("9:16", c.aspect);
        assertEquals("auto", c.layout);
        assertEquals("1080p", c.resolution);
        assertNull(c.hi, "invalid color ignored -> template default");
        assertEquals(95, c.pos);
        assertEquals(40, c.size);
    }
}
