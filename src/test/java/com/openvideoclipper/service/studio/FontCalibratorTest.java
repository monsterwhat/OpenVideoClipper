package com.openvideoclipper.service.studio;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FontCalibratorTest {

    @Test
    void deriveScaleAveragesWidthAndHeightRatios() {
        // Measured Montserrat Black sample on Windows: rendered 726x94, AWT 1132x146
        double scale = FontCalibrator.deriveScale(726, 94, 1132, 146, 0.641);
        assertEquals(0.6426, scale, 1e-4);
    }

    @Test
    void deriveScaleFallsBackOnInvalidMeasurementsAndClamps() {
        assertEquals(0.641, FontCalibrator.deriveScale(0, 94, 1132, 146, 0.641), 1e-9);
        assertEquals(0.641, FontCalibrator.deriveScale(726, 94, 0, 146, 0.641), 1e-9);
        assertEquals(0.641, FontCalibrator.deriveScale(-1, 94, 1132, 146, 0.641), 1e-9);
        assertEquals(1.20, FontCalibrator.deriveScale(4000, 4000, 1000, 1000, 0.641), 1e-9);
        assertEquals(0.30, FontCalibrator.deriveScale(100, 100, 3000, 3000, 0.641), 1e-9);
    }

    @Test
    void inkBoundsMeasuresNonBlackPixelsWithinRow() {
        BufferedImage img = new BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, 100, 80);
        g.setColor(Color.WHITE);
        g.fillRect(20, 10, 30, 12);   // row 0
        g.fillRect(55, 45, 15, 20);   // row 1
        g.dispose();
        int[] row0 = FontCalibrator.inkBounds(img, 0, 39, 60);
        assertNotNull(row0);
        assertEquals(20, row0[0]);
        assertEquals(10, row0[1]);
        assertEquals(49, row0[2]);
        assertEquals(21, row0[3]);
        int[] row1 = FontCalibrator.inkBounds(img, 40, 79, 60);
        assertNotNull(row1);
        assertEquals(55, row1[0]);
        assertEquals(45, row1[1]);
        assertEquals(69, row1[2]);
        assertEquals(64, row1[3]);
        assertNull(FontCalibrator.inkBounds(img, 30, 40, 60));
    }

    @Test
    void defaultFontScalesCoverBundledFamilies() {
        var scales = AssSubtitleBuilder.defaultFontScales();
        assertTrue(scales.containsKey(NativeFonts.MONTSERRAT_BLACK));
        assertTrue(scales.containsKey(NativeFonts.ARCHIVO_BLACK));
        assertTrue(scales.containsKey(NativeFonts.FIGTREE));
        assertEquals(0.641, scales.get(NativeFonts.MONTSERRAT_BLACK), 1e-6);
        assertEquals(0.743, scales.get(NativeFonts.ARCHIVO_BLACK), 1e-6);
    }
}
