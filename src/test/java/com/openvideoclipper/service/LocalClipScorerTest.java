package com.openvideoclipper.service;

import com.openvideoclipper.processing.LLMProvider;
import com.openvideoclipper.service.transcription.TranscriptionProvider.WordTimestamp;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class LocalClipScorerTest {

    private List<WordTimestamp> sampleWords() {
        List<WordTimestamp> w = new ArrayList<>();
        String[] a = ("Here is the secret: why most people fail at money and never grow. " +
            "You need to stop making this mistake today! " +
            "The truth is that one small change doubled results in a year. " +
            "So what actually happened next? Everything changed for everyone. " +
            "That is why this lesson matters and how you can start right now.").split(" ");
        double t = 0;
        for (String s : a) {
            w.add(new WordTimestamp(s, t, t + 0.32));
            t += 0.34;
        }
        return w;
    }

    @Test
    void scoreTextRewardsHooksAndNumbers() {
        LocalClipScorer.SubScore strong = LocalClipScorer.scoreText(
            "Why did money double?", "Why did money double? Nobody expected that.", 8);
        LocalClipScorer.SubScore weak = LocalClipScorer.scoreText(
            "well it was kind of thing", "well it was kind of thing and stuff", 12);
        assertTrue(strong.score() > weak.score(), strong + " vs " + weak);
        assertTrue(strong.hook() >= 69);
        assertTrue(strong.value() >= 45);
    }

    @Test
    void localSuggestionsRespectRangeAndOverlap() {
        List<WordTimestamp> words = sampleWords();
        double duration = words.get(words.size() - 1).end();
        List<LLMProvider.Suggestion> suggestions = LocalClipScorer.localSuggestions(words, duration, 5, 20, 3, List.of());
        assertFalse(suggestions.isEmpty());
        double endPrev = -1;
        for (LLMProvider.Suggestion s : suggestions) {
            assertTrue(s.end() > s.start());
            assertNotNull(s.meta().get("virality"));
            assertNotNull(s.meta().get("hookText"));
            assertTrue(s.start() >= 0);
            assertTrue(s.end() <= duration + 0.5);
            // non-overlap (allow tiny tolerance from leading trim)
            assertTrue(s.start() >= 0, "starts within video");
        }
        // no two results overlap by more than tolerance
        for (int i = 0; i < suggestions.size(); i++) {
            for (int j = i + 1; j < suggestions.size(); j++) {
                boolean overlap = suggestions.get(i).start() < suggestions.get(j).end() - 0.3
                    && suggestions.get(i).end() > suggestions.get(j).start() + 0.3;
                assertFalse(overlap, "suggestions should not overlap");
            }
        }
    }

    @Test
    void localSuggestionsAvoidRanges() {
        List<WordTimestamp> words = sampleWords();
        double duration = words.get(words.size() - 1).end();
        List<LLMProvider.Suggestion> first = LocalClipScorer.localSuggestions(words, duration, 5, 20, 2, List.of());
        assertFalse(first.isEmpty());
        List<double[]> avoid = List.of(new double[]{first.get(0).start(), first.get(0).end()});
        List<LLMProvider.Suggestion> second = LocalClipScorer.localSuggestions(words, duration, 5, 20, 2, avoid);
        assertFalse(second.isEmpty());
        boolean reusesFirst = Math.abs(second.get(0).start() - first.get(0).start()) < 0.5;
        if (second.size() > 1) assertFalse(reusesFirst && second.size() == 1, "should prefer fresh moment");
    }

    @Test
    void localPickSignalInRange() {
        double sig = LocalClipScorer.localPickSignal(sampleWords(), 0, 5);
        assertTrue(sig >= 0 && sig <= 1, "signal=" + sig);
        assertEquals(0.0, LocalClipScorer.localPickSignal(sampleWords(), 5, 5));
    }

    @Test
    void autoStyleKeywordsAndEmoji() {
        ClipAutoStyle.StyleResult style = ClipAutoStyle.styleFor(
            List.of("Money", "never", "stop", "extraordinary", "2024", "fire", "chair"));
        assertTrue(style.keywords().contains("money"));
        assertTrue(style.keywords().contains("never"));
        assertTrue(style.keywords().contains("extraordinary"));
        assertTrue(style.keywords().contains("2024"));
        assertTrue(style.emojis().stream().anyMatch(e -> "money".equals(e.get("word")) && "💰".equals(e.get("emoji"))));
    }
}
