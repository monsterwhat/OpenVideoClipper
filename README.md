# Open Video Clipper (OVC)

A self-hosted web application that automatically transcribes videos, uses AI to find the most interesting moments, and clips them out — all from a local browser UI.

**Stack:** Java 25 · Quarkus 3.38 · SQLite · Qute templates · Bulma CSS · Ollama (local LLM) · Python (transcription/scenes)

---

## What it does

1. **Upload a video** (or point to a local file on disk)
2. **Transcribe** the audio using a Python-backed provider (Parakeet or Faster-Whisper)
3. **Review the transcription** — edit chunks inline with a karaoke-style synced player
4. **Analyze with AI** — send the transcript to a local Ollama LLM to find highlight moments (funny, exciting, informative, etc.)
5. **Select & adjust clips** — toggle, lock, and fine-tune suggested moments
6. **Export clips** — FFmpeg cuts the selected segments into standalone MP4 files

---

## Architecture

```
┌──────────────────────────────────────────────────────────────┐
│  Browser (Bulma CSS + HTMX + Vanilla JS)                    │
│  ┌────────────┐ ┌──────────────┐ ┌────────────────────────┐  │
│  │  Setup     │ │  Job Detail  │ │  Suggestions / Results │  │
│  │  (config)  │ │  (SSE live)  │ │  (toggle, lock, clip)  │  │
│  └─────┬──────┘ └──────┬───────┘ └───────────┬────────────┘  │
└────────┼───────────────┼─────────────────────┼───────────────┘
         │               │                     │
         ▼               ▼                     ▼
┌──────────────────────────────────────────────────────────────┐
│  Quarkus REST (OvcController)                                │
│  ─ Qute HTML templates (server-rendered, HTMX fragments)     │
│  ─ SSE endpoint for live transcription streaming             │
│  ─ JSON API for chunk edits, toggles, re-analysis            │
└───────────────────────────┬──────────────────────────────────┘
                            │
         ┌──────────────────┼──────────────────┐
         ▼                  ▼                  ▼
┌─────────────┐   ┌──────────────┐   ┌───────────────────┐
│ VideoService│   │Transcription │   │  VideoClipping    │
│  (orchestr.)│   │   Service    │   │    Service        │
└──────┬──────┘   └──────┬───────┘   └────────┬──────────┘
       │                 │                    │
       ▼                 ▼                    ▼
┌─────────────┐   ┌──────────────┐   ┌───────────────────┐
│ JobExecution│   │  Provider    │   │     FFmpeg        │
│  Manager    │   │  Factory     │   │  (extract audio,  │
│ (thread pool│   │              │   │   cut clips)      │
│  4 workers) │   └──────┬───────┘   └───────────────────┘
└─────────────┘          │
                   ┌─────┴──────┐
                   ▼            ▼
            ┌───────────┐ ┌───────────────┐
            │ Parakeet  │ │Faster-Whisper │
            │ (Python)  │ │  (Python)     │
            └───────────┘ └───────────────┘

                            │
                            ▼
              ┌──────────────────────────┐
              │  Ollama (local LLM)      │
              │  - Highlight extraction  │
              │  - Re-analysis w/ prompt │
              └──────────────────────────┘

              ┌──────────────────────────┐
              │  SQLite (Hibernate ORM)  │
              │  VideoJob, ClipSuggestion│
              │  Clip, TranscriptionChunk│
              └──────────────────────────┘
```

### Processing Pipeline (Job Status Flow)

```
UPLOADED → TRANSCRIBING → TRANSCRIPTION_REVIEW → ANALYZING → SUGGESTIONS_READY → CLIPPING → COMPLETED
                │                    │                 │
                └── (on failure) ────┴───── FAILED ────┘
```

| Status | What's happening |
|---|---|
| `UPLOADED` | Video file registered, ready for processing |
| `TRANSCRIBING` | Audio extracted (FFmpeg), Python transcription running in chunks |
| `TRANSCRIPTION_REVIEW` | Transcription complete — user can edit chunks before AI analysis |
| `ANALYZING` | Transcript sent to Ollama LLM in segments for highlight extraction |
| `SUGGESTIONS_READY` | AI suggestions presented — user selects which to clip |
| `CLIPPING` | FFmpeg cutting selected segments into standalone MP4s |
| `COMPLETED` | All clips generated and ready for download |

### Key Components

| Component | Role |
|---|---|
| `OvcController` | Single JAX-RS resource — all routes, HTMX fragment rendering, SSE streaming |
| `VideoService` | Core orchestrator — upload, pipeline state machine, transcription rebuild |
| `JobExecutionManager` | Fixed thread pool (4 workers), tracks active jobs, progress, and phase labels |
| `TranscriptionService` | Provider-agnostic — delegates to Parakeet or FasterWhisper via factory |
| `LLMProvider` / `LLMProviderFactory` | Calls the configured LLM runtime (Ollama native API or Bionic OpenAI-compatible API) to extract highlight suggestions from transcript segments |
| `LlmClient` / `LlmModelService` | Provider abstraction for text/vision calls and model listing (Ollama `/api/tags` or Bionic `GET /models`) |
| `AudioEventAnalysisProvider` | Optional AudioSet event detection via AST (laughter, clapping, cheering, applause, music, etc.) |
| `VideoClippingService` | FFmpeg wrapper — audio extraction, duration probing, clip cutting |
| `TranscriptionChunkBatchService` | Batches chunk DB writes for streaming transcription performance |
| `SettingsService` / `SetupService` | Config persistence (Ollama URL, model, provider, analysis params) |
| `PrerequisiteService` | Startup checks for Python, FFmpeg, torch, transformers, soundfile, audio events, OpenCV face tracking and Pillow emoji overlays |
| `StudioController` / `StudioService` | Studio boot JSON, edit-config persistence, assets, brand kits, re-analysis, AI coach/translate endpoints |
| `RenderService` / `RenderCommandBuilder` / `AssSubtitleBuilder` | Native FFmpeg studio renderer: 9 ASS caption templates, reframe/split, looks, overlays, timeline pieces, transitions, audio enhance/music ducking, MP4/WebM + SRT + cover |
| `FaceTrackService` + `scripts/track_faces.py` | Optional OpenCV face tracking for auto-reframe (falls back to center crop) |
| `AiStudioService` | Local-LLM AI coach (tips, hooks, trim, platform copy), caption translation (10 languages), caption restyle |
| `LocalClipScorer` / `ClipAutoStyle` | Offline clip scorer fallback and keyword/emoji auto-style (heuristics ported from Clipmint, MIT) |
| `YtDlpImportService` | Server-side link import via yt-dlp (downloaded per OS/arch into storage tools dir on first use) |
| `SubtitleImportService` / `SubtitleParser` | SRT/VTT import directly into transcript chunks (skips transcription) |

### Python Scripts (`scripts/`)

| Script | Purpose |
|---|---|
| `transcribe_parakeet.py` | Streaming transcription with NVIDIA Parakeet (15s chunks, 5s overlap) |
| `transcribe_faster_whisper.py` | Streaming transcription with Faster-Whisper (CTranslate2, model configurable) |
| `detect_scenes.py` | Scene-cut detection via PySceneDetect |
| `analyze_audio.py` | Optional AudioSet audio-event detection via transformers AST (`MIT/ast-finetuned-audioset-10-10-0.4593`) |
| `diarize_speakers.py` | Optional speaker diarization via pyannote.audio |
| `track_faces.py` | Optional OpenCV face/webcam tracking for auto-reframe and split-screen boxes (per-sample faces, corner webcam heuristic; falls back to center/default) |
| `render_emoji.py` | Optional Pillow color emoji PNG + animated RGBA frame sequence overlays for native renders (pop-in/wiggle; static PNG / ASS glyph fallback when unavailable) |
| `check-clipmint-upstream.ps1` | GitHub REST check of the Clipmint upstream baseline/issues/PRs |

### Data Model (SQLite)

- **VideoJob** — central entity: file path, status, transcription text, word timestamps, duration
- **TranscriptionChunk** — indexed chunks from streaming transcription (for live display + editing)
- **ClipSuggestion** — AI-generated moment suggestions with time range, title, reason, confidence, locked/selected state, moment score breakdown, `editConfig` (studio edit JSON), `aiMeta` (virality rubric, evidence, weaknesses, hook, caption, hashtags, keywords, emojis, local score, coach, translations)
- **AnalysisEvent** — timestamped analysis signals by type (`audio`, `vision`, `speaker`) used by the timeline, LLM context and moment scoring
- **SceneBoundary** — detected scene cut boundaries
- **Clip** — final generated video clip file reference
- **BrandKit** — saved brand profiles (logo, position/size/opacity, CTA, caption/look defaults)
- **JobAsset** — per-job uploaded assets (music, B-roll, logo, sfx) under the job storage directory
- **RenderRecord** — native FFmpeg render status/progress/outputs (MP4/WebM, SRT, cover PNG)

---

## Getting Started

### Prerequisites

> **Don't have [Chocolatey](https://chocolatey.org/) yet?** Install it first — run this in an **elevated PowerShell** (Run as Administrator):
>
> ```powershell
> Set-ExecutionPolicy Bypass -Scope Process -Force
> [System.Net.ServicePointManager]::SecurityProtocol = [System.Net.ServicePointManager]::SecurityProtocol -bor 3072
> iex ((New-Object System.Net.WebClient).DownloadString('https://community.chocolatey.org/install.ps1'))
> ```

| Requirement | Version | Install (Chocolatey) | Link |
|---|---|---|---|
| [Java (JDK)](#java) | 25+ (LTS) | `choco install microsoft-openjdk25` | [adoptium.net](https://adoptium.net/temurin/releases/?version=25) |
| [Apache Maven](#apache-maven) | 3.9+ | `choco install maven` | [maven.apache.org](https://maven.apache.org/install.html) |
| [Python](#python) | 3.10+ | `choco install python` | [python.org](https://www.python.org/downloads/) |
| [FFmpeg](#ffmpeg) | 6+ | `choco install ffmpeg` | [ffmpeg.org](https://ffmpeg.org/download.html) |
| [Ollama](#ollama) | latest | `choco install ollama` | [ollama.com](https://ollama.com/download) |

#### Java

The project targets **Java 25 LTS**. Any OpenJDK 25 distribution works.

```powershell
# Chocolatey (Microsoft OpenJDK 25)
choco install microsoft-openjdk25 -y

# Or Eclipse Temurin
choco install temurin25jdk -y

# Verify
java -version
```

#### Apache Maven

```powershell
choco install maven -y

# Verify
mvn -v
```

#### Python

Used for transcription backends (Parakeet, Faster-Whisper) and scene detection.

```powershell
choco install python -y

# After install, install transcription dependencies
cd scripts
pip install -r requirements.txt
```

The `requirements.txt` covers `torch`, `transformers`, `soundfile`, `faster-whisper`, and `scenedetect`.

#### FFmpeg

Required for audio extraction and video clipping. Must be on PATH.

```powershell
choco install ffmpeg -y

# Verify
ffmpeg -version
```

#### Ollama

Local LLM server for highlight extraction. Runs on `http://localhost:11434` by default.

```powershell
# Chocolatey
choco install ollama -y

# Or PowerShell installer
irm https://ollama.com/install.ps1 | iex
```

After installation, pull a model:

```powershell
ollama pull qwen2.5
```

### Browser support (Firefox-first)

OVC is a **server-rendered web app** — there is no PWA, Electron shell or Chromium-only dependency. The
canonical export path is **server-side FFmpeg rendering**, which works identically in Firefox, Chrome, Edge,
Safari and mobile browsers:

- **Wrapped Studio** (`/job/{id}/studio`) uses browser WebCodecs when available (Chromium/Firefox with full
  support) but automatically detects Firefox or missing/partial WebCodecs (`VideoEncoder` / `AudioEncoder` /
  mp4 muxer) and routes the **Export** button to OVC's server-side FFmpeg render, showing progress and
  Download MP4 / SRT / Cover PNG links plus a shortcut to Native Studio. Export never hangs silently.
- **Native Studio** (`/job/{id}/studio/native`) previews the layout, captions, tracking and split layout live
  in the browser and renders via server FFmpeg. Its preview follows cached face/webcam tracking
  (`GET /api/jobs/{id}/tracking?preview=1`) for tracked crop-center reframing and draws an approximate
  split-screen composite using the chosen/detected cam/game boxes, falling back to center crop.
- **Packaging:** unlike Clipmint (browser WebCodecs/PWA), OVC intentionally has no desktop shell; Firefox gets
  the same edit/render/download flow through the server renderer. See `docs/CLIPMINT-PARITY-STATUS.md`.

### Studio & Clipmint-parity features

OVC has two studio experiences that share the same server-side edit-config JSON:

- **Wrapped Studio** (`/job/{id}/studio`) — a MIT-licensed Clipmint v1.9.2 client editor subset vendored under
  `/studio/` and bridged to OVC jobs (`studio/ovc-bridge.js`). Gives the full browser editor (9 animated caption
  templates, face tracking reframe, timeline pieces, smart edits, overlays/B-roll, looks, brand kits, AI coach panel,
  transcript studio, browser WebCodecs export). Clipmint's Whisper stack and cloud AI keys are **not** bundled; OVC
  supplies the video, transcript and suggestions and autosaves edits back to the job. See `THIRD_PARTY_NOTICES.md`
  and `studio/NOTICE.md`.
- **Native Studio** (`/job/{id}/studio/native`) — built with OVC's Bulma + vanilla JS stack. Live caption/layout
  preview, caption template/colors/keywords/emojis, word editing, translation, layout/aspect, continuous face-tracked
  auto-reframe, split-screen gaming layout (50/50, 40/60, 30/70 presets, facecam top/bottom, manual boxes or
  auto-detected corner webcam / two-speaker boxes), look presets/sliders, overlays/elements, B-roll images/videos
  (full-screen cutaway or PiP with Ken Burns/gentle zoom), music with auto-ducking, voice enhance, synthesized SFX
  patterns (subtle/punchy/off), logo/CTA, brand kits, timeline pieces (split/remove, editable start/end/speed/volume,
  drag trim handles on the timeline strip, click/drag playhead scrubbing), AI coach, re-analysis controls, keyboard
  shortcuts (Space play/pause, K stop, J/L ±2s, arrow frame step, S split, I/O set trim start/end, E render,
  Delete/Backspace remove selected piece, Ctrl+Z/Ctrl+Shift+Z undo/redo, `?` shortcut help), caption
  find-and-replace-all, transcript search matches with clip creation, and a server-side **FFmpeg render** (H.264/AAC
  MP4 or VP9/Opus WebM + SRT sidecar + cover PNG) with progress polling. Native ASS captions use the same bundled
  OFL fonts as the wrapped editor (`Montserrat`, `Poppins`, `Figtree`, `Bebas Neue`, `Luckiest Guy`, `Archivo Black`,
  `Permanent Marker`) extracted into a per-render `fonts/` dir for libass/drawtext, and follow Clipmint's Canvas layout
  rules (template font scales, 84% safe-width wrapping, easeOutBack multi-keyframe pop/active scale, active/keyword
  colors, Highlighter active-word boxes, Neon glow, Marker underline, Karaoke wipe, reveal/slide/fade entries, animated
  color emoji overlays with static PNG / ASS fallback, hook card, CTA pill and progress track/fill). The native preview
  loads the same bundled @font-face fonts and shares template constants from the server boot JSON.
- **Native Smart Zoom / punch-ins** — `zoomStyle` = `smart` | `punch` | `off` plus `zoomIntensity` (50–200%, UI slider).
  Smart mode picks punch-in moments from the strongest keyword lines (about one per 8s of finished clip, never in the
  hook, minimum 4s apart, scoring numbers/power words/punctuation/short groups) with easeOut in / easeInOut out and
  adds stepped 1.07× zoom cuts toggling at jump cuts (≥1.8s apart, smart only). The server applies zoom as a time-varying
  FFmpeg scale+crop wrapper after layout/reframe, so it composes with tracked auto-reframe, letterboxing, split-screen
  boxes and xfade transitions; `zoomStyle`/`intensity` round-trip with the wrapped editor.
- **Native direct manipulation** — in Split-screen layout, **Edit boxes on preview** turns the preview canvas into a
  source-frame box editor (pointer + touch): drag to move, corner handles to resize, and **Draw mode** to draw a new
  facecam/gameplay box anywhere, synced live with the numeric normalized fields and the split preview composite. The
  timeline strip under the preview has draggable start/end trim handles per piece, click/drag playhead scrubbing, and
  editable start/end/speed/volume fields; box and trim edits round-trip through the same edit-config JSON as the wrapped
  editor. Keyboard Delete/Backspace removes the selected piece.
- **Animated color emoji** — `render_emoji.py` renders a short RGBA frame sequence (15 fps, up to 2.5s) per emoji with an
  easeOutBack pop-in (~0.25s overshoot) and gentle sinusoidal rotation on a padded canvas; FFmpeg overlays it time-shifted
  to the caption cue and holds the upright final frame until cue end. Falls back to the static PNG or ASS glyph emoji
  when Pillow/frames are unavailable.
- **Runtime font-size calibration** — native caption font scales are no longer tied to Windows DirectWrite measurements:
  `FontCalibrator` renders one libass sample sheet via FFmpeg (`WELCOME` at 200px per bundled TTF), measures ink bounds in
  Java, compares with AWT glyph bounds, derives per-family libass/AWT scales and caches them per OS under
  `~/.ovc/font-calibration-<os>.properties`. Falls back to the built-in measured constants if FFmpeg/libass calibration
  fails, so Linux/macOS renders stay consistent with the browser preview.
- **AI features (local LLM only via Ollama/Bionic)** — virality rubric (virality 0-99 with hook/flow/value/trend,
  evidence, weaknesses, hook title, caption, hashtags, keywords, emojis), offline local scorer fallback, keyword/emoji
  auto-style, AI coach (tips, 3 hook variants, trim suggestion, copy for TikTok/Reels/Shorts/LinkedIn/X), caption
  translation to 10 languages, and re-analysis with length range/count/genre/focus/avoid-shown controls.
- **Inputs** — upload/local file, yt-dlp link import (YouTube/Twitch etc.; yt-dlp is downloaded on first use into the
  storage `tools/` directory, updated at most daily, old downloads cleaned after 3 days), and SRT/VTT subtitle import
  (upload alongside a video or post to `/api/jobs/{id}/subtitles`) which skips transcription.
- **Fonts** - caption styles use bundled OFL Fontsource fonts in `/studio/fonts/` (woff2, wrapped preview/native
  preview) and derived TTF copies in `src/main/resources/fonts/` extracted into each native render's `fonts/` dir for
  FFmpeg libass `fontsdir` and `drawtext fontfile=`. No system font install is required; both editors and the native
  renderer use the same families (`Montserrat` 800/900, `Poppins` 700/800, `Figtree` 700, `Bebas Neue`, `Luckiest Guy`,
  `Archivo Black`, `Permanent Marker`). Per-family libass font scales are self-calibrated on the host OS at render time
  (cached; falls back to measured constants if calibration fails). See `THIRD_PARTY_NOTICES.md` for attribution/license.
- **Prerequisites for native render** — FFmpeg with libass/libx264 (and libvpx/libopus for WebM) on PATH. Face/webcam
  tracking is optional: install `python -m pip install "opencv-python-headless>=4.8,<5"` (OpenCV 5.x removed
  `cv2.CascadeClassifier` used by the Haar detector) and toggle **Face Tracking** in Setup/Settings (enabled by default;
  config key `ovc.face-tracking.enabled`). When unavailable/disabled it logs a warning and uses center crop or the
  default split layout. Tracking data is cached per job and exposed at `GET /api/jobs/{id}/tracking`; native
  auto-reframe uses continuous keyframed crop expressions and split layout auto-detects a corner webcam or two-speaker boxes.
- **Color emoji overlays (optional)** — `python -m pip install "pillow>=10"` enables Pillow rendering of color emoji
  PNGs + animated pop/wiggle RGBA frame sequences (using the OS color emoji font, e.g. Segoe UI Emoji/Noto Color Emoji)
  composited by FFmpeg with per-emoji timing. Without Pillow or a color emoji font, native renders gracefully fall back
  to static PNG / ASS emoji glyphs (monochrome in libass).
- **Hardware-accelerated FFmpeg rendering (optional, auto by default)** — `ovc.render.hw-accel` selects the H.264
  encoder for native MP4 renders: `auto` (default), `none`, `nvenc`, `qsv`, `amf`, `videotoolbox`, `vaapi`.
  At runtime OVC lists encoders with `ffmpeg -encoders` and probes each candidate with a tiny 4-frame test encode
  (drivers/containers can list encoders that fail). Platform candidate order and per-vendor encoder args:

  | Platform | Candidate order | Encoder args (quality mapped per vendor) |
  |---|---|---|
  | Windows | NVENC → QSV → AMF | NVENC `-preset p5 -tune hq -rc vbr -cq 20`; QSV `-preset medium -global_quality 20`; AMF `-rc cqp -qp_i 20 -qp_p 22 -qp_b 24` |
  | macOS | VideoToolbox | `-profile:v high -q:v 65` |
  | Linux | NVENC → QSV → VAAPI | VAAPI `-qp 20` with `format=nv12,hwupload` + `-vaapi_device` (default `/dev/dri/renderD128`, override `OVC_VAAPI_DEVICE`) |
  | Always fallback | libx264 | `-preset veryfast -crf 20` (software) |

  Optional hardware decode (`-hwaccel cuda` for NVENC, `qsv` for QSV, `d3d11va` for AMF, `videotoolbox` for Apple) is
  tried first and retried with software decode if it fails. If a hardware encode fails at runtime the server logs a
  warning and automatically retries the next working candidate, finally libx264. Audio stays AAC unchanged; filters
  (libass captions, drawtext, xfade, overlay, B-roll) still run on CPU, so speedups come from decode/encode.
  Setup/Settings show the probe status and active encoder; `GET /api/render/hw-accel[?mode=...]` reports detection,
  probe results, chain and notes. Render status/log lines include the active encoder (e.g. `h264_nvenc+hwdecode`).
  WebM/VP9 renders stay on software `libvpx-vp9`. Choosing an unavailable encoder logs a warning and falls back to the
  auto-selected working candidate.

### Development

```bash
# Start in dev mode (hot reload)
run-dev.bat
# → http://localhost:9100
```

### Tests

```bash
mvn test                       # JUnit unit tests (ASS builder, render command builder, scorer, parsers, config)
```

- Playwright smoke test: `tests/studio-smoke.mjs` with `tests/fixture.mp4` + `tests/fixture.srt`
  (run in CI via `.github/workflows/studio-smoke.yml` for Chromium desktop, Firefox desktop and Firefox
  iPhone 13 viewport; locally needs `cd tests && npm install && npx playwright install chromium firefox`, then
  `node studio-smoke.mjs http://localhost:9100 chromium` or `... firefox` or `... firefox "iPhone 13"`;
  set `SMOKE_SCREENSHOT_DIR` to keep screenshots outside the repo).
- See `docs/CLIPMINT-PLAN.md` for the parity plan/matrix and `docs/CLIPMINT-PARITY-STATUS.md` for status.

### Build Uber-Jar

```bash
# Build self-contained jar
build-uberjar.bat

# Run
java -jar target/ovc-1.9.0-runner.jar
```

### First Run

1. Open `http://localhost:9100`
2. Setup page checks prerequisites and configures storage path, Ollama/Bionic LLM provider, model, transcription provider and optional audio event analysis
3. Upload a video (optionally with SRT/VTT subtitles), select a local file, or paste a video link
4. Watch the live transcription stream, review/edit, then proceed to AI analysis
5. Review suggestions in Moment Explorer, open a clip in Studio (wrapped or native), edit and export

---

## Configuration

All settings are stored in `application.properties` with runtime overrides via the Settings page:

| Setting | Default | Description |
|---|---|---|
| `ovc.llm.provider` | `ollama` | LLM runtime: `ollama` (native API) or `bionic` (OpenAI-compatible API) |
| `ovc.ollama.url` | `http://localhost:11434` | Ollama server URL |
| `ovc.ollama.model` | `qwen2.5` | Ollama LLM model for analysis |
| `ovc.bionic.url` | `http://localhost:1234/v1` | Bionic (LM Studio successor) OpenAI-compatible base URL |
| `ovc.bionic.api-key` | unset | Optional Bionic Bearer token (never logged) |
| `ovc.bionic.analysis-model` | `qwen2.5-7b-instruct` | Bionic text model for transcript analysis/highlight extraction |
| `ovc.bionic.refinement-model` | unset | Optional separate Bionic model for refinement (empty = analysis model) |
| `ovc.bionic.vision-model` | `qwen2.5-vl-7b-instruct` | Bionic multimodal model for frame analysis |
| `ovc.bionic.model` | unset | Legacy single-model fallback when role-specific Bionic keys are absent |
| `ovc.transcription.provider` | `parakeet` | `parakeet` or `faster-whisper` |
| `ovc.transcription.model` | `large-v3` | Whisper model size |
| `ovc.analysis.segment-size` | `3000` | Words per analysis segment |
| `ovc.analysis.overlap-words` | `300` | Overlap between segments |
| `ovc.analysis.max-suggestions` | `15` | Max clip suggestions per video |
| `ovc.clip.codec` | `copy` | FFmpeg codec (`copy` = no re-encode) |
| `ovc.clip.format` | `mp4` | Output container format |
| `ovc.render.hw-accel` | `auto` | Native render hardware encoder: `auto`, `none`, `nvenc`, `qsv`, `amf`, `videotoolbox`, `vaapi` (probed, falls back to libx264) |
| `ovc.audio-events.enabled` | `false` | Opt-in AudioSet audio event analysis (laughter, clapping, cheering, applause, music, etc.) |
| `ovc.audio-events.model` | `MIT/ast-finetuned-audioset-10-10-0.4593` | AST audio-classification model (BSD-3-Clause, ~350MB; cached on first use) |
| `ovc.audio-events.threshold` | `0.35` | Minimum event confidence score (0–1) |
| `ovc.audio-events.min-duration` | `1.0` | Drop merged audio events shorter than this (seconds) |
| `ovc.audio-events.merge-gap` | `0.5` | Merge same-label events separated by at most this gap (seconds) |

---

## Project Structure

```
OpenVideoClipper/
├── pom.xml                          # Maven config (Quarkus 3.38, Java 25, SQLite, Qute)
├── run-dev.bat                      # Dev server launcher
├── build-uberjar.bat                # Production build script
├── scripts/                         # Python transcription/detection/tracking backends
│   ├── transcribe_parakeet.py
│   ├── transcribe_faster_whisper.py
│   ├── detect_scenes.py
│   ├── analyze_audio.py
│   ├── diarize_speakers.py
│   ├── track_faces.py
│   ├── check-clipmint-upstream.ps1
│   └── requirements.txt
├── src/main/java/com/openvideoclipper/
│   ├── OvcApplication.java          # Quarkus entry point
│   ├── DatabaseInitializer.java     # SQLite DB migrations
│   ├── config/                      # OvcConfig, StorageConfig
│   ├── entity/                      # VideoJob, ClipSuggestion, BrandKit, JobAsset, RenderRecord, etc.
│   ├── repository/                  # Panache repositories
│   ├── rest/OvcController.java      # Main HTTP routes + HTMX fragments
│   ├── rest/StudioController.java   # Studio API, assets, brand kits, AI, renders, imports
│   ├── service/                     # Business logic layer
│   │   ├── VideoService.java        # Core orchestrator
│   │   ├── StudioService.java, AiStudioService.java, YtDlpImportService.java, SubtitleImportService.java
│   │   ├── studio/                  # RenderService, RenderCommandBuilder, AssSubtitleBuilder, SmartZoom, FontCalibrator, EmojiRenderService, HwAccelProvider/HwAccelService, FaceTrackService, SfxLibrary
│   │   ├── transcription/           # Provider abstraction (Parakeet, FasterWhisper)
│   │   ├── analysis/                # AnalysisProvider implementations
│   │   └── VideoClippingService.java
│   ├── processing/                  # JobExecutionManager, LLMProvider, factories
│   └── utils/                       # StorageUtils, LogUtil
├── src/main/resources/
│   ├── application.properties       # Quarkus + OVC config
│   ├── templates/                   # Qute HTML templates (incl. studioHost.html, studioNative.html)
│   └── META-INF/resources/          # Static assets
│       ├── js/                      # ovc.js, state.js, transcriptionKaraoke.js, studio-native.js
│       ├── studio/                  # Vendored Clipmint editor subset (MIT) + ovc-bridge.js + NOTICE.md
│       └── css/                     # ovc.css, bulma.min.css
├── tests/                           # Playwright smoke script + fixture (CI only)
├── docs/                            # Clipmint parity plan/status and upstream watch baseline
└── target/                          # Build output (gitignored)
```
