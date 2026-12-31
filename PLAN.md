# Project Plan: Enhanced Video Clipping & Analysis

## Current Status
- [x] Fix transcription bugs (Transformers `char_offsets` bug and OOM prevention in `transcribe_parakeet.py`)
- [x] Implement Transcription Review step (User can edit transcription before analysis)
- [ ] Implement Enhanced Analysis Pipeline (Multi-step: Audio Events, Speakers, Scenes, Semantic)
- [x] Support Multi-Provider Transcription (Faster-Whisper, etc.)
- [ ] Implement Moment Scoring (Combining audio/semantic signals with LLM)

---

## Detailed Roadmap

### Phase 1: Transcription Review (The "Middle Step") ✅ DONE
*Goal: Allow users to correct transcription errors before wasting expensive AI resources on analysis.*
- [x] **Backend**:
    - Update `JobStatus` to include `TRANSCRIPTION_REVIEW`.
    - Update `VideoService.continueProcessingImpl` to transition to `TRANSCRIPTION_REVIEW` after transcription.
    - Implement `VideoService.updateTranscription(jobId, text)` to save edited text and transition to `ANALYZING`.
    - Implement `OvcController.updateTranscription` endpoint.
    - Implement `VideoService.updateTranscriptionChunk` for inline chunk editing.
    - Implement `OvcController.updateTranscriptionChunk` endpoint.
- [x] **Frontend**:
    - Created split-screen live transcription fragment (`liveTranscriptionFragment.html`) with video playback (left) and editable transcript chunks (right).
    - Click-to-edit chunks with inline save/cancel.
    - Karaoke-style word highlighting synced to video playback (`transcriptionKaraoke.js`).
    - Real-time streaming chunk updates during `TRANSCRIBING` status.
    - "Proceed to Review" button appears when transcription completes, submits concatenated chunks to `/transcription-review`.

### Phase 2: Enhanced Analysis Pipeline (partial)
*Goal: Moving from just LLM highlights to a multi-modal understanding of the video.*
- [x] **Core Architecture**:
    - Create `AnalysisService` to orchestrate multiple providers.
    - Define `AnalysisProvider` interface and `AnalysisResult` structures.
    - Granular per-step progress tracked in `JobExecutionManager` analysis steps (Phase 5 UI).
- [x] **Providers to Implement**:
    - [x] `SceneCutAnalysisProvider` (PySceneDetect)
    - [x] `AudioEventAnalysisProvider` (AudioSet AST via transformers; laughter, clapping, cheering, applause, music, etc.)
    - [x] `SpeakerDiarizationProvider` (pyannote.audio, optional; needs `pyannote.audio` + `HF_TOKEN`)
    - [ ] `SemanticAudioProvider` (CLAP: semantic search) — follow-up
- [x] **Database**:
    - [x] Generic `AnalysisEvent` entity stores vision / speaker / audio events alongside `SceneBoundary`.

### Phase 3: Multi-Provider Transcription Support ✅ DONE
*Goal: Provide faster and more robust transcription options.*
- [x] **Implement `FasterWhisperTranscriptionProvider`**:
    - Created `transcribe_faster_whisper.py` with streaming mode (15s chunks, 5s overlap) and resume capability.
    - Added `FasterWhisperTranscriptionProvider.java` with chunk callback for real-time persistence.
    - Uses `faster-whisper` library (CTranslate2) for high performance.
    - Supports model selection via config (default: large-v3).
- [x] **Update Config**:
    - Provider dropdown in `setup.html` automatically shows both `parakeet` and `faster-whisper` via `TranscriptionService.getAllProviders()`.

### Phase 4: Moment Scoring & Intelligent Highlights (partial)
*Goal: Use all gathered data to find the "best" moments.*
- [ ] **Scoring Engine**:
    - [x] Combine LLM confidence with transcript keyword signals, scene alignment and vision events (`MomentScoringService`).
    - [ ] Cheering/Laughter/Excitement now come from transcript keywords; Volume Spikes need the audio-event provider (follow-up).
- [x] **Highlight Refinement**:
    - [x] Adjust clip boundaries based on scene boundaries (existing snap logic; speaker-boundary refinement follow-up).

### Phase 5: UI/UX Completion
- [x] **Advanced Timeline**: Show transcription, speaker labels, and events on a single timeline.
- [x] **Analysis Progress**: Granular progress updates for each analysis step.
- [x] **Moment Explorer**: Filterable view of scored highlights.

### Phase 6: Clipmint Parity (two tracks, one data model)
- [x] **P0 Licensing / plan**: LICENSE MIT (c) 2026 monsterwhat, `THIRD_PARTY_NOTICES.md`, `docs/CLIPMINT-PLAN.md`, `scripts/check-clipmint-upstream.ps1` + baseline.
- [x] **P1 Data model + Studio API**: `ClipSuggestion.editConfig`/`aiMeta`, `BrandKit`, `JobAsset`, `RenderRecord`, SQLite migrations, boot JSON `/api/jobs/{id}/studio`, edit-config PUT, asset upload/serve, brand-kit CRUD, render endpoints.
- [x] **P2 Track W wrapped Studio**: Clipmint v1.9.2 editor subset vendored under `/studio/` (no Whisper stack, no cloud AI), `ovc-bridge.js` boot/save, `/job/{id}/studio` host page, Open Studio buttons.
- [x] **P3 Track N native renderer**: `AssSubtitleBuilder` (9 templates, keywords, emojis, hook/CTA, SRT), `RenderCommandBuilder` (aspect/reframe/split, looks+presets+bars, overlays/B-roll/logo, timeline pieces, xfade transitions, audio enhance + sidechain music ducking, SFX, progress bar), `RenderService` FFmpeg async + progress + MP4/WebM + SRT + cover; optional `track_faces.py` with center-crop fallback.
- [x] **P4 AI parity**: virality rubric in `LLMHighlightService` (tolerant JSON), `aiMeta` persistence, `LocalClipScorer` fallback + local pick signal, `ClipAutoStyle` keyword/emoji fallback, AI Coach/translate/restyle endpoints, re-analysis controls (length/count/genre/focus/avoid), local fallback when LLM unavailable.
- [x] **P5 Inputs**: yt-dlp server-side link import (tools dir download, daily update check, 3-day cleanup, progress), SRT/VTT subtitle import (upload page + job endpoint), transcription skip when transcript provided, render/asset cleanup on re-analyze/delete.
- [x] **P6 Native Studio**: `/job/{id}/studio/native` with preview overlay, captions/layout/elements/look/audio/transcript/brand/coach/export/re-analyze tabs, transcript search + create clip from selection, save debounce, render progress/downloads.
- [x] **P7 QA/CI/docs**: JUnit tests (ASS, render command builder, scorer/auto-style, edit config, subtitles, yt-dlp mapping), Playwright smoke script + fixture under `tests/`, `studio-smoke.yml` CI workflow, README/AGENTS/PARITY docs updated, upstream watch re-run.
- [x] **Studio hardening (post-P7)**: continuous per-frame face-tracked crop keyframes, split-screen presets + auto webcam/two-speaker boxes + manual boxes, scheduled SFX patterns (pop/ding/whoosh/impact), B-roll full-screen/PiP with image Ken Burns and video gentle motion, wrapped iframe light/dark theme sync + mobile nav fix, native B-roll upload overlay creation, TRANSCRIPTION_REVIEW reload state fix. Playwright smoke verified locally in Chromium desktop and iPhone 13 emulation (2026-12-30, owner-authorized).
- [x] **Native parity follow-up**: verified real OpenCV 4.x face detection, corner-webcam heuristic, two-speaker split boxes and continuous keyframed auto-reframe end-to-end; improved native ASS captions toward Clipmint Canvas templates (width-based wrapping, per-token events, calibrated libass font scale, active/keyword colors, Highlighter per-word boxes, Neon glow, Marker underline, Karaoke wipe, reveal/slide/fade entries, emoji pop-in, hook card, CTA pill and progress track/fill); added native Space/S/Ctrl+Z/Ctrl+Shift+Z shortcuts, fix-all caption replace, transcript search match count + clip creation; wrapped bridge maps normalized edit-config caption/hook/CTA/cam fields. Playwright smoke (desktop + iPhone 13) passes and wrapped/native frame comparisons are documented in `docs/CLIPMINT-PLAN.md`.
- [x] **Native parity v1.6.0**: bundled OFL fonts now drive native rendering (TTF extracts in `src/main/resources/fonts/` copied to per-render `fonts/` for libass `fontsdir` + `drawtext fontfile=`; dropped system-font width ratios and calibrated per-family libass scale), optional Pillow color-emoji PNG overlays with per-emoji FFmpeg timing + ASS fallback, multi-keyframe easeOutBack `\t` chains, shared server template specs + bundled @font-face in the native preview, OpenCV 4.x prerequisite check + `ovc.face-tracking.enabled` setup/settings toggle, 52 JUnit tests, Playwright smoke desktop/mobile, 9-template/ hook/CTA wrapped-vs-native comparison grids in temp.
- [x] **Firefox-first v1.7.0**: wrapped Studio detects Firefox/missing WebCodecs and routes Export to server-side FFmpeg render (progress + MP4/SRT/cover links + Native Studio shortcut); native preview follows cached tracking for tracked crop-center reframe and split-screen composite approximation; Pillow + OpenCV prerequisite checks surfaced in Setup/Settings; Playwright smoke + CI matrix covers Chromium desktop and Firefox desktop/mobile.
- [x] **Hardware-accelerated FFmpeg v1.8.0**: platform-agnostic `HwAccelProvider` (NVENC/QSV/AMF/VideoToolbox/VAAPI/NONE) with per-platform candidate order, tiny test-encode probes, per-vendor encoder args, VAAPI `format=nv12,hwupload`, optional hardware decode retry, automatic runtime fallback to next candidate/libx264 with warnings, `ovc.render.hw-accel` config, Setup/Settings status + dropdown, render status/log encoder, unit tests for every vendor with mocked probes.
- [x] **Clipmint parity completion v1.9.0**: native `SmartZoom` punch-ins/zoom cuts (`zoomStyle` smart/punch/off + intensity), preview canvas direct split-box draw/move/resize (pointer/touch + draw mode), timeline strip trim handles/scrub + editable speed/volume, full native keyboard shortcuts, animated Pillow emoji frame sequences (pop/wiggle + fallback), runtime libass/AWT font calibration cached per OS, wrapped↔native boxes/trims round-trip; 82 JUnit tests and Playwright smoke across Chromium/Firefox desktop/mobile.
- Follow-ups: CLAP semantic audio provider; remaining differences are OS/libass font metric scaling differences on non-Windows hosts (scale table measured on Windows DirectWrite), ASS/PNG approximations for some easing/tilt/shadow details, and monochrome libass emoji fallback when Pillow/color emoji fonts are unavailable. Full drag-and-drop canvas editing remains in wrapped Studio (`?clip=` deep link works).
