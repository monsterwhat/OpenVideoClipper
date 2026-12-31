package com.openvideoclipper.service.studio;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.info;

import com.openvideoclipper.config.OvcConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

/**
 * Tiny synthesized sound-effect library (pop/swish) written once as WAV files
 * under the storage directory. No copyrighted audio is bundled.
 */
@ApplicationScoped
public class SfxLibrary {

    @Inject
    OvcConfig config;

    public Path popFile() {
        return ensure("pop.wav", 0.10, 440.0, 980.0, false);
    }

    public Path dingFile() {
        return ensure("ding.wav", 0.34, 1320.0, 1180.0, false);
    }

    public Path whooshFile() {
        return ensure("whoosh.wav", 0.20, 0, 0, true);
    }

    public Path impactFile() {
        return ensure("impact.wav", 0.18, 130.0, 48.0, false);
    }

    /** Backwards-compatible alias for the swish/whoosh effect. */
    public Path swishFile() {
        return whooshFile();
    }

    public Path fileForType(String type) {
        if (type == null) return popFile();
        return switch (type.toLowerCase(java.util.Locale.ROOT)) {
            case "ding" -> dingFile();
            case "whoosh", "swish" -> whooshFile();
            case "impact" -> impactFile();
            default -> popFile();
        };
    }

    private synchronized Path ensure(String name, double durationSec, double f0, double f1, boolean noise) {
        Path dir = config.getToolsPath().resolve("sfx");
        Path file = dir.resolve(name);
        if (Files.exists(file)) return file;
        try {
            Files.createDirectories(dir);
            Files.write(file, synthWav(durationSec, f0, f1, noise));
            info("[SfxLibrary] Generated " + file);
        } catch (IOException e) {
            error("[SfxLibrary] Failed to generate " + name + ": " + e.getMessage(), e);
            return null;
        }
        return file;
    }

    /** Simple 44.1kHz mono 16-bit PCM WAV generator. */
    public static byte[] synthWav(double durationSec, double f0, double f1, boolean noise) {
        int sampleRate = 44100;
        int n = Math.max(1, (int) Math.round(durationSec * sampleRate));
        ByteBuffer pcm = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN);
        Random rnd = new Random(42);
        double decay = durationSec > 0.25 ? 3.0 : 2.0;
        for (int i = 0; i < n; i++) {
            double t = i / (double) sampleRate;
            double p = i / (double) n;
            double env = Math.pow(1 - p, decay);
            double sample;
            if (noise) {
                double lp = 0;
                sample = (rnd.nextDouble() * 2 - 1) * env * 0.35;
            } else {
                double freq = f0 + (f1 - f0) * p;
                sample = Math.sin(2 * Math.PI * freq * t) * env * 0.65;
            }
            pcm.putShort((short) Math.max(-32767, Math.min(32767, (int) (sample * 32767))));
        }
        byte[] data = pcm.array();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, "RIFF");
        writeLeInt(out, 36 + data.length);
        writeAscii(out, "WAVE");
        writeAscii(out, "fmt ");
        writeLeInt(out, 16);
        writeLeShort(out, 1);
        writeLeShort(out, 1);
        writeLeInt(out, sampleRate);
        writeLeInt(out, sampleRate * 2);
        writeLeShort(out, 2);
        writeLeShort(out, 16);
        writeAscii(out, "data");
        writeLeInt(out, data.length);
        out.writeBytes(data);
        return out.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        for (int i = 0; i < s.length(); i++) out.write(s.charAt(i));
    }
    private static void writeLeInt(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >> 8) & 0xFF); out.write((v >> 16) & 0xFF); out.write((v >> 24) & 0xFF);
    }
    private static void writeLeShort(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >> 8) & 0xFF);
    }
}
