# OpenVideoClipper

- Path: `OpenVideoClipper`
- Branch: `main`

## What this is

Self-hosted single-user web application (OVC) that uploads or selects local videos, transcribes audio with a Python speech backend (Parakeet or Faster-Whisper), lets the user review/edit the transcript, analyzes the transcript with a local Ollama LLM (optionally frame analysis with a vision model) to propose clip-worthy moments, and cuts selected clips with FFmpeg. State lives in SQLite; the UI is server-rendered Qute HTML enhanced with HTMX and small vanilla-JS scripts.

## Stack

- Java 25 (`maven.compiler.release=25`), Quarkus 3.38.3, Maven
- Quarkus REST (`quarkus-rest`, `quarkus-rest-jackson`), Qute templates, Hibernate ORM with Panache
- SQLite via `sqlite-jdbc` + `hibernate-community-dialects` (`SQLiteDialect`), schema generated/updated by Hibernate plus manual migrations in `DatabaseInitializer`
- Frontend: Qute templates in `src/main/resources/templates`, Bulma CSS, HTMX 2.0.4 from CDN, vanilla JS in `src/main/resources/META-INF/resources/js`
- Python 3.10+ scripts in `scripts/` (`transcribe_parakeet.py`, `transcribe_faster_whisper.py`, `detect_scenes.py`), FFmpeg/FFprobe on PATH, Ollama HTTP API

## Commands

<!-- Only keep commands you have actually run successfully. -->

- Run / dev: `mvn quarkus:dev "-Dnet.bytebuddy.experimental=true"` (serves on `http://localhost:9100`; `run-dev.bat` wraps this with `mvn clean`)
- Test: `mvn test` (currently no test sources; succeeds with "no tests")
- Lint / typecheck: `mvn -q -DskipTests compile`
- Build: `mvn -q -DskipTests package` -> `target/ovc-1.5.0-runner.jar` (`build-uberjar.bat` wraps the packaged build)

## Conventions

- Single REST resource `rest/OvcController` owns all routes and returns Qute `TemplateInstance.render()` strings; HTMX fragments live under `templates/fragments/` and are injected by `@Location`.
- Business logic lives in `service/` (`VideoService` orchestrates the job pipeline); persistence uses Panache repositories in `repository/` and entities in `entity/`.
- Background job workers call `Arc.container().requestContext().activate()` and manage `UserTransaction` manually; they are NOT CDI request-scoped.
- In-memory job progress/phases live in `processing/JobExecutionManager`; transcription streaming is batched by `TranscriptionChunkBatchService`.
- Logging goes through `utils/LogUtil`; do not add silent catches (note existing legacy catches, fix when touching them).
- UI state/theme is in `state.js` (`OVCState`) / `ovc.js`; dark mode is CSS driven by `[data-theme="dark"]` on `<html>`.
- Analysis providers implement `service/analysis/AnalysisProvider` and are discovered via CDI `Instance<AnalysisProvider>`; scene cuts persist in `SceneBoundary`.

## Gotchas

- Optional config properties (`ovc.ollama.keep-alive`, `ovc.transcription.cache-path`) must stay UNSET in `application.properties`; empty values make SmallRye fail startup with `SRCFG00040`.
- `VideoJob.status` has a SQLite CHECK constraint; adding enum values requires a migration in `DatabaseInitializer` (Hibernate `generation=update` does not alter CHECK constraints).
- `run-dev.bat` runs `mvn clean` first, wiping `target/`.
- On Java 25, Quarkus dev/build needs `-Dnet.bytebuddy.experimental=true` (set in `pom.xml` jvmArgs and dev scripts).
- Qute has `quarkus.qute.strict-rendering=false`, so missing/typo expressions render empty instead of failing loudly; verify rendered HTML.
- `scripts/` paths are relative to the process working directory (repo root when launched via `run-dev.bat`).
- Existing SQLite DB lives under the configured `storage.path` (default Windows: `%APPDATA%\ovc\ovc.db`, config at `~/.ovc/config.properties`); user settings override `application.properties` at startup.
- Qute parses `{...}` anywhere in a template, including inline JS and HTMX attributes; escape JS object literals with `\{` (e.g. `hx-vals='js:\{...}'`, `htmx.ajax(..., \{...})`).
- Hibernate with SQLite logs `index ... already exists` warnings on startup for explicitly declared `@Index` annotations; schema still works (pre-existing for `transcription_chunks`).

## Notes

- 2026-12-20: Initial memory filled from repo code/manifests/README. Verified `mvn -q -DskipTests compile` works before edits.
- 2026-12-20: Phase 5 UI added: `/job/{id}/timeline` (transcript + speaker + events + highlights), `/job/{id}/moments` (filterable scored highlights), granular analysis steps in `JobExecutionManager` + `/job/{id}/progress` + SSE state `analysisSteps`. Backend additions: `AnalysisEvent` entity/repo, `MomentScoringService` (`momentScore`/`scoreBreakdown` on `ClipSuggestion`), optional `SpeakerDiarizationProvider` (`diarize_speakers.py`, requires pyannote.audio + HF_TOKEN). Audio-event/CLAP providers and volume-spike scoring remain follow-up.
- 2026-12-20: UI flow fixes: Qute brace escaping (setup/storageTree/suggestions), `selectVideoFile` JS hook added, upload page stops at TRANSCRIPTION_REVIEW and shows review link, upload/create/relocate error redirects URL-encoded, `settings?saved=1` flag passed via model, transcript span toggle no longer swaps in suggestion card, range video streaming without whole-file allocation, lazy `s.job.id` removed from suggestion card via explicit `jobId`, SceneCut JSON root parsing fixed, faster-whisper now streams chunks like parakeet, 404 page for missing jobs.
- 2026-12-20: Verified with dev server via curl/Invoke-WebRequest (no browser automation): main pages/fragments/toggle endpoints render, range requests 206/416, missing job 404. `mvn test` passes (no tests), `mvn -q -DskipTests package` builds runner jar.
- 2026-12-20: Added LLM provider abstraction `LlmClient`/`LlmModelService`: `ovc.llm.provider=ollama` (default native API) or `bionic` (OpenAI-compatible: `GET {base}/models`, `POST {base}/chat/completions`, optional Bearer key, `response_format` json_schema with prompt-guided JSON fallback). Config keys: `ovc.bionic.url` (default `http://localhost:1234/v1`), optional `ovc.bionic.api-key`, `ovc.bionic.model`; UI provider dropdown + conditional fields on setup/settings; `POST /setup/test-models` lists models. Never log `ovc.bionic.api-key`.
- 2026-12-20: Provider-aware model defaults/suggestions: Ollama keeps `qwen2.5` / `gemma4:12b`; Bionic defaults `ovc.bionic.analysis-model=qwen2.5-7b-instruct`, `ovc.bionic.vision-model=qwen2.5-vl-7b-instruct` (optional `bionic.refinement-model`), with `BionicModelSuggestions` ordering fetched `/models` and UI suggestion optgroups/help. Setup/Settings expose separate analysis/refinement/vision pickers per provider; `ovc.bionic.model` kept as legacy fallback.
- 2026-12-30: Clipmint parity: plan in `docs/CLIPMINT-PLAN.md`, status in `docs/CLIPMINT-PARITY-STATUS.md`. Track W vendors Clipmint editor subset under `META-INF/resources/studio/` (excludes Whisper stack/PWA/cloud AI) with `ovc-bridge.js`; apps patch seam `window.OVCStudio` listed in `studio/NOTICE.md`. Track N: `RenderService`+`RenderCommandBuilder`+`AssSubtitleBuilder` (`service/studio/`), native studio at `/job/{id}/studio/native` (`js/studio-native.js`). **FFmpeg 9 removed `-filter_complex_script`; builder passes inline `-filter_complex`.** Native ASS uses system font names (Arial Black/Impact/Segoe UI/Comic Sans MS); `/studio/fonts` woff2 are browser preview only. Studio schema tables/cols are created by `DatabaseInitializer.ensureStudioSchema()`; existing DBs migrate automatically. AI endpoints are `/api/jobs/{id}/suggestions/{sid}/{coach,translate,restyle}`; reanalysis options live in `video_jobs.analysisOptionsJson`; LLM failure/empty falls back to `LocalClipScorer` so jobs still reach SUGGESTIONS_READY. yt-dlp is downloaded at runtime into `<storage>/tools/` (never bundled). `tests/studio-smoke.mjs` + `.github/workflows/studio-smoke.yml` are CI-only browser tests (do not run locally without permission). Test fixture from Clipmint is MIT-attributed in `THIRD_PARTY_NOTICES.md`.
- 2026-12-30: Studio hardening (committed 541bc19): continuous keyframed auto-reframe (`AutoReframe` + `RenderCommandBuilder.cropAxisExpr`), split-screen boxes via `/api/jobs/{id}/tracking` (`scripts/track_faces.py` returns samples/faces/webcamBox; cache `<storage>/<jobId>/tracking/tracking.json`), scheduled SFX (`SfxScheduler` pop/ding/whoosh/impact), B-roll full-screen/PiP with image Ken Burns (zoompan) and video gentle motion (scale+crop), timed via `setpts=PTS+start/TB`. Wrapped iframe mirrors host `data-theme`; mobile nav no longer overlaps (`flex:0 0 auto`); native Elements upload creates a B-roll overlay; initial TRANSCRIPTION_REVIEW page load shows proceed button/prompt without waiting for SSE. `tests/studio-smoke.mjs` passed locally on Chromium desktop + emulated iPhone 13 (owner-authorized); set `SMOKE_SCREENSHOT_DIR` to keep screenshots outside repo. At that point local machine lacked Python `cv2` so face/webcam detection fell back to center/default; synthetic cache directory verified continuous crop render. `mvn test` 43 tests pass.
- 2026-12-20: Audio event analysis: chose **AST** (`MIT/ast-finetuned-audioset-10-10-0.4593`, license BSD-3-Clause per Hugging Face model card) via `transformers` `AutoModelForAudioClassification` + `ASTFeatureExtractor`. Picked over PANNs CNN14 (needs vendored model code + separate checkpoint) and YAMNet (TensorFlow/ONNX runtime would add a new stack) because the repo already ships torch/transformers/soundfile/numpy, AST's feature extractor has a numpy fallback (no torchaudio needed here), and its 527 AudioSet classes cover Laughter/Clapping/Cheering/Applause/Screaming/Shouting/Singing/Music/Crowd. CLAP remains optional future work for semantic audio search. Script `scripts/analyze_audio.py` sliding windows (10s/5s hop), merges same-label windows by gap, filters by min duration/threshold; events persist as `AnalysisEvent` type `audio`; config `ovc.audio-events.{enabled,model,threshold,min-duration,merge-gap}` (disabled by default, graceful skip with warning when unavailable); AST events are passed into the LLM prompt and moment scoring (`audio_event` signal).
- 2026-12-30: Native parity follow-up (v1.5.0): installed `opencv-python-headless` 4.14 (pin `>=4.8,<5`; OpenCV 5.1 removed `cv2.CascadeClassifier`). `track_faces.py` verified on fixture + temp ffmpeg clips built from public-domain Wikimedia portraits (linear pan 16/16 samples, corner webcam detected, two-face split detected); webcam heuristic requires corner face ≥35% of all samples; AutoReframe uses script-smoothed positions directly (avoid double smoothing). Native ASS captions calibrated to libass metrics (style size divided by measured font ratio; Arial Narrow + widthScale 0.82 for Cinema) using per-token layered events; wrapped-vs-native comparison grids in temp `ovc-shots/compare-final/grid-*.png` and `compare-hook/compare2-*.png`. Remaining diffs: system-font substitution, monochrome emoji in libass, linear easing/blur shadows. Native Studio has Space/S/Ctrl+Z/Ctrl+Shift+Z, undo/redo buttons, fix-all caption replace, transcript search match count + clip creation, preview hook card/spacing; wrapped bridge maps normalized edit config. `mvn test` 47 tests, package, Playwright smoke desktop + iPhone 13 pass.
