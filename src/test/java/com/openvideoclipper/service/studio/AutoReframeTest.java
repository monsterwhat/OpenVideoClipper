package com.openvideoclipper.service.studio;

import com.openvideoclipper.service.studio.FaceTrackService.Face;
import com.openvideoclipper.service.studio.FaceTrackService.Sample;
import com.openvideoclipper.service.studio.FaceTrackService.TrackResult;
import com.openvideoclipper.service.studio.StudioEditConfig.Piece;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AutoReframeTest {

    @Test
    void cropKeyframesFollowMovingFaceAndMapSpeed() {
        // face moves left -> right across source time; piece 0-10 at 2x => output 0-5
        List<Sample> samples = List.of(
            new Sample(0, 0.2, 0.4, 0.9, List.of(new Face(0.1, 0.3, 0.2, 0.2))),
            new Sample(5, 0.5, 0.4, 0.9, List.of(new Face(0.4, 0.3, 0.2, 0.2))),
            new Sample(10, 0.8, 0.4, 0.9, List.of(new Face(0.7, 0.3, 0.2, 0.2))));
        List<Piece> pieces = List.of(new Piece(0, 10, 2.0, 1.0));
        List<AutoReframe.CropKeyframe> kf = AutoReframe.cropKeyframes(samples, pieces, 1920, 1080, 1080, 1920, 24);
        assertFalse(kf.isEmpty());
        assertEquals(5.0, kf.get(kf.size() - 1).t(), 0.2); // 10s source at 2x => 5s output
        assertTrue(kf.get(0).left() < kf.get(kf.size() - 1).left(), "crop should move right with face");
        assertTrue(kf.get(0).left() >= 0 && kf.get(kf.size() - 1).left() <= 1);
    }

    @Test
    void cropKeyframesEmptyWhenNoConfidence() {
        List<Sample> samples = List.of(new Sample(0, 0.5, 0.4, 0.0, List.of()));
        assertTrue(AutoReframe.cropKeyframes(samples, List.of(new Piece(0, 5, 1, 1)),
            1920, 1080, 1080, 1920, 24).isEmpty());
    }

    @Test
    void cropKeyframesLimitBuckets() {
        java.util.ArrayList<Sample> samples = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            samples.add(new Sample(i * 0.5, 0.5 + 0.002 * i, 0.4, 0.9, List.of()));
        }
        List<AutoReframe.CropKeyframe> kf = AutoReframe.cropKeyframes(samples,
            List.of(new Piece(0, 50, 1, 1)), 1920, 1080, 1080, 1920, 12);
        assertTrue(kf.size() <= 12, "size=" + kf.size());
        assertTrue(kf.size() >= 8);
    }

    @Test
    void splitBoxesPreferManualThenWebcamThenTwoSpeakers() {
        StudioEditConfig cfg = new StudioEditConfig();
        TrackResult track = new TrackResult(List.of(
            new Sample(0, 0.3, 0.3, 0.9, List.of(new Face(0.2, 0.2, 0.2, 0.2), new Face(0.7, 0.6, 0.2, 0.2))),
            new Sample(1, 0.3, 0.3, 0.9, List.of(new Face(0.2, 0.2, 0.2, 0.2), new Face(0.7, 0.6, 0.2, 0.2))),
            new Sample(2, 0.3, 0.3, 0.9, List.of(new Face(0.2, 0.2, 0.2, 0.2), new Face(0.7, 0.6, 0.2, 0.2))),
            new Sample(3, 0.3, 0.3, 0.9, List.of(new Face(0.2, 0.2, 0.2, 0.2), new Face(0.7, 0.6, 0.2, 0.2)))
        ), null, "face");
        AutoReframe.SplitBoxes two = AutoReframe.splitBoxes(track, cfg);
        assertEquals("two-speaker", two.source());
        assertTrue(two.cam().y() < two.game().y(), "camTop => cam box on top speaker");

        // manual boxes override
        cfg.camBox = new StudioEditConfig.Box(0.1, 0.1, 0.3, 0.3);
        cfg.gameBox = new StudioEditConfig.Box(0.5, 0.5, 0.4, 0.4);
        AutoReframe.SplitBoxes manual = AutoReframe.splitBoxes(track, cfg);
        assertEquals("manual", manual.source());
        assertEquals(0.1, manual.cam().x(), 0.001);

        // detected corner webcam overrides face clustering
        cfg.camBox = null; cfg.gameBox = null;
        TrackResult webcam = new TrackResult(track.samples(), new FaceTrackService.Box(0.7, 0.02, 0.28, 0.3), "face");
        AutoReframe.SplitBoxes wb = AutoReframe.splitBoxes(webcam, cfg);
        assertEquals("webcam-detect", wb.source());
        assertEquals(0.7, wb.cam().x(), 0.001);
        assertEquals(1.0, wb.game().w(), 0.001);

        // no tracking -> defaults
        AutoReframe.SplitBoxes def = AutoReframe.splitBoxes(TrackResult.empty("center"), new StudioEditConfig());
        assertEquals("default", def.source());
        assertTrue(def.cam().w() > 0 && def.game().h() > 0);

        // one face moving left->right over time must not be mistaken for two speakers
        TrackResult moving = new TrackResult(List.of(
            new Sample(0, 0.2, 0.4, 0.9, List.of(new Face(0.1, 0.3, 0.2, 0.2))),
            new Sample(1, 0.4, 0.4, 0.9, List.of(new Face(0.3, 0.3, 0.2, 0.2))),
            new Sample(2, 0.6, 0.4, 0.9, List.of(new Face(0.5, 0.3, 0.2, 0.2))),
            new Sample(3, 0.8, 0.4, 0.9, List.of(new Face(0.7, 0.3, 0.2, 0.2)))
        ), null, "face");
        AutoReframe.SplitBoxes single = AutoReframe.splitBoxes(moving, new StudioEditConfig());
        assertEquals("face", single.source(), "moving single face should not trigger two-speaker split");
    }
}
