package com.openvideoclipper.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Local keyword/emoji auto-styling fallback, ported from Clipmint's autoStyle /
 * EMOJI / HOOK_WORDS (MIT, (c) 2026 Bennett Church). Used when AI metadata is
 * missing (or on explicit "restyle").
 */
public final class ClipAutoStyle {

    private ClipAutoStyle() {}

    public static final Pattern HOOK_WORDS = Pattern.compile(
        "\\b(secret|mistake|never|always|truth|why|how|stop|biggest|worst|best|crazy|insane|million|money|nobody|everyone|wrong|actually|literally|imagine|story|problem|hack|lesson|learned|realized|important|here's|this is|you need|don't)\\b",
        Pattern.CASE_INSENSITIVE);

    public static final Map<String, String> EMOJI = new LinkedHashMap<>();
    static {
        EMOJI.put("money", "\uD83D\uDCB0"); EMOJI.put("cash", "\uD83D\uDCB5"); EMOJI.put("revenue", "\uD83D\uDCB0");
        EMOJI.put("rich", "\uD83E\uDD11"); EMOJI.put("price", "\uD83C\uDFF7\uFE0F"); EMOJI.put("prices", "\uD83C\uDFF7\uFE0F");
        EMOJI.put("pricing", "\uD83C\uDFF7\uFE0F"); EMOJI.put("fire", "\uD83D\uDD25"); EMOJI.put("hot", "\uD83D\uDD25");
        EMOJI.put("secret", "\uD83E\uDD2B"); EMOJI.put("mistake", "\u274C"); EMOJI.put("mistakes", "\u274C");
        EMOJI.put("wrong", "\u274C"); EMOJI.put("never", "\uD83D\uDEAB"); EMOJI.put("stop", "\uD83D\uDED1");
        EMOJI.put("truth", "\uD83D\uDCAF"); EMOJI.put("time", "\u23F0"); EMOJI.put("year", "\uD83D\uDCC5");
        EMOJI.put("years", "\uD83D\uDCC5"); EMOJI.put("grow", "\uD83D\uDCC8"); EMOJI.put("growth", "\uD83D\uDCC8");
        EMOJI.put("doubled", "\uD83D\uDCC8"); EMOJI.put("double", "\uD83D\uDCC8"); EMOJI.put("win", "\uD83C\uDFC6");
        EMOJI.put("best", "\uD83C\uDFC6"); EMOJI.put("love", "\u2764\uFE0F"); EMOJI.put("brain", "\uD83E\uDDE0");
        EMOJI.put("idea", "\uD83D\uDCA1"); EMOJI.put("think", "\uD83E\uDD14"); EMOJI.put("why", "\uD83E\uDD14");
        EMOJI.put("crazy", "\uD83E\uDD2F"); EMOJI.put("insane", "\uD83E\uDD2F"); EMOJI.put("life", "\u2728");
        EMOJI.put("change", "\uD83D\uDD04"); EMOJI.put("work", "\uD83D\uDCBC"); EMOJI.put("business", "\uD83D\uDCBC");
        EMOJI.put("company", "\uD83C\uDFE2"); EMOJI.put("team", "\uD83D\uDC65"); EMOJI.put("hire", "\uD83E\uDD1D");
        EMOJI.put("assistant", "\uD83E\uDD1D"); EMOJI.put("people", "\uD83D\uDC65"); EMOJI.put("start", "\uD83D\uDE80");
        EMOJI.put("launch", "\uD83D\uDE80"); EMOJI.put("fast", "\u26A1"); EMOJI.put("lesson", "\uD83D\uDCDA");
        EMOJI.put("learn", "\uD83D\uDCDA"); EMOJI.put("phone", "\uD83D\uDCF1"); EMOJI.put("inbox", "\uD83D\uDCE5");
        EMOJI.put("calendar", "\uD83D\uDCC5"); EMOJI.put("goal", "\uD83C\uDFAF"); EMOJI.put("focus", "\uD83C\uDFAF");
        EMOJI.put("happy", "\uD83D\uDE04"); EMOJI.put("funny", "\uD83D\uDE02"); EMOJI.put("sad", "\uD83D\uDE22");
        EMOJI.put("scared", "\uD83D\uDE31"); EMOJI.put("health", "\uD83D\uDCAA"); EMOJI.put("strong", "\uD83D\uDCAA");
    }

    public record StyleResult(List<String> keywords, List<Map<String, String>> emojis) {}

    /** Port of Clipmint autoStyle(): picks power words / numbers / long words + matching emojis. */
    public static StyleResult styleFor(List<String> clipWords) {
        Set<String> kws = new LinkedHashSet<>();
        List<Map<String, String>> emo = new ArrayList<>();
        if (clipWords != null) {
            for (String raw : clipWords) {
                String n = raw == null ? "" : raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9']", "");
                if (n.isEmpty()) continue;
                if (HOOK_WORDS.matcher(n).find() || n.matches("^\\d.*") || n.length() >= 9) {
                    kws.add(n);
                }
                if (EMOJI.containsKey(n) && emo.size() < 4) {
                    boolean dup = false;
                    for (Map<String, String> e : emo) if (n.equals(e.get("word"))) { dup = true; break; }
                    if (!dup) {
                        Map<String, String> pair = new LinkedHashMap<>();
                        pair.put("word", n);
                        pair.put("emoji", EMOJI.get(n));
                        emo.add(pair);
                    }
                }
                if (kws.size() >= 10) break;
            }
        }
        return new StyleResult(new ArrayList<>(kws), emo);
    }
}
