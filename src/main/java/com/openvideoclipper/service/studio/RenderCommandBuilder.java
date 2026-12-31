package com.openvideoclipper.service.studio;

import com.openvideoclipper.service.studio.StudioEditConfig.Box;
import com.openvideoclipper.service.studio.StudioEditConfig.Overlay;
import com.openvideoclipper.service.studio.StudioEditConfig.Piece;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure FFmpeg command + filter-graph builder for the native studio renderer.
 * Unit-testable: takes all paths/values in an Input and returns args + filter script.
 */
public class RenderCommandBuilder {

    public record EmojiOverlay(Path png, Path framePattern, int frameCount, int fps,
                               double start, double end,
                               int centerX, int centerY, int width, int height) {
        public EmojiOverlay(Path png, double start, double end,
                            int centerX, int centerY, int width, int height) {
            this(png, null, 0, 0, start, end, centerX, centerY, width, height);
        }
        public boolean animated() {
            return framePattern != null && frameCount > 1 && fps > 0;
        }
    }

    public static class Input {
        public StudioEditConfig cfg = new StudioEditConfig();
        public Path sourceVideo;
        public Path output;
        public Path musicFile;
        public Path logoFile;
        public Map<String, Path> assets = new HashMap<>();
        /** Image dimensions (width,height) per asset id, used for B-roll aspect and Ken Burns. */
        public Map<String, int[]> assetDimensions = new HashMap<>();
        /** Synthesized SFX files by cue type (pop/ding/whoosh/impact). */
        public Map<String, Path> sfxFiles = new HashMap<>();
        public List<SfxScheduler.Cue> sfxCues = new ArrayList<>();
        /** Relative/absolute directory containing bundled native TTF fonts for libass. */
        public String assFontsDir = "";
        /** Family name -> relative fontfile path used by drawtext overlays. */
        public Map<String, String> fontFiles = new HashMap<>();
        public List<EmojiOverlay> emojiOverlays = new ArrayList<>();
        public List<Piece> pieces = new ArrayList<>();
        public double totalDuration = 10;
        public boolean hasAudio = true;
        public double sourceWidth = 1280;
        public double sourceHeight = 720;
        public double cropLeftFraction = 0.5;
        public double cropTopFraction = 0.5;
        /** Per-frame crop-center keyframes in output time; empty = static crop. */
        public List<AutoReframe.CropKeyframe> cropKeyframes = new ArrayList<>();
        public String assFileName = "captions.ass";
        public String filterFileName = "filter.txt";
        public String hookText = "";
        public String ctaText = "";
        public String progressColor = "#ffd600";
        /** Smart zoom punch-ins / zoom cuts on the output timeline (Clipmint zoomStyle). */
        public List<SmartZoom.ZoomEvent> zoomEvents = new ArrayList<>();
        /** Hardware H.264 encoder for MP4 output (NONE = libx264; ignored for WebM/VP9). */
        public HwAccelProvider hwAccelProvider = HwAccelProvider.NONE;
        /** Whether to attempt hardware decode on the main source input (graceful runtime fallback). */
        public boolean useHwDecode = false;
        public String vaapiDevice = HwAccelProvider.VAAPI_DEFAULT_DEVICE;
    }

    public record Plan(List<String> args, String filterScript, double duration) {}

    private static final Map<String, String> XFADE = Map.of(
        "zoom", "zoomin",
        "flash", "fadewhite",
        "whip", "wipeleft",
        "glitch", "pixelize",
        "dip", "fadeblack",
        "fade", "fade"
    );

    public static Plan build(Input in) {
        StudioEditConfig cfg = in.cfg;
        int W = cfg.targetSize()[0];
        int H = cfg.targetSize()[1];

        List<String> args = new ArrayList<>();
        List<String> filters = new ArrayList<>();
        HwAccelProvider hw = "webm".equalsIgnoreCase(cfg.format)
            ? HwAccelProvider.NONE
            : (in.hwAccelProvider == null ? HwAccelProvider.NONE : in.hwAccelProvider);

        args.add("ffmpeg");
        args.add("-y");
        args.add("-hide_banner");
        args.add("-nostats");
        if (hw == HwAccelProvider.VAAPI) {
            args.add("-vaapi_device");
            args.add(in.vaapiDevice == null || in.vaapiDevice.isBlank()
                ? HwAccelProvider.VAAPI_DEFAULT_DEVICE : in.vaapiDevice);
        }
        if (hw != HwAccelProvider.NONE && in.useHwDecode) {
            args.addAll(HwAccelProvider.hwDecodeArgs(hw));
        }

        // Input 0: source video
        args.add("-i");
        args.add(in.sourceVideo.toAbsolutePath().toString());
        int nextInput = 1;

        // Optional music input (looped)
        int musicIdx = -1;
        if (cfg.music && in.musicFile != null && Files.exists(in.musicFile)) {
            args.add("-stream_loop"); args.add("-1");
            args.add("-i");
            args.add(in.musicFile.toAbsolutePath().toString());
            musicIdx = nextInput++;
        }

        // Optional logo input (single image)
        int logoIdx = -1;
        if (in.logoFile != null && Files.exists(in.logoFile)) {
            args.add("-loop"); args.add("1");
            args.add("-i");
            args.add(in.logoFile.toAbsolutePath().toString());
            logoIdx = nextInput++;
        }

        // Scheduled SFX inputs (one input per cue; small cues count)
        List<Integer> sfxInputIdx = new ArrayList<>();
        for (SfxScheduler.Cue cue : in.sfxCues) {
            Path p = in.sfxFiles.get(cue.type());
            if (p == null || !Files.exists(p)) {
                sfxInputIdx.add(null);
                continue;
            }
            args.add("-i");
            args.add(p.toAbsolutePath().toString());
            sfxInputIdx.add(nextInput++);
        }

        // Emoji PNG / animated frame-sequence overlay inputs (color emoji rendered by EmojiRenderService)
        List<Boolean> emojiAnimated = new ArrayList<>();
        List<Integer> emojiInputIdx = new ArrayList<>();
        for (EmojiOverlay eo : in.emojiOverlays) {
            if (eo == null || eo.png() == null || !Files.exists(eo.png())) {
                emojiInputIdx.add(null);
                emojiAnimated.add(false);
                continue;
            }
            boolean animated = eo.animated();
            if (animated) {
                String pattern = eo.framePattern().toAbsolutePath().toString();
                Path first = Path.of(String.format(pattern, 0));
                Path last = Path.of(String.format(pattern, eo.frameCount() - 1));
                if (!Files.exists(first) || !Files.exists(last)) animated = false;
            }
            if (animated) {
                // Color emoji already includes alpha: render a short RGBA frame sequence at fps.
                args.add("-framerate"); args.add(String.valueOf(eo.fps()));
                args.add("-start_number"); args.add("0");
                args.add("-i"); args.add(eo.framePattern().toAbsolutePath().toString());
            } else {
                args.add("-loop");
                args.add("1");
                args.add("-i");
                args.add(eo.png().toAbsolutePath().toString());
            }
            emojiAnimated.add(animated);
            emojiInputIdx.add(nextInput++);
        }

        // Overlay media inputs
        List<Integer> overlayInputIdx = new ArrayList<>();
        Map<Integer, Boolean> overlayIsImage = new HashMap<>();
        for (Overlay ov : cfg.overlays) {
            Integer idx = null;
            if (isMediaOverlay(ov) && ov.assetId != null) {
                Path p = in.assets.get(ov.assetId);
                if (p != null && Files.exists(p)) {
                    boolean image = isImageFile(p);
                    if (image) {
                        args.add("-loop"); args.add("1");
                    }
                    args.add("-i");
                    args.add(p.toAbsolutePath().toString());
                    idx = nextInput++;
                    overlayIsImage.put(idx, image);
                }
            }
            overlayInputIdx.add(idx);
        }

        // ─── 1. Timeline pieces ────────────────────────────
        List<Piece> pieces = new ArrayList<>(in.pieces);
        if (pieces.isEmpty()) {
            Piece p = new Piece(0, in.totalDuration, 1.0, 1.0);
            pieces.add(p);
        }
        double[] outDurs = new double[pieces.size()];
        double sumDur = 0;
        for (int i = 0; i < pieces.size(); i++) {
            Piece p = pieces.get(i);
            double d = Math.max(0.05, (p.end - p.start) / Math.max(0.5, p.speed));
            outDurs[i] = d;
            sumDur += d;
        }
        boolean useXfade = pieces.size() > 1 && pieces.size() <= 8
            && cfg.transition != null && !"none".equalsIgnoreCase(cfg.transition)
            && XFADE.containsKey(cfg.transition.toLowerCase(Locale.ROOT));

        // Per-piece video/audio trims
        for (int i = 0; i < pieces.size(); i++) {
            Piece p = pieces.get(i);
            double speed = Math.max(0.5, Math.min(3.0, p.speed));
            filters.add("[0:v]trim=start=" + f(p.start) + ":end=" + f(p.end)
                + ",setpts=(PTS-STARTPTS)/" + f(speed) + "[v" + i + "]");
            if (in.hasAudio) {
                String atempo = atempoChain(speed);
                filters.add("[0:a]atrim=start=" + f(p.start) + ":end=" + f(p.end)
                    + ",asetpts=PTS-STARTPTS" + atempo
                    + ",volume=" + f(Math.max(0, Math.min(2, p.volume))) + "[a" + i + "]");
            }
        }

        String vTimeline = "vtimeline";
        String aBase = "abed";
        if (pieces.size() == 1) {
            vTimeline = "v0";
            if (in.hasAudio) aBase = "a0";
        } else if (useXfade && in.hasAudio) {
            double d = Math.min(0.3, outDurs[0] * 0.25);
            String curV = "v0";
            String curA = "a0";
            double cumulative = outDurs[0];
            for (int i = 1; i < pieces.size(); i++) {
                double transDur = Math.min(0.3, Math.min(outDurs[i - 1], outDurs[i]) * 0.25);
                double offset = Math.max(0, cumulative - transDur);
                String nextV = "vx" + i;
                String nextA = "ax" + i;
                String xf = XFADE.getOrDefault(cfg.transition.toLowerCase(Locale.ROOT), "fade");
                filters.add("[" + curV + "][v" + i + "]xfade=transition=" + xf + ":duration=" + f(transDur)
                    + ":offset=" + f(offset) + "[" + nextV + "]");
                filters.add("[" + curA + "][a" + i + "]acrossfade=d=" + f(transDur) + "[" + nextA + "]");
                cumulative = offset + outDurs[i];
                curV = nextV;
                curA = nextA;
                d = transDur;
            }
            vTimeline = curV;
            aBase = curA;
            sumDur = cumulative;
        } else if (useXfade && !in.hasAudio) {
            String curV = "v0";
            double cumulative = outDurs[0];
            for (int i = 1; i < pieces.size(); i++) {
                double transDur = Math.min(0.3, Math.min(outDurs[i - 1], outDurs[i]) * 0.25);
                double offset = Math.max(0, cumulative - transDur);
                String nextV = "vx" + i;
                String xf = XFADE.getOrDefault(cfg.transition.toLowerCase(Locale.ROOT), "fade");
                filters.add("[" + curV + "][v" + i + "]xfade=transition=" + xf + ":duration=" + f(transDur)
                    + ":offset=" + f(offset) + "[" + nextV + "]");
                cumulative = offset + outDurs[i];
                curV = nextV;
            }
            vTimeline = curV;
            sumDur = cumulative;
        } else {
            StringBuilder concatIn = new StringBuilder();
            for (int i = 0; i < pieces.size(); i++) {
                concatIn.append("[v").append(i).append("]");
                if (in.hasAudio) concatIn.append("[a").append(i).append("]");
            }
            filters.add(concatIn + "concat=n=" + pieces.size() + ":v=1:a=" + (in.hasAudio ? 1 : 0)
                + "[vtimeline]" + (in.hasAudio ? "[atr]" : ""));
            if (in.hasAudio) aBase = "atr";
        }
        if (!in.hasAudio) {
            filters.add("anullsrc=r=48000:cl=stereo,atrim=duration=" + f(sumDur) + "[abed]");
        }

        // ─── 2. Reframe / layout ───────────────────────────
        String vCur = vTimeline;
        String vLayout;
        if ("split".equals(cfg.layout)) {
            Box cam = cfg.camBox != null ? cfg.camBox : new Box(0.25, 0.02, 0.5, 0.42);
            Box game = cfg.gameBox != null ? cfg.gameBox : new Box(0.0, 0.35, 1.0, 0.65);
            int topH = even(H * cfg.camSplitPct / 100.0);
            int botH = H - topH;
            boolean camTop = cfg.splitCamTop;
            Box topBox = camTop ? cam : game;
            Box botBox = camTop ? game : cam;
            filters.add("[" + vCur + "]split=2[spA][spB]");
            filters.add("[spA]crop=iw*" + f(topBox.w) + ":ih*" + f(topBox.h) + ":iw*" + f(topBox.x) + ":ih*" + f(topBox.y)
                + ",scale=" + W + ":" + topH + ":force_original_aspect_ratio=increase,crop=" + W + ":" + topH + "[spTop]");
            filters.add("[spB]crop=iw*" + f(botBox.w) + ":ih*" + f(botBox.h) + ":iw*" + f(botBox.x) + ":ih*" + f(botBox.y)
                + ",scale=" + W + ":" + botH + ":force_original_aspect_ratio=increase,crop=" + W + ":" + botH + "[spBot]");
            filters.add("[spTop][spBot]vstack=inputs=2,setsar=1[vlayout]");
            vLayout = "vlayout";
        } else {
            double zoom = cfg.zoom > 100 ? cfg.zoom / 100.0 : 1.0;
            if ("fit".equals(cfg.layout)) {
                filters.add("[" + vCur + "]scale=" + W + ":" + H + ":force_original_aspect_ratio=decrease"
                    + ",pad=" + W + ":" + H + ":(ow-iw)/2:(oh-ih)/2:color=black,setsar=1[vlayout]");
            } else {
                String preScale = zoom > 1.001 ? "scale=iw*" + f(zoom) + ":ih*" + f(zoom) + "," : "";
                String xFrac = cropAxisExpr(in.cropKeyframes, in.cropLeftFraction, true);
                String yFrac = cropAxisExpr(in.cropKeyframes, in.cropTopFraction, false);
                filters.add("[" + vCur + "]" + preScale + "scale=" + W + ":" + H
                    + ":force_original_aspect_ratio=increase,crop=" + W + ":" + H
                    + ":'(in_w-out_w)*" + xFrac + "':'(in_h-out_h)*" + yFrac + "',setsar=1[vlayout]");
            }
            vLayout = "vlayout";
        }

        // ─── 2b. Smart zoom wrapper (punch-ins + zoom cuts) ───
        // Applied after layout/reframe so it wraps the reframed or letterboxed frame;
        // looks/captions/overlays render on top at the final W×H.
        if (in.zoomEvents != null && !in.zoomEvents.isEmpty()) {
            String zExpr = SmartZoom.ffmpegExpr(in.zoomEvents);
            filters.add("[" + vLayout + "]scale=w='2*trunc(" + W + "*(" + zExpr + ")/2)':h='2*trunc("
                + H + "*(" + zExpr + ")/2)':eval=frame,crop=" + W + ":" + H
                + ":x='(in_w-out_w)/2':y='(in_h-out_h)/2',setsar=1[vzoom]");
            vLayout = "vzoom";
        }

        // ─── 3. Look filters ───────────────────────────────
        double bri = 100, con = 100, sat = 100, gamma = 1.0;
        double vig = cfg.vignette, grain = cfg.grain;
        String preset = cfg.lookPreset == null ? "none" : cfg.lookPreset.toLowerCase(Locale.ROOT);
        double cbRs = 0, cbBs = 0, cbRm = 0, cbBm = 0;
        switch (preset) {
            case "vivid" -> { sat += 30; con += 10; }
            case "pop" -> { sat += 45; con += 15; gamma = 1.05; }
            case "warm" -> { cbRs += 0.12; cbBs -= 0.10; sat += 5; }
            case "cool" -> { cbBs += 0.12; cbRs -= 0.08; }
            case "cinematic" -> { con += 15; sat -= 10; cbBs += 0.06; cbRs += 0.05; vig = Math.max(vig, 40); }
            case "vintage" -> { sat -= 25; con -= 5; gamma = 1.10; cbRm += 0.15; cbBm -= 0.05; grain = Math.max(grain, 8); vig = Math.max(vig, 30); }
            case "noir" -> { sat = 0; con += 25; grain = Math.max(grain, 5); vig = Math.max(vig, 40); }
            case "fresh" -> { sat += 12; bri += 5; gamma = 1.03; }
            default -> { }
        }
        bri = bri * cfg.brightness / 100.0;
        con = con * cfg.contrast / 100.0;
        sat = sat * cfg.saturation / 100.0;

        List<String> lookChain = new ArrayList<>();
        double eqBrightness = Math.max(-1, Math.min(1, (bri - 100) / 200.0));
        double eqContrast = Math.max(0, Math.min(2, con / 100.0));
        double eqSat = Math.max(0, Math.min(3, sat / 100.0));
        lookChain.add("eq=brightness=" + f(eqBrightness) + ":contrast=" + f(eqContrast)
            + ":saturation=" + f(eqSat) + ":gamma=" + f(gamma));
        if (Math.abs(cbRs) > 0.001 || Math.abs(cbBs) > 0.001 || Math.abs(cbRm) > 0.001 || Math.abs(cbBm) > 0.001) {
            lookChain.add("colorbalance=rs=" + f(cbRs) + ":bs=" + f(cbBs) + ":rm=" + f(cbRm) + ":bm=" + f(cbBm));
        }
        if (vig > 0) {
            lookChain.add("vignette=angle=PI/4");
        }
        if (grain > 0) {
            lookChain.add("noise=alls=" + (int) Math.round(Math.max(1, Math.min(50, grain))) + ":allf=t+u");
        }
        if (cfg.bars) {
            int barH = (int) Math.round(H * 0.11);
            lookChain.add("drawbox=x=0:y=0:w=iw:h=" + barH + ":color=black:t=fill");
            lookChain.add("drawbox=x=0:y=ih-" + barH + ":w=iw:h=" + barH + ":color=black:t=fill");
        }
        filters.add("[" + vLayout + "]" + String.join(",", lookChain) + "[vlook]");
        vCur = "vlook";

        // ─── 4. ASS captions (bundled OFL fonts via fontsdir) ───
        if (in.assFileName != null && !in.assFileName.isBlank()) {
            String assFilter = "[" + vCur + "]ass=" + in.assFileName;
            if (in.assFontsDir != null && !in.assFontsDir.isBlank()) {
                assFilter += ":fontsdir=" + quoteFilterPath(in.assFontsDir);
            }
            filters.add(assFilter + "[vcaps]");
            vCur = "vcaps";
        }
        for (int i = 0; i < in.emojiOverlays.size(); i++) {
            Integer eIdx = i < emojiInputIdx.size() ? emojiInputIdx.get(i) : null;
            if (eIdx == null) continue;
            EmojiOverlay eo = in.emojiOverlays.get(i);
            int ex = (int) Math.round(eo.centerX() - eo.width() / 2.0);
            int ey = (int) Math.round(eo.centerY() - eo.height() / 2.0);
            String emoSrc = "emo" + i + "S";
            String emoOut = "vemo" + i;
            boolean animated = i < emojiAnimated.size() && emojiAnimated.get(i);
            if (animated) {
                // Shift sequence start to cue time; hold the final upright frame until cue end/pop-out.
                filters.add("[" + eIdx + ":v]format=rgba,setpts=PTS+" + f(eo.start()) + "/TB[" + emoSrc + "]");
                filters.add("[" + vCur + "][" + emoSrc + "]overlay=x=" + ex + ":y=" + ey
                    + ":enable='between(t," + f(eo.start()) + "," + f(eo.end())
                    + ")':eof_action=repeat:shortest=0[" + emoOut + "]");
            } else {
                filters.add("[" + eIdx + ":v]format=rgba[" + emoSrc + "]");
                filters.add("[" + vCur + "][" + emoSrc + "]overlay=x=" + ex + ":y=" + ey
                    + ":enable='between(t," + f(eo.start()) + "," + f(eo.end()) + ")':eof_action=pass[" + emoOut + "]");
            }
            vCur = emoOut;
        }

        // ─── 5. Overlays ───────────────────────────────────
        int ovNum = 0;
        for (int oi = 0; oi < cfg.overlays.size(); oi++) {
            Overlay ov = cfg.overlays.get(oi);
            double st = Math.max(0, ov.start);
            double en = Math.min(sumDur, ov.end > 0 ? ov.end : sumDur);
            if (en <= st) continue;
            Integer idx = overlayInputIdx.get(oi);
            if (isMediaOverlay(ov) && idx != null) {
                boolean image = Boolean.TRUE.equals(overlayIsImage.get(idx));
                boolean fullscreen = ov.fullscreen;
                boolean motion = !"none".equalsIgnoreCase(ov.motion == null ? "kenburns" : ov.motion);
                int[] dims = in.assetDimensions.get(ov.assetId);
                double aspect = (dims != null && dims[0] > 0 && dims[1] > 0)
                    ? (double) dims[0] / (double) dims[1] : 16.0 / 9.0;
                int targetW;
                int targetH;
                int x;
                int y;
                if (fullscreen) {
                    targetW = even(W);
                    targetH = even(H);
                    x = 0;
                    y = 0;
                } else {
                    double sizeFactor = ov.sizePct >= 20 ? ov.sizePct : 45;
                    targetW = even(W * sizeFactor / 100.0);
                    targetH = even(targetW / Math.max(0.2, aspect));
                    if (targetH > H * 0.85) {
                        targetH = even(H * 0.85);
                        targetW = even(targetH * aspect);
                    }
                    x = (int) Math.round(W * ov.xPct / 100.0 - targetW / 2.0);
                    y = (int) Math.round(H * ov.yPct / 100.0);
                    x = Math.max(0, Math.min(Math.max(0, W - targetW), x));
                    y = Math.max(0, Math.min(Math.max(0, H - targetH), y));
                }
                String ovLabel = "ov" + (ovNum++);
                if (image) {
                    if (motion) {
                        int bigW = even(targetW * 2.0);
                        int bigH = even(targetH * 2.0);
                        filters.add("[" + idx + ":v]scale=" + bigW + ":" + bigH
                            + ":force_original_aspect_ratio=increase,crop=" + bigW + ":" + bigH
                            + ",zoompan=z='min(zoom+0.0010,1.16)':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)'"
                            + ":d=1:s=" + targetW + "x" + targetH + ":fps=30,setsar=1"
                            + ",setpts=PTS+" + f(st) + "/TB[" + ovLabel + "S]");
                    } else {
                        filters.add("[" + idx + ":v]scale=" + targetW + ":" + targetH
                            + ":force_original_aspect_ratio=increase,crop=" + targetW + ":" + targetH
                            + ",setsar=1,setpts=PTS+" + f(st) + "/TB[" + ovLabel + "S]");
                    }
                } else {
                    if (motion) {
                        int bigW = even(targetW * 1.08);
                        int bigH = even(targetH * 1.08);
                        filters.add("[" + idx + ":v]scale=" + bigW + ":" + bigH
                            + ":force_original_aspect_ratio=increase,crop=" + targetW + ":" + targetH
                            + ":'(in_w-out_w)*(0.5+0.12*sin(t/4))':'(in_h-out_h)*(0.5+0.12*cos(t/5))'"
                            + ",setsar=1,setpts=PTS+" + f(st) + "/TB[" + ovLabel + "S]");
                    } else {
                        filters.add("[" + idx + ":v]scale=" + targetW + ":" + targetH
                            + ":force_original_aspect_ratio=increase,crop=" + targetW + ":" + targetH
                            + ",setsar=1,setpts=PTS+" + f(st) + "/TB[" + ovLabel + "S]");
                    }
                }
                String next = "vov" + (ovNum++);
                String eof = image ? "" : ":eof_action=pass";
                filters.add("[" + vCur + "][" + ovLabel + "S]overlay=x=" + x + ":y=" + y
                    + ":enable='between(t," + f(st) + "," + f(en) + ")'" + eof + "[" + next + "]");
                vCur = next;
                continue;
            }
            if (isShapeOverlay(ov)) {
                String next = "vov" + (ovNum++);
                int x = (int) Math.round(W * ov.xPct / 100.0);
                int y = (int) Math.round(H * ov.yPct / 100.0);
                int bw = Math.max(20, (int) Math.round(W * 0.25));
                int bh = Math.max(20, (int) Math.round(H * 0.12));
                int xx = Math.max(0, Math.min(W - 2, x - bw / 2));
                int yy = Math.max(0, Math.min(H - 2, y));
                String col = sanitizeColor(ov.color, "#ffd600");
                String thick = "circle".equalsIgnoreCase(ov.type) || "arrow".equalsIgnoreCase(ov.type) ? "6" : "fill";
                filters.add("[" + vCur + "]drawbox=x=" + xx + ":y=" + yy + ":w=" + bw + ":h=" + (thick.equals("fill") ? bh : Math.max(8, bh))
                    + ":color=" + col + "@0.9:t=" + thick + ":enable='between(t," + f(st) + "," + f(en) + ")',"
                    + "drawbox=x=" + xx + ":y=" + yy + ":w=" + bw + ":h=" + Math.max(8, bh)
                    + ":color=" + col + "@0.9:t=" + (thick.equals("fill") ? "4" : "6")
                    + ":enable='between(t," + f(st) + "," + f(en) + ")'[" + next + "]");
                vCur = next;
                continue;
            }
            // text-ish overlays
            String text = ov.text == null ? "" : ov.text.trim();
            if (text.isEmpty()) continue;
            if ("comment".equalsIgnoreCase(ov.type)) text = "\"" + text + "\"";
            if ("upper".equalsIgnoreCase(ov.textCase)) text = text.toUpperCase(Locale.ROOT);
            String next = "vov" + (ovNum++);
            boolean pill = "pill".equalsIgnoreCase(ov.type) || "subscribe".equalsIgnoreCase(ov.type)
                || "follow".equalsIgnoreCase(ov.type) || "badge".equalsIgnoreCase(ov.type)
                || "lowerthird".equalsIgnoreCase(ov.type);
            int fontSize = (int) Math.max(18, Math.round(H * (Math.max(3, Math.min(20, ov.sizePct)) / 100.0)));
            String col = sanitizeColor(ov.color, "#ffffff");
            int xPx = (int) Math.round(W * ov.xPct / 100.0);
            int yPx = (int) Math.round(H * ov.yPct / 100.0);
            String xExpr = "lowerthird".equalsIgnoreCase(ov.type) ? "40" : pill ? "" : "w*" + f(ov.xPct / 100.0) + "-text_w/2";
            String yExpr;
            if ("lowerthird".equalsIgnoreCase(ov.type)) yExpr = "h-" + (int) Math.round(H * 0.12) + "-text_h";
            else if (pill) yExpr = "h*" + f(ov.yPct / 100.0);
            else yExpr = "h*" + f(ov.yPct / 100.0) + "-text_h/2";
            String xFinal = xExpr.isEmpty() ? (stringOrDefault(ov.position, "center").equals("left") ? "40" : "(w-text_w)/2") : xExpr;
            String fontOpt = drawtextFontOpt(ov, in);
            StringBuilder dt = new StringBuilder("drawtext=");
            dt.append(fontOpt).append(":text='").append(escapeDrawtext(text)).append("'");
            dt.append(":fontsize=").append(fontSize);
            dt.append(":fontcolor=").append(pill ? sanitizeColor(ov.background, "#0b0b0b") : col);
            if (pill) {
                dt.append(":box=1:boxcolor=").append(col).append("@0.95:boxborderw=").append(Math.max(6, fontSize / 3));
            } else {
                dt.append(":borderw=3:bordercolor=black@0.85");
            }
            dt.append(":x=").append(xFinal);
            dt.append(":y=").append(yExpr);
            dt.append(":enable='between(t,").append(f(st)).append(",").append(f(en)).append(")'");
            filters.add("[" + vCur + "]" + dt + "[" + next + "]");
            vCur = next;
        }

        // ─── 6. Progress bar (track + fill, matching wrapped Canvas) ───
        if (cfg.progressBar) {
            String pcol = sanitizeColor(in.progressColor, "#ffd600");
            int bh = Math.max(4, (int) Math.round(H * 0.007));
            filters.add("[" + vCur + "]drawbox=x=0:y=ih-" + bh + ":w=iw:h=" + bh
                + ":color=white@0.25:t=fill[vprogtrack];[vprogtrack]drawbox=x=0:y=ih-" + bh
                + ":w='iw*min(t/" + f(Math.max(0.1, sumDur)) + ",1)':h=" + bh
                + ":color=" + pcol + "@1.0:t=fill[vprog]");
            vCur = "vprog";
        }
        String vFinal = "vfinal";
        if (hw == HwAccelProvider.VAAPI) {
            // VAAPI encode needs frames uploaded to a hw surface as NV12.
            filters.add("[" + vCur + "]format=nv12,hwupload[" + vFinal + "]");
        } else {
            filters.add("[" + vCur + "]format=yuv420p[" + vFinal + "]");
        }

        // ─── 7. Audio graph ────────────────────────────────
        String aCur = aBase;
        if (cfg.enhance) {
            filters.add("[" + aCur + "]highpass=f=85,acompressor=threshold=0.06:ratio=4:attack=5:release=90"
                + ",loudnorm=I=-16:TP=-1.5:LRA=11[avoice]");
            aCur = "avoice";
        }
        if (musicIdx >= 0) {
            double mv = Math.max(0, Math.min(1, cfg.musicVolume / 100.0));
            filters.add("[" + musicIdx + ":a]atrim=0:" + f(sumDur)
                + ",asetpts=PTS-STARTPTS,volume=" + f(mv) + ",afade=t=in:st=0:d=0.6[mvol]");
            if (cfg.ducking) {
                filters.add("[" + aCur + "]asplit=2[amain][asc]");
                filters.add("[mvol][asc]sidechaincompress=threshold=0.03:ratio=8:attack=20:release=400[amduck]");
                filters.add("[amain][amduck]amix=inputs=2:duration=first:dropout_transition=0[amixed]");
                aCur = "amixed";
            } else {
                filters.add("[" + aCur + "][mvol]amix=inputs=2:duration=first:dropout_transition=0[amixed]");
                aCur = "amixed";
            }
        }
        List<String> sfxLabels = new ArrayList<>();
        for (int i = 0; i < in.sfxCues.size(); i++) {
            Integer sIdx = i < sfxInputIdx.size() ? sfxInputIdx.get(i) : null;
            if (sIdx == null) continue;
            SfxScheduler.Cue cue = in.sfxCues.get(i);
            String lbl = "sfx" + i;
            int ms = (int) Math.max(0, Math.round(cue.time() * 1000.0));
            filters.add("[" + sIdx + ":a]volume=" + f(cue.volume()) + ",adelay=" + ms + "|" + ms + "[" + lbl + "]");
            sfxLabels.add(lbl);
        }
        if (!sfxLabels.isEmpty()) {
            StringBuilder mix = new StringBuilder("[" + aCur + "]");
            for (String lbl : sfxLabels) mix.append("[").append(lbl).append("]");
            mix.append("amix=inputs=").append(sfxLabels.size() + 1)
               .append(":duration=first:dropout_transition=0[asfx]");
            filters.add(mix.toString());
            aCur = "asfx";
        }
        String aFinal = "afinal";
        filters.add("[" + aCur + "]aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo[" + aFinal + "]");

        // ─── 8. Output args ────────────────────────────────
        // Inline -filter_complex works across FFmpeg versions (FFmpeg 9 removed -filter_complex_script).
        String filterScript = String.join(";\n", filters) + "\n";
        args.add("-filter_complex");
        args.add(filterScript);
        args.add("-map");
        args.add("[" + vFinal + "]");
        args.add("-map");
        args.add("[" + aFinal + "]");
        args.add("-t");
        args.add(f(sumDur));
        if ("webm".equalsIgnoreCase(cfg.format)) {
            args.add("-c:v"); args.add("libvpx-vp9");
            args.add("-b:v"); args.add("0");
            args.add("-crf"); args.add("32");
            args.add("-row-mt"); args.add("1");
            args.add("-pix_fmt"); args.add("yuv420p");
            args.add("-c:a"); args.add("libopus");
            args.add("-b:a"); args.add("128k");
        } else {
            args.addAll(HwAccelProvider.encoderArgs(hw));
            args.add("-c:a"); args.add("aac");
            args.add("-b:a"); args.add("160k");
            args.add("-movflags"); args.add("+faststart");
        }
        args.add("-progress");
        args.add("pipe:1");
        args.add(in.output.toAbsolutePath().toString());

        return new Plan(args, filterScript, sumDur);
    }

    private static boolean isMediaOverlay(Overlay ov) {
        String t = ov.type == null ? "" : ov.type.toLowerCase(Locale.ROOT);
        return t.startsWith("image") || t.startsWith("video") || t.startsWith("broll") || t.startsWith("logo");
    }

    private static boolean isShapeOverlay(Overlay ov) {
        String t = ov.type == null ? "" : ov.type.toLowerCase(Locale.ROOT);
        return t.equals("circle") || t.equals("arrow") || t.equals("box") || t.equals("underline");
    }

    private static boolean isImageFile(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".webp")
            || n.endsWith(".gif") || n.endsWith(".bmp");
    }

    private static String atempoChain(double speed) {
        List<String> parts = new ArrayList<>();
        double remaining = speed;
        while (remaining > 2.0) {
            parts.add("atempo=2.0");
            remaining /= 2.0;
        }
        while (remaining < 0.5) {
            parts.add("atempo=0.5");
            remaining /= 0.5;
        }
        parts.add("atempo=" + f(remaining));
        int n = parts.size();
        // The first part must consume the stream, subsequent parts are chained
        if (n == 1) return "," + parts.get(0);
        return "," + String.join(",", parts);
    }

    private static String drawtextFontOpt(Overlay ov, Input in) {
        String family = NativeFonts.POPPINS_BOLD;
        if (ov != null && ov.type != null) {
            String type = ov.type.toLowerCase(Locale.ROOT);
            if ("title".equals(type) || "number".equals(type)) {
                family = NativeFonts.ARCHIVO_BLACK;
            } else if ("marker".equals(type)) {
                family = NativeFonts.PERMANENT_MARKER;
            }
        }
        String bundled = in != null && in.fontFiles != null ? in.fontFiles.get(family) : null;
        if (bundled != null && !bundled.isBlank()) {
            return "fontfile=" + quoteFilterPath(bundled);
        }
        String fontFile = findDrawtextFont();
        return fontFile != null ? "fontfile=" + quoteFilterPath(fontFile) : "font=Arial";
    }

    private static String findDrawtextFont() {
        String windir = System.getenv("WINDIR");
        if (windir != null) {
            Path p = Path.of(windir, "Fonts", "arialbd.ttf");
            if (Files.exists(p)) return p.toString().replace('\\', '/');
        }
        Path[] candidates = {
            Path.of("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"),
            Path.of("/Library/Fonts/Arial Bold.ttf")
        };
        for (Path p : candidates) if (Files.exists(p)) return p.toString();
        return null;
    }

    private static String quoteFilterPath(String path) {
        return "'" + path.replace("\\", "/").replace(":", "\\:") + "'";
    }

    /** Escapes text for FFmpeg drawtext text='...'. */
    public static String escapeDrawtext(String text) {
        if (text == null) return "";
        return text.replace("\\", "\\\\")
            .replace("'", "\u2019")
            .replace(":", "\\:")
            .replace("%", "\\%")
            .replace("\n", " ")
            .replace("\r", " ");
    }

    public static String sanitizeColor(String color, String fallback) {
        if (color == null) return fallback;
        String c = color.trim();
        if (c.matches("#[0-9a-fA-F]{6}") || c.matches("0x[0-9a-fA-F]{6}")) return c;
        if (c.matches("#[0-9a-fA-F]{3}")) {
            char r = c.charAt(1), g = c.charAt(2), b = c.charAt(3);
            return "#" + r + r + g + g + b + b;
        }
        return fallback;
    }

    private static String stringOrDefault(String v, String def) {
        return v == null || v.isBlank() ? def : v;
    }

    private static int even(double v) {
        int n = (int) Math.round(v / 2.0) * 2;
        return Math.max(2, n);
    }

    private static double clamp01(double v) {
        return Math.max(0, Math.min(1, v));
    }

    private static String f(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9) return String.valueOf((long) Math.rint(v));
        String s = String.format(Locale.ROOT, "%.4f", v);
        s = s.replaceAll("0+$", "").replaceAll("\\.$", "");
        return s.isEmpty() ? "0" : s;
    }

    /**
     * Builds the normalized crop fraction expression (0..1) for FFmpeg crop x/y.
     * With per-frame keyframes it produces a piecewise-linear expression over `t`;
     * otherwise it returns the static fallback fraction.
     */
    public static String cropAxisExpr(List<AutoReframe.CropKeyframe> keyframes, double fallback,
                                      boolean leftAxis) {
        if (keyframes == null || keyframes.isEmpty()) {
            return f(clamp01(fallback));
        }
        List<double[]> pts = new ArrayList<>();
        for (AutoReframe.CropKeyframe k : keyframes) {
            pts.add(new double[]{k.t(), leftAxis ? k.left() : k.top()});
        }
        pts.sort(java.util.Comparator.comparingDouble(a -> a[0]));
        // de-duplicate equal timestamps (keep latest)
        List<double[]> clean = new ArrayList<>();
        for (double[] p : pts) {
            if (!clean.isEmpty() && Math.abs(clean.get(clean.size() - 1)[0] - p[0]) < 1e-4) {
                clean.set(clean.size() - 1, p);
            } else {
                clean.add(p);
            }
        }
        if (clean.size() == 1) return f(clamp01(clean.get(0)[1]));
        String expr = f(clean.get(clean.size() - 1)[1]);
        for (int i = clean.size() - 2; i >= 0; i--) {
            double t0 = clean.get(i)[0], t1 = clean.get(i + 1)[0];
            double v0 = clean.get(i)[1], v1 = clean.get(i + 1)[1];
            double dt = t1 - t0;
            if (dt < 1e-4) continue;
            String seg = f(v0) + "+(" + f(v1 - v0) + ")*(t-" + f(t0) + ")/" + f(dt);
            expr = "if(lt(t," + f(t1) + ")," + seg + "," + expr + ")";
        }
        return "max(0,min(1," + expr + "))";
    }
}
