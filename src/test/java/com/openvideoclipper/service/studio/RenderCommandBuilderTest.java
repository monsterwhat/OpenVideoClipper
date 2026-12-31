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
        java.nio.file.Path sfx = java.nio.file.Files.createTempFile("ovc-sfx", ".wav");
        in.sfxFiles.put("pop", sfx);
        in.sfxCues = List.of(new SfxScheduler.Cue("pop", 1.0, 0.5), new SfxScheduler.Cue("pop", 3.0, 0.5));
        try {
            RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
            String f = plan.filterScript();
            assertTrue(f.contains("sidechaincompress"));
            assertTrue(f.contains("amix=inputs=2"));
            assertTrue(f.contains("volume=0.25"));
            assertTrue(f.contains("adelay=1000|1000"));
            assertTrue(f.contains("adelay=3000|3000"));
            assertTrue(f.contains("amix=inputs=3"));
        } finally {
            java.nio.file.Files.deleteIfExists(in.musicFile);
            java.nio.file.Files.deleteIfExists(sfx);
        }
    }

    @Test
    void cropKeyframesProducePiecewiseExpression() {
        RenderCommandBuilder.Input in = baseInput();
        in.cropKeyframes = List.of(
            new AutoReframe.CropKeyframe(0.0, 0.2, 0.5),
            new AutoReframe.CropKeyframe(4.0, 0.8, 0.5),
            new AutoReframe.CropKeyframe(10.0, 0.5, 0.6));
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        String f = plan.filterScript();
        assertTrue(f.contains("crop=1080:1920:'(in_w-out_w)*max(0,min(1,if(lt(t,4)"), f);
        assertTrue(f.contains("if(lt(t,10)"), f);
        assertTrue(f.contains(":'(in_h-out_h)*max(0,min(1,if(lt(t,4)"), f);
    }

    @Test
    void bundledFontsDirAndDrawtextFontFiles() {
        RenderCommandBuilder.Input in = baseInput();
        in.assFontsDir = "fonts";
        in.fontFiles.put(NativeFonts.POPPINS_BOLD, "fonts/poppins-bold.ttf");
        in.fontFiles.put(NativeFonts.ARCHIVO_BLACK, "fonts/archivo-black.ttf");
        Overlay text = new Overlay();
        text.type = "text"; text.text = "Hello"; text.start = 0; text.end = 2;
        Overlay title = new Overlay();
        title.type = "title"; title.text = "BIG"; title.start = 0; title.end = 2;
        in.cfg.overlays = List.of(text, title);
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        String f = plan.filterScript();
        assertTrue(f.contains("ass=captions.ass:fontsdir='fonts'"), f);
        assertTrue(f.contains("drawtext=fontfile='fonts/poppins-bold.ttf'"), f);
        assertTrue(f.contains("drawtext=fontfile='fonts/archivo-black.ttf'"), f);
    }

    @Test
    void emojiPngOverlayInputsAndTiming() throws Exception {
        RenderCommandBuilder.Input in = baseInput();
        Path png = java.nio.file.Files.createTempFile("ovc-emoji", ".png");
        try {
            in.emojiOverlays = List.of(new RenderCommandBuilder.EmojiOverlay(
                png, 1.2, 2.5, 540, 1100, 200, 180));
            RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
            String f = plan.filterScript();
            assertTrue(plan.args().contains("-loop"), plan.args().toString());
            assertTrue(f.contains("format=rgba[emo0S]"), f);
            assertTrue(f.contains("overlay=x=440:y=1010:enable='between(t,1.2,2.5)'"), f);
            assertTrue(f.contains("eof_action=pass[vemo0]"), f);
        } finally {
            java.nio.file.Files.deleteIfExists(png);
        }
    }

    @Test
    void animatedEmojiSequenceIsTimeShiftedAndHoldsLastFrame() throws Exception {
        RenderCommandBuilder.Input in = baseInput();
        Path dir = java.nio.file.Files.createTempDirectory("ovc-emoji-anim");
        Path png = dir.resolve("emoji-0.png");
        try {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(20, 20,
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
            javax.imageio.ImageIO.write(img, "png", png.toFile());
            Path pattern = dir.resolve("emoji-0-%03d.png");
            for (int i = 0; i < 3; i++) {
                java.nio.file.Files.copy(png, Path.of(String.format(pattern.toString(), i)));
            }
            in.emojiOverlays = List.of(new RenderCommandBuilder.EmojiOverlay(
                png, pattern, 3, 15, 1.2, 2.5, 540, 1100, 200, 180));
            RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
            String f = plan.filterScript();
            assertTrue(plan.args().contains("-framerate"), plan.args().toString());
            assertTrue(plan.args().contains("15"), plan.args().toString());
            assertTrue(plan.args().contains(pattern.toAbsolutePath().toString()), plan.args().toString());
            assertTrue(f.contains("setpts=PTS+1.2/TB[emo0S]"), f);
            assertTrue(f.contains("eof_action=repeat:shortest=0[vemo0]"), f);
        } finally {
            try (var stream = java.nio.file.Files.walk(dir)) {
                stream.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { java.nio.file.Files.deleteIfExists(p); } catch (Exception ignored) { }
                });
            }
        }
    }

    @Test
    void animatedEmojiWithMissingFramesFallsBackToStaticLoop() throws Exception {
        RenderCommandBuilder.Input in = baseInput();
        Path dir = java.nio.file.Files.createTempDirectory("ovc-emoji-missing");
        Path png = dir.resolve("emoji-0.png");
        try {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(8, 8,
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
            javax.imageio.ImageIO.write(img, "png", png.toFile());
            Path pattern = dir.resolve("emoji-0-%03d.png");
            in.emojiOverlays = List.of(new RenderCommandBuilder.EmojiOverlay(
                png, pattern, 3, 15, 1.0, 2.0, 50, 50, 40, 40));
            RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
            String f = plan.filterScript();
            assertFalse(f.contains("setpts=PTS+1/TB"));
            assertTrue(f.contains("overlay=x=30:y=30:enable='between(t,1,2)':eof_action=pass[vemo0]"), f);
        } finally {
            try { java.nio.file.Files.deleteIfExists(png); } catch (Exception ignored) { }
            try { java.nio.file.Files.deleteIfExists(dir); } catch (Exception ignored) { }
        }
    }

    @Test
    void progressBarDrawsTrackAndFill() {
        RenderCommandBuilder.Input in = baseInput();
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        String f = plan.filterScript();
        assertTrue(f.contains("color=white@0.25:t=fill[vprogtrack]"), f);
        assertTrue(f.contains("color=#ffd600@1.0:t=fill[vprog]"), f);
    }

    @Test
    void smartZoomEventsAddScaleCropWrapperAfterLayout() {
        RenderCommandBuilder.Input in = baseInput();
        in.zoomEvents = List.of(
            new SmartZoom.ZoomEvent("cut", 2.0, 2.0, 1.07, "Zoom cut (in)"),
            new SmartZoom.ZoomEvent("punch", 3.0, 4.0, 1.12, "Punch-in"));
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        String f = plan.filterScript();
        int layout = f.indexOf("force_original_aspect_ratio=increase");
        int zoom = f.indexOf("[vlayout]scale=w='2*trunc(1080*(");
        int look = f.indexOf("[vzoom]eq=");
        assertTrue(layout >= 0 && zoom > layout && look > zoom, f);
        assertTrue(f.contains(":eval=frame,crop=1080:1920:x='(in_w-out_w)/2':y='(in_h-out_h)/2',setsar=1[vzoom]"), f);
        assertTrue(f.contains("gte(t,2)"), f);
        assertTrue(f.contains("between(t,3,4.45)"), f);
    }

    @Test
    void staticCropFallbackWhenNoKeyframes() {
        RenderCommandBuilder.Input in = baseInput();
        in.cropLeftFraction = 0.3;
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        assertTrue(plan.filterScript().contains("crop=1080:1920:'(in_w-out_w)*0.3':'(in_h-out_h)*0.5'"));
        assertEquals("0.5", RenderCommandBuilder.cropAxisExpr(List.of(), 0.5, true));
        assertEquals("0.25", RenderCommandBuilder.cropAxisExpr(
            List.of(new AutoReframe.CropKeyframe(0, 0.25, 0.25)), 0.5, true));
    }

    @Test
    void brollFullscreenKenBurnsAndVideoMotion() {
        RenderCommandBuilder.Input in = baseInput();
        com.openvideoclipper.service.studio.StudioEditConfig.Overlay img = new com.openvideoclipper.service.studio.StudioEditConfig.Overlay();
        img.type = "broll"; img.text = ""; img.start = 1; img.end = 4; img.assetId = "a1";
        img.fullscreen = true; img.motion = "kenburns"; img.sizePct = 100;
        com.openvideoclipper.service.studio.StudioEditConfig.Overlay vid = new com.openvideoclipper.service.studio.StudioEditConfig.Overlay();
        vid.type = "broll"; vid.text = ""; vid.start = 5; vid.end = 8; vid.assetId = "v1";
        vid.fullscreen = false; vid.motion = "kenburns"; vid.sizePct = 40; vid.xPct = 70; vid.yPct = 15;
        in.cfg.overlays = List.of(img, vid);
        java.nio.file.Path imgFile = java.nio.file.Paths.get("tests/fixture.mp4"); // existence only; type checked by ext below
        // Use temp image/video paths that exist with image/video extensions
        try {
            java.nio.file.Path tmpImg = java.nio.file.Files.createTempFile("ovc-broll", ".png");
            java.nio.file.Path tmpVid = java.nio.file.Files.createTempFile("ovc-broll", ".mp4");
            in.assets.put("a1", tmpImg);
            in.assets.put("v1", tmpVid);
            in.assetDimensions.put("a1", new int[]{800, 600});
            RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
            String f = plan.filterScript();
            assertTrue(f.contains("zoompan=z='min(zoom+0.0010,1.16)'"), f);
            assertTrue(f.contains("s=1080x1920"), f);
            assertTrue(f.contains("setpts=PTS+1/TB[ov"), f);
            assertTrue(f.contains("sin(t/4)"), f);
            assertTrue(f.contains("setpts=PTS+5/TB[ov"), f);
            assertTrue(f.contains("overlay=x=0:y=0:enable='between(t,1,4)'"), f);
            assertTrue(f.contains("eof_action=pass"), f);
            java.nio.file.Files.deleteIfExists(tmpImg);
            java.nio.file.Files.deleteIfExists(tmpVid);
        } catch (Exception e) {
            fail(e);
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
