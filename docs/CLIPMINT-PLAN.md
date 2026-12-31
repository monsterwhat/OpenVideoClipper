# Clipmint Parity Plan for OpenVideoClipper

Owner-approved direction (2026-12-30): rebuild Clipmint's whole capability set inside OpenVideoClipper's own
stack (Java 25 / Quarkus 3.38 / Qute + HTMX + Bulma + our own vanilla JS / FFmpeg / Python / SQLite / local LLM
via LlmClient). Where re-implementing a UI part is not yet practical, we MAY **wrap** Clipmint's MIT-licensed
client UI (vendored under OVC's `/studio/`) bridged to OVC job data. Upstream `bennettc1213/clipmint-app` is
MIT (c) 2026 Bennett Church (BencStudio) — attribution required in `THIRD_PARTY_NOTICES.md`.

This file is the working plan. Copy it into the repo as `docs/CLIPMINT-PARITY-PLAN.md` (or root `CLIPMINT-PLAN.md`).

## 0. Upstream watch (keep checking their things)

Baseline verified 2026-12-30:
- Repo: `bennettc1213/clipmint-app`, MIT, default branch `main`
- Latest release/commit: **v1.9.2**, commit `5960cf903717b32a4771d1bc0f795efb155c4994` (2026-12-29T16:44:46Z), `pushed_at` 2026-12-29T16:44:46Z
- Open issues: #1 audio not catching; #4 support local/CLI AI providers (OVC already has this); #5 transcription freezes
- Open PRs: #2 ClipMint Studio companion (Antigravity/Colab T4 rendering); #3 paste-a-link via local companion server
- Stars/forks at check: 159 / 33

Watch procedure:
- Add `scripts/check-clipmint-upstream.ps1` (no browser, just GitHub REST via `Invoke-RestMethod`) that prints latest commit SHA,
  commits since baseline, latest release, open issues/PRs; optionally updates a baseline file `docs/clipmint-upstream.txt`.
- Re-run the watch **before every phase gate** and before claiming parity. Triage anything new into the parity matrix below.
- Reference copy of their source for study: `C:\Users\alvar\AppData\Local\Temp\opencode\clipmint-analysis\`
  (`web_app.js`, `web_index.html`, `web_ui.js`, `desktop_linkfetch.js`, `tests_web-smoke.mjs`, etc.). Never add that folder to the repo.

## 1. Strategy

Two tracks, one data model:

- **Track W — Wrap UI (fast parity).** Vendor Clipmint's client editor (MIT, attribution kept) under OVC static
  resources `/studio/` — only the editor runtime, NOT their Whisper stack. Bridge script boots it from OVC job data and
  saves edits/exports. Gives all visual editor features inside OVC quickly.
- **Track N — Native engine (our system).** Java/FFmpeg render engine, ASS captions, face-tracking reframe, overlays,
  looks, audio, timeline edits, AI parity via `LlmClient`, yt-dlp import, native Qute/HTMX Studio pages for common flows.

Both tracks read/write the same server-side edit config JSON so wrapped and native exports stay consistent.

## 2. Architecture

Server is the source of truth: jobs, transcript chunks/words, analysis, suggestions, edit configs, brand kits, assets, renders.

Studio API (all under OVC controller or a new resource):
- `GET  /job/{id}/studio` — OVC page hosting the wrapped Studio (or redirect to `/studio/index.html?job={id}`); link from job detail, suggestions, moments, timeline, results.
- `GET  /api/jobs/{id}/studio` — boot JSON: job meta (id, title, duration, width, height, fps), video URL (range streaming exists at `/job/{id}/video`), words `[{w,s,e}]`, segments `[{s,e,text}]`, suggestions with updatable fields + `aiMeta`, saved edit configs, brand kits, assets (music/broll/logo), SFX cues.
- `PUT  /api/jobs/{id}/suggestions/{sid}/edit` — save edit config JSON (aspect, layout, caption template/settings/keywords/emojis, look, overlays, pieces/timeline, audio, export settings).
- `POST /api/jobs/{id}/assets` — upload music / B-roll / logo; served via `GET /api/jobs/{id}/assets/{aid}`.
- `GET/POST/PUT/DELETE /api/brand-kits` — logo watermark, position, size, opacity, end-card CTA, unlimited saved kits.
- `POST /api/jobs/{id}/suggestions/{sid}/render` — native FFmpeg render (options: format mp4/webm, resolution, include SRT, cover); progress via existing SSE (`JobExecutionManager` analysis steps / job status) and `GET .../render/status`; download via `GET /api/clips/{cid}/download`.
- AI: `POST /api/jobs/{id}/reanalyze` (length range, count, genre, focus prompt, avoid ranges), `POST /api/jobs/{id}/suggestions/{sid}/coach`, `POST .../translate`, `POST .../restyle` (auto keywords/emojis), `GET /job/{id}/moments` filters unchanged.
- Inputs: `POST /api/import/link` (yt-dlp), `POST /api/import/subtitles` (SRT/VTT → transcript chunks).

Data model (Hibernate + `DatabaseInitializer` migrations):
- `ClipSuggestion`: add `editConfig` (TEXT JSON), `aiMeta` (TEXT JSON), `hookText`, `caption`, `hashtags`, `keywords`, `emojis`, `integrity` fields as JSON or columns (`virality`, `hookScore`, `flowScore`, `valueScore`, `trendScore`, `evidenceJson`, `weaknessesJson`).
- New `BrandKit` entity (name, logoSha/asset ref, position, sizePx/opacity, ctaText, createdAt).
- New `JobAsset` entity (jobId, kind: music|broll|logo|sfx, filename, mime, size, duration) stored under the project storage dir.
- Optional `RenderRecord`/fields on `Clip` (format, status, error, srtPath, coverPath).
- JobStatus/CHECK constraint changes need SQLite migration in `DatabaseInitializer`.

Native rendering services:
- `AssSubtitleBuilder` — words + template → ASS (9 templates ported as ASS styles/tags; fonts bundled OFL under `resources/fonts`).
- `RenderCommandBuilder` (pure, unit-testable) — produces the FFmpeg `filter_complex` for aspect/reframe, captions, looks, overlays, timeline edits, transitions, audio graph.
- `RenderService` — executes FFmpeg with `-progress`, tracks process via `JobExecutionManager`, writes outputs.
- `FaceTrackService` + `scripts/track_faces.py` (optional MediaPipe/OpenCV; graceful skip → center/motion fallback) producing cached per-time crop centers.
- `SfxLibrary` — tiny synthesized WAV assets (pop/ding/whoosh/impact) generated once (Python/FFmpeg) or built via `lavfi` sources.

## 3. Phases & exit criteria

| Phase | Work | Exit criteria |
|---|---|---|
| **P0** | LICENSE → MIT (c) 2026 monsterwhat; `THIRD_PARTY_NOTICES.md` (Clipmint MIT, OFL fonts, AST model, existing python deps); copy this plan into repo; upstream watch script. | `LICENSE` is MIT; notices exist; script prints baseline. |
| **P1** | Data model + Studio JSON API + brand kits + asset uploads + save edit config. | `mvn test` + package pass; curl: boot JSON for a test job returns words/segments/suggestions; edit save round-trips; migrations applied on existing DB. |
| **P2** | **Track W**: vendor Clipmint editor subset under `/studio/` (app.js, index.html, ui.js, packs.js, framereader.js, vendor/mp4-muxer.js, mp4box.min.js, face/*, face packs, fonts, icons; EXCLUDE worker.js, longaudio.js, web/models/*, whisper packs, transformers.min.js, ort/*); `ovc-bridge.js` boots from `/api/jobs/{id}/studio` (no upload, no Whisper), populates S state, opens results/editor; "Open Studio" buttons on job pages; attribution files (`studio/THIRD-PARTY-NOTICES.md`, Clipmint LICENSE). | Dev server serves `/studio/` 200; wrapped editor opens an OVC job's video + transcript + suggestions; editing + export work; no 404 static assets; curl checks. |
| **P3** | **Track N** render engine: ASS captions (9 templates + keyword/emoji styling), reframe (9:16/1:1/16:9; face/motion/center; split-screen; webcam+gameplay layout presets 50/50–70/30), looks + 8 presets + cinematic bars, overlays/B-roll/logo, audio enhance/music ducking, timeline pieces (split/trim/speed 0.5–3x/volume/undo), jump cuts (pause/filler), transitions, SFX, hook title, progress bar; exports MP4 (1080p H.264/AAC), WebM, SRT, cover PNG; SSE progress. | JUnit tests for ASS + command builder + scorer; curl-triggered render on fixture job produces playable MP4 + SRT + cover; graceful fallback when face tracking unavailable. |
| **P4** | AI parity: extraction prompt with virality rubric (virality 0–99 + hook/flow/value/trend + evidence + weaknesses + hook title + caption + hashtags + keywords + emojis, with calibration caps), tolerant parsing, persist `aiMeta`; local fallback scorer ported (HOOK_WORDS, pacing, filler, numbers, questions, avoid-list); auto-style keywords/emojis; AI coach (tips, 3 hooks, trim suggestion, platform copy TikTok/Reels/Shorts/LinkedIn/X); caption translation (10 langs, per-word map, revert); re-analyze controls (length, count, genre, focus, avoid); regenerate/start-over clears stale clips; Moment Explorer/suggestions show score ring, sub-scores, evidence, hook, copy buttons. | Works against Ollama and mock Bionic; tests for parsing/scorer; UI renders. |
| **P5** | Inputs: yt-dlp link import service (download yt-dlp per OS/arch into storage tools dir, throttle updates, cleanup >3 days, 720p/1080p/best, progress); SRT/VTT subtitle import → transcript chunks → normal analysis; long/large-file robustness (MKV/WebM/OBS/fragmented MP4) checks; "new video clears old clips". | curl flow: link import creates job; subtitle import creates chunks; no leftover clip leakage on regeneration. |
| **P6** | Native OVC Studio UI (Qute/HTMX/Bulma): everyday editor — captions edit/translate/template picker, reframe/layout presets, look, trim, brand kit, coach, export buttons; keyboard shortcuts (S split, Space play); keep wrapped Studio as "Advanced Studio" until native parity; transcript studio search → create clip; transcript drawer. | Pages render; edits save; export works through native renderer; UI consistent with OVC styling + dark mode. |
| **P7** | QA/CI/docs: JUnit tests for pure logic; Playwright smoke script + fixture under `tests/` and CI workflow (do NOT run browser here); CI/release workflow updates; README features/setup; PLAN.md checkboxes; AGENTS.md Notes; final parity sign-off against matrix + re-run upstream watch. | `mvn test` + package pass; CI yaml valid; docs updated; matrix shows coverage. |

## 4. Parity matrix (Clipmint v1.9.2 → OVC)

Legend: **Have** = already in OVC; **W** = wrapped Clipmint UI; **N** = native rebuild; **Skip** = intentionally not porting; **Optional**.

| Clipmint feature | Strategy | Phase | Notes |
|---|---|---|---|
| Upload/drag-drop local video | Have | — | OVC upload page + local path select/relocate |
| Long/large videos: MKV, WebM, OBS, fragmented MP4 | N | P5 | OVC server FFmpeg handles; add robustness checks |
| Paste YouTube/Twitch link (yt-dlp; 720/1080/best; auto-fetch tools; 3-day cleanup) | N | P5 | Port `desktop_linkfetch.js` behaviour to Java service |
| Subtitle import (SRT/VTT) | N | P5 | Parse to chunks, skip transcription |
| In-browser Whisper tiny/base/small, language models, transcript cache | Skip | — | OVC uses Parakeet/Faster-Whisper large-v3 server-side |
| PWA / Electron desktop / installers / auto-update | Optional | — | Later; OVC is a server app (maybe Docker/launcher) |
| AI clip picking with hook/flow/value/trend virality rubric, evidence, weaknesses, titles, captions, hashtags, keywords, emojis | N | P4 | Prompt adapted from Clipmint, called through `LlmClient` |
| Offline local fallback scorer (hook words, pacing, filler, trend) | N | P4 | Port to Java, feed `MomentScoringService` |
| Re-analysis controls: length, count, genre, focus prompt, avoid shown moments | N | P4 | Extend existing re-analyze UI |
| Regenerate clips / Start over; new video clears old clips | N | P4/P5 | Server-side cleanup |
| Results grid: virality ring, factor bars, why, sort | Have/N | P4 | Moment Explorer + suggestion cards show aiMeta |
| 9 animated caption templates (Hustle, Bounce, Highlighter, Neon, Deep Dive, Karaoke, Cinema, Marker, Clean) | W + N | P2/P3 | ASS approximation in native renderer; canvas preview in wrapped editor |
| Caption styling: size, position, colors, uppercase, pill/box, stroke/shadow/glow | W + N | P2/P3 | Both engines read same edit config |
| AI keyword highlights + emojis + auto-style fallback map | N | P4 | Port `EMOJI` / `HOOK_WORDS` maps (credit) |
| Edit caption words inline, fix word everywhere, saved | W + N | P2/P6 | Server-side transcript correction endpoint |
| Caption translation to 10 languages (revert to original) | N | P4 | LLM + per-word mapping |
| SRT captions export | N (+W) | P3 | Native sidecar or muxed |
| Elements: titles, text, label pills, highlighter, lower thirds, number badges, part labels, arrows, circles, underlines, boxes, comment replies, subscribe/follow buttons, emoji stickers; drag on preview + timing | W + N | P3/P6 | Native via ASS `\pos`/`\fscx`/`\t`/vector drawings + drawtext/drawbox/overlay |
| B-roll: user images/videos, full-screen or PiP, Ken Burns slow zoom | W + N | P3/P6 | FFmpeg overlay/zoompan |
| Timeline editor: split (S), delete, drag trim, speed 0.5–3x, volume, undo/redo, playback skipping cuts | W + N | P3/P6 | Native trim/atrim/setpts/concat; editor UI wrapped first |
| Smart edits: pause removal jump cuts, punch-in zooms, smart/punch/off | W + N | P3/P6 | Uses word gaps + keywords for zoom beats |
| Sound effects (subtle/punchy/off patterns) | W + N | P3 | Synthesized WAVs; no copyrighted files |
| Hook title first 3 seconds + progress bar | W + N | P3 | ASS/drawtext/drawbox |
| Look: 8 color presets, brightness, contrast, saturation, vignette, grain, cinematic bars | W + N | P3 | eq/colorbalance/vignette/noise/drawbox |
| Transitions at cuts: zoom punch, flash, whip, glitch, dip to black | W + N | P3 | xfade / frame-blend tricks |
| Aspect 9:16 / 1:1 / 16:9 + auto-reframe face tracking (speaker tracked, 2-speaker split) | W + N | P3 | MediaPipe in wrapped editor; Python MediaPipe/OpenCV optional natively; fallback motion/center |
| Gaming layout: auto webcam detect, manual facecam + gameplay boxes, 50/50–70/30 split, facecam top/bottom, gameplay up/down (v1.9.2) | W + N | P3/P6 | Wrapped editor: full; native: box layout via overlay/crop |
| Brand kits: logo watermark (pos/size/opacity), end-card CTA, unlimited saved profiles | N + W | P1/P3 | BrandKit entity + asset uploads |
| Audio: voice enhance; background music with auto-ducking + volume | W + N | P3 | highpass/acompressor/loudnorm; sidechaincompress |
| AI Coach: tips, 3 hook-title variants (apply), suggested trim (apply), post copy for TikTok, Instagram Reels, YouTube Shorts, LinkedIn, X | N | P4 | Prompt via LlmClient; copy buttons |
| "Why this score" panel (evidence, weaknesses, live score update) | N | P4 | Moment Explorer / Studio |
| Transcript studio: search all transcript, highlight passage → create clip; transcript drawer | W + N | P2/P6 | Wrapped Studio has it; native search + range create |
| Cover image (PNG) export | N (+W) | P3 | FFmpeg single-frame render |
| Export 1080p MP4 H.264/AAC (WebCodecs browser), WebM fallback, export all clips, auto-save, batch progress | W + N | P2/P3 | Browser WebCodecs in wrapped Studio; native FFmpeg render with SSE progress |
| Keyboard shortcuts (Space, S split, undo/redo, etc.) | W + N | P2/P6 | |
| "Nothing expires": persistent transcripts/edits | Have | — | SQLite persistence |
| AI cloud providers (Groq/Gemini/Claude/OpenAI/OpenRouter) | Skip/Optional | — | OVC local Ollama/Bionic only (Clipmint issue #4 asks for this) |
| Playwright smoke tests + fixture; cross-platform release CI | N | P7 | CI workflow; local browser runs require explicit owner permission |
| UI motion polish (cursor ring, magnetic buttons, spotlight) | Optional | — | Nice-to-have, not parity blocker |

## 5. Risks & guardrails

- **Attribution/licensing:** Clipmint MIT notice + font OFL notices must ship wherever their assets/prompts are used. Do not bundle their Whisper models/ORT wasm.
- **Wrap boundary:** wrapped UI must boot from OVC data only; no Clipmint upload/transcribe flow exposed; disabling JS fallback note.
- **FFmpeg feature differences** across OS: detect libass/drawtext availability; fallback or warn.
- **Large files:** avoid loading whole video into JVM heap; stream/range; wrapped editor fetches blob only when needed.
- **Qute** parses `{...}` in inline JS — escape with `\{`.
- **SQLite CHECK constraint** on `VideoJob.status` — any new status needs migration.
- **Global rules:** browser automation only when the owner explicitly authorizes it in the current task; proper logging (LogUtil) with no empty catches; no secrets in logs (Bionic API key); no commits/pushes unless asked.

## 6. Upstream watch log

| Date | Upstream SHA | Version | New since last check | Action |
|---|---|---|---|---|
| 2026-12-30 | 5960cf9 | v1.9.2 | baseline (issues #1,#4,#5; PRs #2,#3) | parity matrix created |
| 2026-12-30 | 5960cf9 | v1.9.2 | none (re-checked at end of implementation) | no changes; parity status in `docs/CLIPMINT-PARITY-STATUS.md` |
| 2026-12-30 | 5960cf9 | v1.9.2 | none (re-checked after studio hardening) | no changes; issues #1/#4/#5 and PRs #2/#3 still open |
| 2026-12-30 | 5960cf9 | v1.9.2 | none (re-checked after OpenCV/caption/native parity follow-up) | no changes; issues #1/#4/#5 and PRs #2/#3 still open |
| 2026-12-30 | 5960cf9 | v1.9.2 | none (re-checked after bundled fonts/emoji/preview parity v1.6.0) | no changes; issues #1/#4/#5 and PRs #2/#3 still open |
| 2026-12-30 | 5960cf9 | v1.9.2 | none (re-checked after Firefox-first v1.7.0) | no changes; issues #1/#4/#5 and PRs #2/#3 still open |
| 2026-12-30 | 5960cf9 | v1.9.2 | none (re-checked after hardware-accelerated render v1.8.0) | no changes; issues #1/#4/#5 and PRs #2/#3 still open |

## 7. Implementation notes (executed 2026-12-30)

- **P0–P2 delivered**: MIT LICENSE, THIRD_PARTY_NOTICES, upstream watch script + baseline, Studio schema (brand_kits, job_assets, render_records, clip_suggestions.editConfig/aiMeta, video_jobs.analysisOptionsJson/mediaInfoJson), Studio API, and Track W vendored Clipmint editor under `/studio/` with `ovc-bridge.js` (boot JSON -> S.file/S.url/S.words/S.segments/S.clips, autosave PUT, wrapped export). Excluded Clipmint's Whisper stack, PWA, and cloud AI; `studio/NOTICE.md` lists every patch.
- **P3 native engine**: `AssSubtitleBuilder` generates ASS for all 9 templates (system font mapping: Arial Black/Impact/Segoe UI/Comic Sans MS; OFL woff2 fonts remain for browser preview only) + SRT; `RenderCommandBuilder` produces FFmpeg args with inline `-filter_complex` (FFmpeg 9 removed `-filter_complex_script`) covering pieces/xfade, aspect+crop/zoom/split vstack, looks, drawtext/drawbox overlays, logo, progress bar, highpass/acompressor/loudnorm, sidechaincompress ducking, synthesized SFX; `RenderService` writes captions/filter files, runs FFmpeg async, exposes status/download/srt/cover; optional OpenCV `track_faces.py` falls back to center crop. Deviations: native auto-reframe uses per-clip average tracked center (not continuous pan); SFX native is hook pop only; B-roll Ken Burns not automated.
- **P4 AI**: extraction prompt carries Clipmint's virality rubric (adapted to sentence indices), parsed tolerantly into `meta` and persisted in `aiMeta`; offline fallback scorer and auto-style ported in Java; `local_pick` added to MomentScoringService; `/api/jobs/{id}/suggestions/{sid}/{coach,translate,restyle}` endpoints; re-analysis options stored on VideoJob (`analysisOptionsJson`) and passed to LLM/local scorer; LLM failure/empty falls back to local scorer and job still reaches SUGGESTIONS_READY.
- **P5 inputs**: `YtDlpImportService` downloads yt-dlp per OS/arch into `<storage>/tools`, daily update throttle, 3-day downloads cleanup, progress polling via `/api/import/link/{id}`; subtitle import via upload `subtitles` field or `POST /api/jobs/{id}/subtitles`, `continueProcessingImpl` now skips audio/transcription when a transcript is already present.
- **P6 native studio**: `/job/{id}/studio/native` (`templates/studioNative.html` shell + `js/studio-native.js` + `ovc.css` section) with preview caption/hook/CTA/logo/overlay renderer and all editor tabs described in §3 P6.
- **P7 tests/CI/docs**: 32 JUnit tests under `src/test/java`; `tests/fixture.mp4` (from Clipmint, attributed) + `tests/fixture.srt`; `tests/studio-smoke.mjs` (adapted from Clipmint web-smoke) + `.github/workflows/studio-smoke.yml` (CI workflow; later verified locally under owner authorization); `ci.yml` now runs tests; parity status in `docs/CLIPMINT-PARITY-STATUS.md`.
- **Verification performed locally**: `mvn test` (32 tests), `mvn -q -DskipTests package`, curl/Invoke-WebRequest smoke against dev server: wrapped static assets 200, boot JSON, edit config round-trip, manual suggestion creation, asset upload/serve/delete, brand kit CRUD, subtitle upload -> TRANSCRIPTION_REVIEW -> finalize -> local-scorer suggestions with aiMeta, reanalyze with avoid ranges, native render MP4 (h264/aac 720x1280 12s) + WebM (vp9/opus) + SRT + cover. Initial P7 pass did not run browser automation.
- **Post-P7 hardening (2026-12-30, browser verification owner-authorized)**:
  - Continuous auto-reframe (`AutoReframe`) turns `track_faces.py` samples into output-timeline crop keyframes rendered as an FFmpeg piecewise-linear crop expression; empty/zero-confidence tracking still falls back to center crop.
  - Split-screen parity: `scripts/track_faces.py` reports per-face boxes + corner-webcam heuristic; `FaceTrackService.TrackResult` exposes samples/webcamBox; `GET /api/jobs/{id}/tracking` returns compact samples and suggested split boxes (manual > webcam > two-speaker k-means > default). Native Layout tab has 50/50, 40/60, 30/70 presets, facecam top/bottom, normalized manual cam/game boxes and detect/apply/auto buttons.
  - `SfxScheduler` schedules synthesized `pop`/`ding`/`whoosh`/`impact` cues from hook, keyword hits, piece starts and beat points with subtle/punchy/off volume and spacing; `RenderCommandBuilder` mixes all cues under voice (`adelay` + `amix`).
  - B-roll: images use zoompan Ken Burns (2x oversized source, slow zoom to 1.16) and videos use 1.08x scale + sinusoidal crop motion; full-screen cutaway or PiP sizing/aspect from image dimensions; overlay inputs are shifted with `setpts=PTS+start/TB` so video starts at its first frame when enabled. Native Elements tab exposes full-screen/Ken Burns toggles, `broll`/`broll full-screen` add buttons, and upload creates an overlay when no placeholder exists.
  - Native Studio polish: initial `TRANSCRIPTION_REVIEW` page load now shows the proceed button/prompt/tooltip without waiting for an SSE state event; wrapped Studio iframe mirrors OVC `data-theme` (MutationObserver on host) and its mobile nav buttons no longer overlap (`flex:0 0 auto`).
  - Tests/verification: 43 JUnit tests pass (`AutoReframeTest`, `SfxSchedulerTest`, expanded `RenderCommandBuilderTest`/`StudioEditConfigTest`); `mvn test` + package pass. `tests/studio-smoke.mjs` passed in Chromium desktop and emulated iPhone 13 (upload + SRT -> review -> suggestions -> wrapped clips -> native render + downloads). Dark-mode and mobile screenshots inspected; API render with synthetic tracking cache verified continuous crop filter execution, and split + full-screen image B-roll + PiP video B-roll + punchy SFX rendered successfully (frames inspected). Local machine lacks `cv2` (OpenCV) so real face/webcam detection falls back to center/default; the graceful fallback was exercised.
- **Native parity follow-up (2026-12-30, v1.5.0)**:
  - **Real OpenCV verification**: installed `opencv-python-headless==4.14.0.94` (`python -m pip install "opencv-python-headless>=4.8,<5"`; OpenCV 5.1 removed `cv2.CascadeClassifier`, noted in `scripts/requirements.txt` and README). `scripts/track_faces.py` tested on `tests/fixture.mp4` and on temp ffmpeg-built clips from public-domain Wikimedia Commons portraits (not committed; Obama official portrait by Pete Souza/White House, public domain; Kamala Harris vice-presidential portrait by Lawrence Jackson, public domain). Results: linear pan clip tracked 16/16 samples (x 0.15→0.80, webcamBox null); corner-webcam clip reported `webcamBox` (0.676,0,0.324,0.646) and `splitBoxes=webcam-detect`; two-face split clip detected two faces per sample and `splitBoxes=two-speaker` (webcamBox null); fixture tracked 22/40 detected frames with webcamBox null (fixed corner heuristic to require ≥35% of all samples, avoiding the earlier false corner detection). End-to-end job tracking API → native render produced continuous crop keyframes; extracted frames at 0/2/4/6/7.5s confirmed the face stayed framed through a linear pan. Fallback verified: `python -S scripts/track_faces.py` returns error JSON/exit 1; `FaceTrackService` logs warning and `AutoReframe`/`RenderService` use static center/full defaults. AutoReframe consumes script-smoothed samples directly (removed double smoothing) and only treats split boxes as two-speaker when faces co-occur across samples.
  - **Native caption fidelity**: `AssSubtitleBuilder` rewritten against `studio/app.js` TEMPLATES: width-based Canvas font sizing and 84% safe-width wrapping (`WrapStyle: 2`, margins, shrink-if-needed), per-group/per-word layered ASS events, active-word scale/color, keyword alternation, Highlighter active-word tilted rounded vector boxes, Neon blurred glow layer, Marker keyword wavy vector underline, Deep Dive unspoken dim + slide, Bounce tilt/kwScale, Clean rounded pill, Cinema per-word reveal + spacing + condensed width, Karaoke \kf wipe timed across words/gaps, emoji above-line pop-in, white rounded hook card + accent bar, CTA rounded pill/slide, and progress track/fill. Calibrated libass rendering ratios vs Java AWT metrics (Arial Black .68, Impact .82, Segoe UI .75, Arial .88, Arial Narrow .87, Comic Sans MS .71) so style font sizes/layout no longer leave word gaps; mapped Cinema to Arial Narrow with `widthScale=0.82`.
  - **Comparison outcome**: wrapped Canvas frames vs native frames were captured from the same edit config at t=1.5s and 2.95s for all 9 templates plus hook/CTA/progress at 1.0s and 6.8s (temp `ovc-shots/compare-final/compare-<tpl>-<t>.png`, grids `grid-1.5.png`/`grid-2.95.png`, plus `compare-hook/compare2-1.png`/`compare2-6.8.png`). All templates now match line breaks, relative sizing, colors, active/keyword state, emoji placement, hook card and CTA pill closely. Remaining differences documented: system-font substitutions (Montserrat/Luckiest Guy/Poppins/Bebas/Figtree/Permanent Marker vs Arial Black/Impact/Segoe UI/Arial Narrow/Comic Sans), libass renders Segoe UI Emoji as monochrome outline glyphs instead of Canvas color emoji, ASS `\t` easing is linear vs Canvas easeOutBack, Canvas blurred shadows are approximated by ASS shadow/glow, and sub-pixel tilt/rounded-box differences.
  - **Native Studio polish**: keyboard shortcuts (Space play/pause, S split at playhead, Ctrl+Z undo, Ctrl+Shift+Z/Ctrl+Y redo), toolbar Undo/Redo buttons, caption fix-all find/replace across clip words, transcript search match counter + create clip from matches, preview caption spacing/hook card/active states improved, and wrapped `ovc-bridge.js` now maps normalized edit config caption keywords/emojis, hook/progress/cutPauses/filler/sfx/zoom, CTA, cam boxes and trim.
  - **Verification**: 47 JUnit tests pass, package pass, Playwright smoke passes desktop + iPhone 13, full comparison script exercised all 9 templates, upstream check still v1.9.2/5960cf9.
- **Native parity follow-up v1.6.0 (2026-12-30)**:
  - **Bundled OFL fonts for native render**: added Figtree 700 to the vendored wrapped font set (`studio/fonts/figtree-latin-700-normal.woff2` + `@font-face`) and committed normalized TTF extracts of all bundled fonts under `src/main/resources/fonts/` (same Fontsource/OFL outlines). `NativeFonts` extracts them into each render's `fonts/` dir; `RenderCommandBuilder` passes `ass=captions.ass:fontsdir='fonts'` and `drawtext=fontfile='fonts/<family>.ttf'` (title/number → Archivo Black, marker → Permanent Marker, other → Poppins Bold). `AssSubtitleBuilder` now uses real families (Montserrat Black/ExtraBold, Luckiest Guy, Archivo Black, Poppins Bold/ExtraBold, Bebas Neue, Permanent Marker, Figtree) with Java AWT metrics loaded from the same bundled TTFs; removed system-font/horizontal-scale hacks. Libass on Windows DirectWrite renders each TTF at a family-specific scale (measured WELCOME/cap bounds vs font design metrics: Anton .577, Archivo .743, Bangers .568, Bebas .775, Figtree .837, Luckiest Guy .815, Montserrat Black .641, Montserrat ExtraBold .643, Permanent Marker .706, Poppins Bold .570, Poppins ExtraBold .567); `assFontSize(canvasSize, family)` divides by that scale. Weight 700/800/900 files are exposed as unique family names/styles with style Bold=0 to avoid synthetic bolding/variant ambiguity.
  - **Color emoji + easing**: `scripts/render_emoji.py` (optional Pillow, OS color emoji font, `OVC_EMOJI_FONT` override) renders per-emoji RGBA PNGs; `EmojiRenderService` runs it before FFmpeg and `RenderCommandBuilder` adds `-loop 1` PNG inputs with `format=rgba` + `overlay=...:enable='between(t,start,end)':eof_action=pass`; when Pillow/font is unavailable or any PNG fails, `RenderService` rebuilds ASS with emoji glyph fallback (`Dialogue: 3`). `AssSubtitleBuilder.Result` now exposes `emojiCues` and `Options.emojiAsOverlay` suppresses ASS emoji. Multi-`\t` keyframe chains (`scaleChainTags`, 5 samples of easeOutBack at 0/.2/.4/.6/.8/1) now drive group entry pop, active-word pop, Cinema reveal, hook pop, and ASS emoji fallback; verified libass honors sequential `\t` transforms and overshoot.
  - **Native preview parity**: `/api/jobs/{id}/studio` now includes `captionTemplates` (shared specs from `AssSubtitleBuilder.templateSpecs`: per, upper/lower, font/preview family/weight, scale, stroke, shadow, entry, activeScale, kwScale, spacing, lineHeight, box/glow/wipe/underline/pill/reveal/dim/activeColor/altKw/tilt, hi/hi2). `studio-native.js` consumes those specs instead of duplicating templates; `ovc.css` declares `@font-face` for bundled fonts and the preview uses a true 9:16 frame with object-fit cover/fit, computed font px from preview width, per-word active/keyword colors/scales, active Highlighter box, Neon glow, Marker underline, pill, emoji element, hook white card + accent, CTA pill slide, progress height, and bundled font overlays.
  - **Prereq + toggle**: `PrerequisiteService.checkFaceTracking()` verifies `import cv2; cv2.CascadeClassifier` (OpenCV 4.x; reports cv2 version, hint `pip install "opencv-python-headless>=4.8,<5"`) and is listed on Setup/Settings; setup/settings expose a Face Tracking checkbox persisted as `ovc.face-tracking.enabled` (default true); `RenderService` skips tracking when disabled. Existing empty prerequisite catches now log warnings.
  - **Verification**: 52 JUnit tests (fonts, shared specs, ease chain, emoji overlay cues/filter, tracking/bin tests) pass; package (`target/ovc-1.6.0-runner.jar`) passes; Playwright smoke desktop + iPhone 13 pass with screenshots in temp; 9-template wrapped-vs-native comparison grids at `ovc-shots/v16-compare2/grid-1.5.png`, `grid-2.95.png` plus hook/CTA/progress `ovc-shots/v16-hook/compare-1.png`, `compare-6.8.png` (all temp, not committed); native preview screenshots inspected; setup/settings/face-tracking check rendered and curl-verified.
  - **Remaining differences**: libass vs browser font metrics are calibrated on Windows DirectWrite (Linux fontconfig/CI may shift sizing slightly); Canvas blurred shadow/easing nuances approximated; color emoji PNG is static (no sine wiggle/pop animation) while ASS fallback is monochrome; overlay drawing and native preview split-layout video crop remain simplified relative to final renderer.
- **Firefox-first / server-side rendering v1.7.0 (2026-12-30)**:
  - **Wrapped Studio fallback**: `ovc-bridge.js` detects Firefox or missing `VideoEncoder`/`AudioEncoder`/mp4 muxer, shows a server-side export notice and routes `exportClip()` to `POST /api/jobs/{id}/suggestions/{sid}/render` with progress polling, Download MP4/SRT/Cover links and an Open Native Studio shortcut. `app.js` disables the WebCodecs path in Firefox (mp4-muxer produced non-monotonic DTS errors) and falls back to the server renderer when `MediaRecorder`/`captureStream` is missing; server render results render download links in the batch list.
  - **Native preview tracking**: `/api/jobs/{id}/tracking?preview=1` returns cached tracking only (no Python run; `FaceTrackService.cached`), and `studio-native.js` interpolates tracked centers over the source timeline to drive live crop-center preview (`object-position` mirrors FFmpeg crop fractions), draws an approximate split-screen canvas from chosen/detected cam/game boxes (with play/pause overlay), and falls back to center crop/default boxes.
  - **Prerequisites**: `PrerequisiteService.checkPillow()` added (`pillow>=10` hint, logged warnings) and shown with OpenCV face tracking under Optional Native Features on Settings and Setup.
  - **Tests/CI/docs**: `tests/studio-smoke.mjs` documents Firefox usage and CI matrix runs Chromium desktop, Firefox desktop and Firefox iPhone 13; README documents Firefox-first/server-side/no-PWA packaging and parity status compares Clipmint WebCodecs/PWA vs OVC server FFmpeg.
  - **Verified**: local Firefox QA across core pages and SSE/upload/suggestions, wrapped Studio boot/preview/export→server render (MP4 ffprobe h264/aac 1080x1920), native Studio edit/save/render/download; Playwright smoke passes Chromium desktop + Firefox desktop + Firefox iPhone 13; `mvn test` and package pass.
- **Hardware-accelerated FFmpeg rendering v1.8.0 (2026-12-30)**:
  - **Provider abstraction**: `HwAccelProvider` enum (`NVENC`, `QSV`, `AMF`, `VIDEOTOOLBOX`, `VAAPI`, `NONE`) with pure platform candidate order (Windows NVENC→QSV→AMF, macOS VideoToolbox, Linux NVENC→QSV→VAAPI, then libx264), selection with mocked-probe support, runtime attempt expansion, per-vendor encoder args (NVENC `p5 -tune hq -rc vbr -cq 20`, QSV `-global_quality 20`, AMF `-rc cqp -qp_i 20 -qp_p 22 -qp_b 24`, VideoToolbox `-profile:v high -q:v 65`, VAAPI `-qp 20` with `format=nv12,hwupload`, libx264 `veryfast -crf 20`), optional hardware decode args (`cuda`, `qsv`, `d3d11va`, `videotoolbox`), and tiny 4-frame probe command.
  - **Detection/probing**: `HwAccelService` caches `ffmpeg -encoders` listing and per-provider test-encode probes (20s timeout, logged results/warnings). Choosing an unavailable/invalid provider logs a warning and falls back to auto-selected working candidates. `GET /api/render/hw-accel[?mode=...]` exposes configured/requested/OS/listed/working/chain/active/notes; `GET /setup/check/hw-accel` and Setup/Settings UI show probe status and active encoder.
  - **Render integration**: `RenderCommandBuilder` applies `-vaapi_device` + `format=nv12,hwupload` for VAAPI, optional `-hwaccel <vendor>` before the main input, per-vendor encoder args for MP4 (audio stays AAC; WebM stays software VP9). `RenderService` tries attempts in order (hardware decode then software decode per provider, next candidate, libx264), logs warnings on failure, records final encoder in status JSON (`encoder`) and logs; stage text shows `Rendering video · h264_nvenc + hardware decode`. `ovc.render.hw-accel` persisted in `OvcConfig`/`SettingsService`/`SetupService` with Setup/Settings dropdown; application default `auto`.
  - **Tests/verification**: 17 new unit tests in `HwAccelProviderTest` cover platform order, auto/explicit selection, mocked probe fallbacks, invalid/none modes, encoder/decode args for every vendor, attempt expansion, probe commands and builder integration (nvenc/qsv/videotoolbox/vaapi/webm); total 69 JUnit tests pass. Local Windows 11 box: `ffmpeg -encoders` lists nvenc/qsv/amf/vaapi; probes confirm NVENC works and QSV/AMF fail (logged); auto selects NVENC and a real native render used `h264_nvenc + hardware decode` (ffprobe h264/aac 1080x1920 30fps, status `encoder=h264_nvenc+hwdecode`); selecting qsv/amf/vaapi via status API falls back to NVENC with warnings; software libx264 path verified when forcing `ovc.render.hw-accel=none`; Playwright smoke passes with hardware path.
  - **Docs**: README platform table/config/API details, parity status row, PLAN entry; audio AAC unchanged and CPU filters (libass/drawtext/xfade/overlay/B-roll) noted throughout.
