package com.openvideoclipper.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SubtitleParserTest {

    @Test
    void parsesSrt() {
        String srt = "1\n00:00:01,000 --> 00:00:03,500\nHello <i>world</i>\n\n2\n00:00:04,000 --> 00:00:06,250\nSecond line\nwraps here\n\n";
        List<SubtitleParser.Cue> cues = SubtitleParser.parse(srt);
        assertEquals(2, cues.size());
        assertEquals(1.0, cues.get(0).start(), 0.001);
        assertEquals(3.5, cues.get(0).end(), 0.001);
        assertEquals("Hello world", cues.get(0).text());
        assertEquals(4.0, cues.get(1).start(), 0.001);
        assertEquals(6.25, cues.get(1).end(), 0.001);
        assertEquals("Second line wraps here", cues.get(1).text());
    }

    @Test
    void parsesVttWithSettingsAndNoHours() {
        String vtt = "WEBVTT\n\n00:01.000 --> 00:02.500 align:start position:0%\nFirst cue\n\n00:00:05.000 --> 00:00:07.000\nSecond &amp; cue\n";
        List<SubtitleParser.Cue> cues = SubtitleParser.parse(vtt);
        assertEquals(2, cues.size());
        assertEquals(1.0, cues.get(0).start(), 0.001);
        assertEquals(2.5, cues.get(0).end(), 0.001);
        assertEquals("First cue", cues.get(0).text());
        assertEquals(5.0, cues.get(1).start(), 0.001);
        assertEquals("Second & cue", cues.get(1).text());
    }

    @Test
    void ignoresInvalidCues() {
        String junk = "not subtitles\n\n99\n00:00:05,000 --> 00:00:04,000\nbackwards\n";
        List<SubtitleParser.Cue> cues = SubtitleParser.parse(junk);
        assertTrue(cues.isEmpty());
    }
}
