package com.openvideoclipper.service.studio;

import com.openvideoclipper.service.studio.StudioEditConfig.Overlay;
import com.openvideoclipper.service.studio.StudioEditConfig.Piece;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RenderCommandBuilderTest {

    private RenderCommandBuilder.Input baseInput() {
        RenderCommandBuilder.Input in = new RenderCommandBuilder.Input();
        in.cfg = new StudioEditConfig();
        in.cfg.aspect = "9:16";
        in.cfg.resolution = "1080p";
        in.cfg.template = "hustle";
        in.sourceVideo = Path.of("input.mp4");
        in.output = Path.of("out.mp4");
        in.pieces = List.of(new Piece(10, 20, 1.0, 1.0));
        in.totalDuration = 10;
        in.hasAudio = true;
        in.sourceWidth = 1920;
        in.sourceHeight = 1080;
        return in;
    }

    @Test
    void basicVerticalRenderPlan() {
        RenderCommandBuilder.Input in = baseInput();
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        assertEquals("ffmpeg", plan.args().get(0));
        assertTrue(plan.args().contains("libx264"));
        assertTrue(plan.args().contains("-filter_complex"));
        assertTrue(plan.args().contains("[vfinal]"));
        assertTrue(plan.args().contains("[afinal]"));
        assertTrue(plan.args().get(plan.args().size() - 1).endsWith("out.mp4"));
        String f = plan.filterScript();
        assertTrue(f.contains("trim=start=10:end=20"));
        assertTrue(f.contains("scale=1080:1920:force_original_aspect_ratio=increase"));
        assertTrue(f.contains("ass=captions.ass"));
        assertTrue(f.contains("loudnorm"));
        assertEquals(10.0, plan.duration(), 0.01);
    }

    @Test
    void squareFitAndWebm() {
        RenderCommandBuilder.Input in = baseInput();
        in.cfg.aspect = "1:1";
        in.cfg.resolution = "720p";
        in.cfg.layout = "fit";
        in.cfg.format = "webm";
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        assertTrue(plan.filterScript().contains("scale=720:720:force_original_aspect_ratio=decrease"));
        assertTrue(plan.filterScript().contains("pad=720:720"));
        assertTrue(plan.args().contains("libvpx-vp9"));
        assertTrue(plan.args().contains("libopus"));
    }

    @Test
    void horizontalDefaultSize() {
        RenderCommandBuilder.Input in = baseInput();
        in.cfg.aspect = "16:9";
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        assertTrue(plan.filterScript().contains("scale=1920:1080:force_original_aspect_ratio=increase"));
    }

    @Test
    void multiPieceUsesTransitions() {
        RenderCommandBuilder.Input in = baseInput();
        in.cfg.transition = "zoom";
        in.pieces = List.of(new Piece(0, 4, 1.0, 1.0), new Piece(6, 12, 2.0, 0.8));
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        String f = plan.filterScript();
        assertTrue(f.contains("xfade=transition=zoomin"));
        assertTrue(f.contains("acrossfade"));
        assertTrue(f.contains("atempo=2"));
        assertTrue(f.contains("volume=0.8"));
        assertEquals(6.7, plan.duration(), 0.01); // 4s + 3s minus a 0.3s xfade overlap
    }

    @Test
    void lookPresetVignetteGrainBars() {
        RenderCommandBuilder.Input in = baseInput();
        in.cfg.lookPreset = "noir";
        in.cfg.bars = true;
        in.cfg.brightness = 120;
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        String f = plan.filterScript();
        assertTrue(f.contains("eq=brightness="));
        assertTrue(f.contains("vignette=angle=PI/4"));
        assertTrue(f.contains("noise=alls="));
        assertTrue(f.contains("drawbox=x=0:y=0"));
    }

    @Test
    void splitLayoutStacksBoxes() {
        RenderCommandBuilder.Input in = baseInput();
        in.cfg.layout = "split";
        in.cfg.camSplitPct = 60;
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        String f = plan.filterScript();
        assertTrue(f.contains("split=2[spA][spB]"));
        assertTrue(f.contains("vstack=inputs=2"));
    }

    @Test
    void textOverlayAndProgressBar() {
        RenderCommandBuilder.Input in = baseInput();
        Overlay ov = new Overlay();
        ov.type = "title";
        ov.text = "Big: Title";
        ov.start = 0.5; ov.end = 3; ov.xPct = 50; ov.yPct = 12; ov.sizePct = 8; ov.color = "#ffee00";
        in.cfg.overlays = List.of(ov);
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        String f = plan.filterScript();
        assertTrue(f.contains("drawtext="));
        assertTrue(f.contains("enable='between(t,0.5,3)'"));
        assertTrue(f.contains("drawtext=") && f.contains("Big\\: Title"));
        assertTrue(f.contains("w='iw*min(t/10,1)'"));
    }

    @Test
    void musicDuckingAndSfx() throws Exception {
        RenderCommandBuilder.Input in = baseInput();
        in.cfg.music = true;
        in.cfg.musicVolume = 25;
        in.musicFile = java.nio.file.Files.createTempFile("ovc-music", ".wav");
        in.hookSfxFile = java.nio.file.Files.createTempFile("ovc-sfx", ".wav");
        try {
            RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
            String f = plan.filterScript();
            assertTrue(f.contains("sidechaincompress"));
            assertTrue(f.contains("amix=inputs=2"));
            assertTrue(f.contains("volume=0.25"));
        } finally {
            java.nio.file.Files.deleteIfExists(in.musicFile);
            java.nio.file.Files.deleteIfExists(in.hookSfxFile);
        }
    }

    @Test
    void noAudioUsesAnullsrc() {
        RenderCommandBuilder.Input in = baseInput();
        in.hasAudio = false;
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        assertTrue(plan.filterScript().contains("anullsrc=r=48000:cl=stereo"));
    }

    @Test
    void escapeDrawtextEscapesSpecials() {
        assertEquals("a\\:b\\%c", RenderCommandBuilder.escapeDrawtext("a:b%c"));
        assertEquals("#ffdd66", RenderCommandBuilder.sanitizeColor("#fd6", "#000000"));
        assertEquals("#000000", RenderCommandBuilder.sanitizeColor("rgba(0,0,0)", "#000000"));
    }
}
