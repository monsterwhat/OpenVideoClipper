package com.openvideoclipper.service.analysis;

import static com.openvideoclipper.utils.LogUtil.error;
import static com.openvideoclipper.utils.LogUtil.info;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Speaker diarization provider backed by the optional {@code scripts/diarize_speakers.py}
 * helper (pyannote.audio). When pyannote is not installed the provider reports
 * itself unavailable and the pipeline simply skips it.
 */
@ApplicationScoped
public class SpeakerDiarizationProvider implements AnalysisProvider {

    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String id() {
        return "diarization";
    }

    @Override
    public String displayName() {
        return "Speaker Diarization (pyannote)";
    }

    @Override
    public boolean isAvailable() {
        try {
            ProcessBuilder pb = new ProcessBuilder(findPython(), "-c", "import pyannote.audio; print('ok')");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                while (reader.readLine() != null) {
                    // drain output so the process can exit
                }
            }
            boolean done = p.waitFor(15, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception e) {
            info("[SpeakerDiarizationProvider] pyannote.audio not available: " + e.getMessage());
            return false;
        }
    }

    @Override
    public AnalysisResult analyze(Path videoPath, Path audioPath) throws AnalysisException {
        Path source = audioPath != null ? audioPath : videoPath;
        if (source == null) {
            return new AnalysisResult("speaker", List.of());
        }
        Path scriptPath = resolveScript();
        if (scriptPath == null) {
            throw new AnalysisException("scripts/diarize_speakers.py not found", null);
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(
                findPython(), scriptPath.toString(), source.toAbsolutePath().toString()
            );
            pb.redirectErrorStream(true);
            Process p = pb.start();

            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }

            if (!p.waitFor(30, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new AnalysisException("Speaker diarization timed out", null);
            }
            if (p.exitValue() != 0) {
                throw new AnalysisException("Speaker diarization failed: " + output.toString().trim(), null);
            }

            String outStr = output.toString().trim();
            int jsonStart = outStr.indexOf('{');
            int jsonEnd = outStr.lastIndexOf('}');
            if (jsonStart < 0 || jsonEnd <= jsonStart) {
                throw new AnalysisException("No JSON output from speaker diarization", null);
            }
            JsonNode root = mapper.readTree(outStr.substring(jsonStart, jsonEnd + 1));
            JsonNode segments = root.get("segments");
            List<AnalysisEvent> events = new ArrayList<>();
            if (segments != null && segments.isArray()) {
                Map<String, String> speakerNames = new HashMap<>();
                for (JsonNode seg : segments) {
                    double start = seg.path("start").asDouble();
                    double end = seg.path("end").asDouble();
                    String rawSpeaker = seg.path("speaker").asText("SPEAKER_00");
                    String label = speakerNames.computeIfAbsent(rawSpeaker,
                        k -> "Speaker " + (speakerNames.size() + 1));
                    if (end > start) {
                        events.add(new AnalysisEvent(start, end, label, 1.0,
                            Map.of("source", "pyannote", "rawSpeaker", rawSpeaker)));
                    }
                }
            }
            info("[SpeakerDiarizationProvider] Found " + events.size() + " speaker segments");
            return new AnalysisResult("speaker", events);
        } catch (AnalysisException e) {
            throw e;
        } catch (Exception e) {
            error("[SpeakerDiarizationProvider] Diarization failed: " + e.getMessage(), e);
            throw new AnalysisException("Failed to run speaker diarization", e);
        }
    }

    private Path resolveScript() {
        String userDir = System.getProperty("user.dir", ".");
        Path p = Path.of(userDir, "scripts", "diarize_speakers.py");
        if (p.toFile().exists()) return p;
        Path parent = Path.of(userDir, "..", "scripts", "diarize_speakers.py");
        if (parent.toFile().exists()) return parent;
        return null;
    }

    private String findPython() {
        for (String cmd : List.of("python", "python3")) {
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd, "--version");
                pb.redirectErrorStream(true);
                Process p = pb.start();
                if (p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0) {
                    return cmd;
                }
            } catch (Exception e) {
                info("[SpeakerDiarizationProvider] Python probe failed for " + cmd + ": " + e.getMessage());
            }
        }
        return "python";
    }
}
