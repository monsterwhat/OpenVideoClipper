package com.openvideoclipper.service.studio;

import com.openvideoclipper.utils.LogUtil;

import java.awt.Font;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bundled OFL caption fonts (derived from the Fontsource woff2 files vendored
 * for the wrapped Studio under studio/fonts/) packaged as TTF under
 * {@code resources/fonts}. Native libass/drawtext and the Java text metrics
 * both use these exact files so native renders match the wrapped Canvas.
 */
public final class NativeFonts {

    public static final String MONTSERRAT_BLACK = "Montserrat Black";
    public static final String MONTSERRAT_EXTRABOLD = "Montserrat ExtraBold";
    public static final String POPPINS_BOLD = "Poppins Bold";
    public static final String POPPINS_EXTRABOLD = "Poppins ExtraBold";
    public static final String FIGTREE = "Figtree";
    public static final String LUCKIEST_GUY = "Luckiest Guy";
    public static final String ARCHIVO_BLACK = "Archivo Black";
    public static final String BEBAS_NEUE = "Bebas Neue";
    public static final String PERMANENT_MARKER = "Permanent Marker";
    public static final String ANTON = "Anton";
    public static final String BANGERS = "Bangers";

    private static final Map<String, String> FAMILY_RESOURCES;
    private static final Map<String, Font> BASE_FONTS = new ConcurrentHashMap<>();

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(MONTSERRAT_BLACK, "montserrat-black.ttf");
        m.put(MONTSERRAT_EXTRABOLD, "montserrat-extrabold.ttf");
        m.put(POPPINS_BOLD, "poppins-bold.ttf");
        m.put(POPPINS_EXTRABOLD, "poppins-extrabold.ttf");
        m.put(FIGTREE, "figtree-bold.ttf");
        m.put(LUCKIEST_GUY, "luckiest-guy.ttf");
        m.put(ARCHIVO_BLACK, "archivo-black.ttf");
        m.put(BEBAS_NEUE, "bebas-neue.ttf");
        m.put(PERMANENT_MARKER, "permanent-marker.ttf");
        m.put(ANTON, "anton.ttf");
        m.put(BANGERS, "bangers.ttf");
        FAMILY_RESOURCES = Collections.unmodifiableMap(m);
    }

    private NativeFonts() {}

    public static Map<String, String> familyResources() {
        return FAMILY_RESOURCES;
    }

    /** Extracts every bundled TTF into {@code fontsDir}; returns family -> absolute file path. */
    public static Map<String, Path> extractAll(Path fontsDir) {
        Map<String, Path> out = new LinkedHashMap<>();
        try {
            Files.createDirectories(fontsDir);
        } catch (Exception e) {
            LogUtil.warn("[NativeFonts] Could not create fonts dir " + fontsDir + ": " + e.getMessage());
            return out;
        }
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) cl = NativeFonts.class.getClassLoader();
        for (Map.Entry<String, String> e : FAMILY_RESOURCES.entrySet()) {
            String resource = "fonts/" + e.getValue();
            Path target = fontsDir.resolve(e.getValue());
            try (InputStream in = cl.getResourceAsStream(resource)) {
                if (in == null) {
                    LogUtil.warn("[NativeFonts] Missing bundled font resource " + resource);
                    continue;
                }
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                out.put(e.getKey(), target.toAbsolutePath());
            } catch (Exception ex) {
                LogUtil.warn("[NativeFonts] Could not extract " + resource + ": " + ex.getMessage());
            }
        }
        return out;
    }

    /** Loads a bundled TTF as a Java AWT Font (unscaled; derive size per use). */
    public static Font awtFont(String family) {
        if (family == null) return null;
        Font cached = BASE_FONTS.get(family);
        if (cached != null) return cached;
        String file = FAMILY_RESOURCES.get(family);
        if (file == null) return null;
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) cl = NativeFonts.class.getClassLoader();
        try (InputStream in = cl.getResourceAsStream("fonts/" + file)) {
            if (in == null) {
                LogUtil.warn("[NativeFonts] AWT font resource missing: fonts/" + file);
                return null;
            }
            Font loaded = Font.createFont(Font.TRUETYPE_FONT, in);
            Font prev = BASE_FONTS.putIfAbsent(family, loaded);
            return prev != null ? prev : loaded;
        } catch (Exception e) {
            LogUtil.warn("[NativeFonts] Could not load AWT font " + family + ": " + e.getMessage());
            return null;
        }
    }
}
