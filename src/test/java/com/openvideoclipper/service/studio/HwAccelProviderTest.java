package com.openvideoclipper.service.studio;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HwAccelProviderTest {

    private static HwAccelProvider.Probe probeFor(Set<HwAccelProvider> working) {
        return working::contains;
    }

    private static RenderCommandBuilder.Input baseInput() {
        RenderCommandBuilder.Input in = new RenderCommandBuilder.Input();
        in.cfg = new StudioEditConfig();
        in.cfg.aspect = "9:16";
        in.cfg.resolution = "1080p";
        in.cfg.template = "hustle";
        in.sourceVideo = Path.of("input.mp4");
        in.output = Path.of("out.mp4");
        in.pieces = List.of(new StudioEditConfig.Piece(0, 4, 1.0, 1.0));
        in.totalDuration = 4;
        in.hasAudio = true;
        in.sourceWidth = 1920;
        in.sourceHeight = 1080;
        return in;
    }

    @Test
    void platformOrderPerOs() {
        assertEquals(List.of(HwAccelProvider.NVENC, HwAccelProvider.QSV, HwAccelProvider.AMF),
            HwAccelProvider.platformOrder("Windows 11"));
        assertEquals(List.of(HwAccelProvider.VIDEOTOOLBOX),
            HwAccelProvider.platformOrder("Mac OS X"));
        assertEquals(List.of(HwAccelProvider.NVENC, HwAccelProvider.QSV, HwAccelProvider.VAAPI),
            HwAccelProvider.platformOrder("Linux"));
        assertEquals(5, HwAccelProvider.platformOrder("FreeBSD").size());
    }

    @Test
    void autoPicksFirstWorkingCandidateInPlatformOrder() {
        HwAccelProvider.Selection sel = HwAccelProvider.select("auto", "Linux",
            probeFor(Set.of(HwAccelProvider.QSV, HwAccelProvider.VAAPI)));
        assertEquals(HwAccelProvider.QSV, sel.active());
        assertEquals(List.of(HwAccelProvider.QSV, HwAccelProvider.VAAPI, HwAccelProvider.NONE), sel.chain());
        assertEquals(List.of(HwAccelProvider.QSV, HwAccelProvider.VAAPI), sel.working());
        assertTrue(sel.notes().stream().anyMatch(n -> n.contains("Auto-selected hardware encoder qsv")));
    }

    @Test
    void autoFallsBackToNoneWhenNoProbeWorks() {
        HwAccelProvider.Selection sel = HwAccelProvider.select("auto", "Windows", p -> false);
        assertEquals(HwAccelProvider.NONE, sel.active());
        assertEquals(List.of(HwAccelProvider.NONE), sel.chain());
        assertTrue(sel.working().isEmpty());
        assertTrue(sel.notes().stream().anyMatch(n -> n.contains("No working hardware H.264 encoder")));
    }

    @Test
    void macAutoPrefersVideoToolbox() {
        HwAccelProvider.Selection sel = HwAccelProvider.select("auto", "macOS",
            probeFor(Set.of(HwAccelProvider.VIDEOTOOLBOX)));
        assertEquals(HwAccelProvider.VIDEOTOOLBOX, sel.active());
        assertEquals(List.of(HwAccelProvider.VIDEOTOOLBOX, HwAccelProvider.NONE), sel.chain());
    }

    @Test
    void explicitWorkingProviderIsSelectedFirstThenOtherWorkingCandidates() {
        HwAccelProvider.Selection sel = HwAccelProvider.select("qsv", "Linux",
            probeFor(Set.of(HwAccelProvider.NVENC, HwAccelProvider.QSV)));
        assertEquals(HwAccelProvider.QSV, sel.active());
        assertEquals(List.of(HwAccelProvider.QSV, HwAccelProvider.NVENC, HwAccelProvider.NONE), sel.chain());
        assertTrue(sel.notes().stream().anyMatch(n -> n.contains("Selected hardware encoder qsv")));
    }

    @Test
    void explicitProviderNotSupportedOnPlatformFallsBackToAuto() {
        HwAccelProvider.Selection sel = HwAccelProvider.select("vaapi", "Windows",
            probeFor(Set.of(HwAccelProvider.AMF)));
        assertEquals(HwAccelProvider.AMF, sel.active());
        assertEquals(List.of(HwAccelProvider.AMF, HwAccelProvider.NONE), sel.chain());
        assertTrue(sel.notes().stream().anyMatch(n -> n.contains("not supported")));
    }

    @Test
    void explicitProbeFailureFallsBackToAutoNextCandidate() {
        HwAccelProvider.Selection sel = HwAccelProvider.select("nvenc", "Linux",
            probeFor(Set.of(HwAccelProvider.QSV)));
        assertEquals(HwAccelProvider.QSV, sel.active());
        assertEquals(List.of(HwAccelProvider.QSV, HwAccelProvider.NONE), sel.chain());
        assertTrue(sel.notes().stream().anyMatch(n -> n.contains("failed probe")));
    }

    @Test
    void noneModeSkipsAllProbes() {
        AtomicInteger calls = new AtomicInteger();
        HwAccelProvider.Selection sel = HwAccelProvider.select("none", "Linux", p -> {
            calls.incrementAndGet();
            return true;
        });
        assertEquals(0, calls.get());
        assertEquals(HwAccelProvider.NONE, sel.active());
        assertEquals(List.of(HwAccelProvider.NONE), sel.chain());
    }

    @Test
    void invalidModeNormalizesToAutoWithNote() {
        assertEquals("auto", HwAccelProvider.normalizeMode("bogus"));
        assertEquals("auto", HwAccelProvider.normalizeMode(null));
        assertFalse(HwAccelProvider.isValidMode("bogus"));
        assertNull(HwAccelProvider.explicitOrNull("auto"));
        HwAccelProvider.Selection sel = HwAccelProvider.select("bogus", "Linux", p -> false);
        assertEquals(HwAccelProvider.NONE, sel.active());
        assertTrue(sel.notes().stream().anyMatch(n -> n.contains("Unknown render.hw-accel")));
    }

    @Test
    void encoderArgsMappedPerVendor() {
        List<String> nvenc = HwAccelProvider.encoderArgs(HwAccelProvider.NVENC);
        assertTrue(nvenc.contains("h264_nvenc"));
        assertTrue(nvenc.contains("p5"));
        assertTrue(nvenc.contains("-cq"));
        assertTrue(nvenc.contains("20"));
        assertTrue(nvenc.contains("yuv420p"));

        List<String> qsv = HwAccelProvider.encoderArgs(HwAccelProvider.QSV);
        assertTrue(qsv.contains("h264_qsv"));
        assertTrue(qsv.contains("-global_quality"));
        assertTrue(qsv.contains("20"));
        assertTrue(qsv.contains("nv12"));

        List<String> amf = HwAccelProvider.encoderArgs(HwAccelProvider.AMF);
        assertTrue(amf.contains("h264_amf"));
        assertTrue(amf.contains("cqp"));
        assertTrue(amf.contains("-qp_i"));
        assertTrue(amf.contains("20"));
        assertTrue(amf.contains("yuv420p"));

        List<String> vt = HwAccelProvider.encoderArgs(HwAccelProvider.VIDEOTOOLBOX);
        assertTrue(vt.contains("h264_videotoolbox"));
        assertTrue(vt.contains("-profile:v"));
        assertTrue(vt.contains("high"));
        assertTrue(vt.contains("65"));
        assertTrue(vt.contains("yuv420p"));

        List<String> vaapi = HwAccelProvider.encoderArgs(HwAccelProvider.VAAPI);
        assertTrue(vaapi.contains("h264_vaapi"));
        assertTrue(vaapi.contains("-qp"));
        assertTrue(vaapi.contains("20"));
        assertFalse(vaapi.contains("-pix_fmt"));

        List<String> none = HwAccelProvider.encoderArgs(HwAccelProvider.NONE);
        assertTrue(none.contains("libx264"));
        assertTrue(none.contains("veryfast"));
        assertTrue(none.contains("-crf"));
        assertTrue(none.contains("20"));
        assertTrue(none.contains("yuv420p"));
    }

    @Test
    void hwDecodeArgsPerVendor() {
        assertEquals(List.of("-hwaccel", "cuda"), HwAccelProvider.hwDecodeArgs(HwAccelProvider.NVENC));
        assertEquals(List.of("-hwaccel", "qsv"), HwAccelProvider.hwDecodeArgs(HwAccelProvider.QSV));
        assertEquals(List.of("-hwaccel", "d3d11va"), HwAccelProvider.hwDecodeArgs(HwAccelProvider.AMF));
        assertEquals(List.of("-hwaccel", "videotoolbox"), HwAccelProvider.hwDecodeArgs(HwAccelProvider.VIDEOTOOLBOX));
        assertTrue(HwAccelProvider.hwDecodeArgs(HwAccelProvider.VAAPI).isEmpty());
        assertTrue(HwAccelProvider.hwDecodeArgs(HwAccelProvider.NONE).isEmpty());
        assertTrue(HwAccelProvider.NVENC.hasHwDecode());
        assertFalse(HwAccelProvider.VAAPI.hasHwDecode());
    }

    @Test
    void attemptsExpandChainWithHwDecodeThenSoftwareDecodeThenNextCandidate() {
        List<HwAccelProvider.Attempt> attempts = HwAccelProvider.attempts(
            List.of(HwAccelProvider.NVENC, HwAccelProvider.QSV, HwAccelProvider.NONE));
        assertEquals(List.of(
            new HwAccelProvider.Attempt(HwAccelProvider.NVENC, true),
            new HwAccelProvider.Attempt(HwAccelProvider.NVENC, false),
            new HwAccelProvider.Attempt(HwAccelProvider.QSV, true),
            new HwAccelProvider.Attempt(HwAccelProvider.QSV, false),
            new HwAccelProvider.Attempt(HwAccelProvider.NONE, false)
        ), attempts);

        List<HwAccelProvider.Attempt> vaapi = HwAccelProvider.attempts(
            List.of(HwAccelProvider.VAAPI, HwAccelProvider.NONE));
        assertEquals(List.of(
            new HwAccelProvider.Attempt(HwAccelProvider.VAAPI, false),
            new HwAccelProvider.Attempt(HwAccelProvider.NONE, false)
        ), vaapi);

        assertEquals(List.of(new HwAccelProvider.Attempt(HwAccelProvider.NONE, false)),
            HwAccelProvider.attempts(null));
    }

    @Test
    void probeCommandUsesEncoderAndVaapiUpload() {
        for (HwAccelProvider p : HwAccelProvider.values()) {
            List<String> cmd = HwAccelProvider.probeCommand(p, "ffmpeg", null);
            assertTrue(cmd.contains(p.encoder()), "missing encoder for " + p);
            assertTrue(cmd.contains("-frames:v"));
            assertTrue(cmd.contains("null"));
        }
        List<String> vaapi = HwAccelProvider.probeCommand(HwAccelProvider.VAAPI, "ffmpeg", "/dev/dri/renderD129");
        assertTrue(vaapi.contains("-vaapi_device"));
        assertTrue(vaapi.contains("/dev/dri/renderD129"));
        int vf = vaapi.indexOf("-vf");
        assertTrue(vf >= 0);
        assertEquals("format=nv12,hwupload", vaapi.get(vf + 1));
    }

    @Test
    void builderUsesNvencEncoderAndHardwareDecode() {
        RenderCommandBuilder.Input in = baseInput();
        in.hwAccelProvider = HwAccelProvider.NVENC;
        in.useHwDecode = true;
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        assertTrue(plan.args().contains("h264_nvenc"));
        assertFalse(plan.args().contains("libx264"));
        int hw = plan.args().indexOf("-hwaccel");
        assertTrue(hw >= 0);
        assertEquals("cuda", plan.args().get(hw + 1));
        assertTrue(plan.args().indexOf("-hwaccel") < plan.args().indexOf("-i"));
        assertTrue(plan.args().contains("aac"));
        assertTrue(plan.filterScript().contains("format=yuv420p[vfinal]"));
    }

    @Test
    void builderUsesQsvAndVideoToolboxArgs() {
        RenderCommandBuilder.Input qsv = baseInput();
        qsv.hwAccelProvider = HwAccelProvider.QSV;
        qsv.useHwDecode = true;
        RenderCommandBuilder.Plan qp = RenderCommandBuilder.build(qsv);
        assertTrue(qp.args().contains("h264_qsv"));
        assertTrue(qp.args().contains("-hwaccel"));
        assertEquals("qsv", qp.args().get(qp.args().indexOf("-hwaccel") + 1));
        assertFalse(qp.args().contains("libx264"));

        RenderCommandBuilder.Input vt = baseInput();
        vt.hwAccelProvider = HwAccelProvider.VIDEOTOOLBOX;
        RenderCommandBuilder.Plan vp = RenderCommandBuilder.build(vt);
        assertTrue(vp.args().contains("h264_videotoolbox"));
        assertTrue(vp.args().contains("high"));
        assertFalse(vp.args().contains("-hwaccel"));
    }

    @Test
    void builderVaapiUploadsNv12AndSetsDevice() {
        RenderCommandBuilder.Input in = baseInput();
        in.hwAccelProvider = HwAccelProvider.VAAPI;
        in.useHwDecode = true;
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        assertTrue(plan.args().contains("h264_vaapi"));
        assertFalse(plan.args().contains("libx264"));
        int dev = plan.args().indexOf("-vaapi_device");
        assertTrue(dev >= 0);
        assertEquals(HwAccelProvider.VAAPI_DEFAULT_DEVICE, plan.args().get(dev + 1));
        assertTrue(plan.filterScript().contains("format=nv12,hwupload[vfinal]"));
        assertFalse(plan.filterScript().contains("format=yuv420p[vfinal]"));
        assertFalse(plan.args().contains("-hwaccel"));
    }

    @Test
    void builderWebmIgnoresHardwareH264Provider() {
        RenderCommandBuilder.Input in = baseInput();
        in.cfg.format = "webm";
        in.hwAccelProvider = HwAccelProvider.NVENC;
        in.useHwDecode = true;
        RenderCommandBuilder.Plan plan = RenderCommandBuilder.build(in);
        assertTrue(plan.args().contains("libvpx-vp9"));
        assertFalse(plan.args().contains("h264_nvenc"));
        assertFalse(plan.args().contains("libx264"));
        assertFalse(plan.args().contains("-hwaccel"));
        assertTrue(plan.filterScript().contains("format=yuv420p[vfinal]"));
        assertTrue(plan.args().contains("libopus"));
    }
}
