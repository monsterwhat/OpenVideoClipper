# Clipmint parity status (v1.9.2 baseline, commit 5960cf9)

Legend: **Done** = implemented; **W** = wrapped Clipmint editor; **N** = native OVC; **Partial** = works with noted limits.

| Clipmint feature | Strategy | Status | Where |
|---|---|---|---|
| Upload/drag-drop local video | Have | Done | `/upload`, `/api/upload`, `/job/select-video` |
| Long/large videos (MKV/WebM/OBS/fragmented MP4) | N | Done (server FFmpeg/streaming; wrapped export uses server range playback + background blob) | `video` endpoint, `studio/ovc-bridge.js` |
| Paste YouTube/Twitch link (yt-dlp 720/1080/best, auto tools, 3-day cleanup) | N | Done | `YtDlpImportService`, `/api/import/link`, upload page UI |
| Subtitle import (SRT/VTT) | N | Done | `SubtitleParser`, `SubtitleImportService`, `/api/upload` `subtitles`, `/api/jobs/{id}/subtitles` |
| In-browser Whisper | Skip | Not bundled | OVC transcribes server-side |
| PWA / Electron / auto-update | Skip/Optional | Not built (intentional; server web app, no Chromium-only/PWA dependency — Firefox gets full edit/render flow via server FFmpeg) | server web app |
| AI virality rubric (hook/flow/value/trend, evidence, weaknesses, hook, caption, hashtags, keywords, emojis) | N | Done | `LLMHighlightService`, `ClipSuggestion.aiMeta` |
| Offline local fallback scorer | N | Done | `LocalClipScorer`, `VideoService` fallback, `MomentScoringService` `local_pick` |
| Re-analysis controls (length, count, genre, focus, avoid) | N | Done | `/job/{id}/re-analyze`, `/api/jobs/{id}/reanalyze`, suggestions UI + native Studio |
| Regenerate / new set; clips cleared on re-analysis | N | Done | `VideoService.reanalyzeVideo`, `/api/jobs/{id}/regenerate` |
| 9 animated caption templates | W + N | Done (wrapped Canvas; native ASS uses the same bundled OFL fonts via libass `fontsdir`, Canvas sizing/84% wrapping, easeOutBack multi-step `\t` pop/active chains, active/keyword colors, Highlighter boxes, Neon glow, Marker underline, Karaoke wipe, reveal/slide/fade, Pillow color-emoji PNG overlays + ASS fallback, hook card/CTA/progress) | `studio/app.js`, `AssSubtitleBuilder`, `NativeFonts`, `EmojiRenderService` |
| Native preview / shared style constants | N | Done (native preview loads bundled @font-face fonts and reads `captionTemplates` specs from `/api/jobs/{id}/studio` boot JSON; live word/keyword/emoji/hook/CTA/progress/box/glow/underline/tilt styling; 9:16 preview frame; preview follows cached tracking for tracked crop-center reframe and draws approximated split-screen composite from chosen/detected cam/game boxes, center fallback) | `studio-native.js`, `ovc.css`, `StudioService`, `/api/jobs/{id}/tracking?preview=1` |
| Caption styling (size/pos/colors/upper/box/stroke/shadow) | W + N | Done | editConfig `caption` |
| AI keyword highlights + emojis + auto-style map | N | Done | `ClipAutoStyle`, editConfig + ASS tags |
| Inline caption word editing / fix everywhere | W + N | Done (inline word edit in both; fix-all replace in wrapped and native Studio) | wrapped editor, native Studio word editor |
| Caption translation (10 languages + revert) | N | Done (native Studio captions tab) | `AiStudioService.translate`, `/translate` |
| SRT captions export | N (+W) | Done | native render `/api/renders/{id}/srt`; wrapped SRT button |
| Elements: titles/text/pills/lower thirds/badges/comment/subscribe/shapes | W + N | Done (drawtext/drawbox native; full canvas in wrapped) | `RenderCommandBuilder`, `studio/app.js` |
| B-roll images/videos, PiP, Ken Burns | W + N | Done (native: full-screen cutaway or PiP, image Ken Burns via zoompan, video gentle zoom/pan via scale+crop, timed to overlay start) | overlays UI + `RenderCommandBuilder` |
| Timeline: split, delete, drag trim, speed 0.5-3x, volume, undo/redo | W + N | Done (wrapped full drag/undo; native piece editor/split/speed/volume; native keyboard S impl via wrapped) | wrapped timeline, native layout tab, `RenderCommandBuilder` |
| Smart edits: pause/filler cuts, zoom styles | W + N | Partial (pause/filler removal native; zoom punch-ins native only via transition/zoom style) | `RenderService.buildEffectivePieces`, `zoomStyle` |
| Sound effects (subtle/punchy/off) | W + N | Done (wrapped full; native schedules pop/ding/whoosh/impact at hook, keyword hits, piece starts and beat points) | `SfxScheduler`, `SfxLibrary`, builder |
| Hook title + progress bar | W + N | Done | ASS hook style + drawbox progress |
| Look: 8 presets + bri/con/sat/vignette/grain/bars | W + N | Done | `StudioEditConfig.LOOK_PRESETS`, builder eq/colorbalance/vignette/noise/drawbox |
| Transitions at cuts (zoom/flash/whip/glitch/dip) | W + N | Done (xfade mapping native; full canvas in wrapped) | builder `XFADE` |
| Aspect 9:16 / 1:1 / 16:9 + auto-reframe face tracking | W + N | Done (MediaPipe wrapped; native continuous per-frame keyframed crop expressions from optional OpenCV 4.x tracking verified with real videos, center fallback; OpenCV 4.x prerequisite check + `ovc.face-tracking.enabled` Setup/Settings toggle; native preview follows cached tracking crop center) | `FaceTrackService`, `AutoReframe`, `track_faces.py`, `PrerequisiteService`, `studio-native.js` |
| Gaming split layout (manual boxes, ratio, top/bottom) | W + N | Done (native auto corner-webcam/two-speaker detection verified with real faces, manual normalized boxes + detect/apply UI, 50/50, 40/60, 30/70 presets, facecam top/bottom, gameplay up/down; full canvas drawing in wrapped) | `AutoReframe`, `/api/jobs/{id}/tracking`, native Layout tab |
| Brand kits (logo, pos/size/opacity, CTA, saved profiles) | N + W | Done | `BrandKit`, `/api/brand-kits`, native Brand/Audio tabs |
| Audio: voice enhance + music + auto-ducking | W + N | Done | highpass/acompressor/loudnorm + sidechaincompress |
| AI Coach (tips, 3 hooks, trim, platform copy) | N | Done | `AiStudioService.coach`, native Coach tab |
| "Why this score" panel | N | Done | Moments/settings metadata via aiMeta (`Moment Explorer` shows signals + excerpt; aiMeta persisted) |
| Transcript studio search → clip | W + N | Done (wrapped drawer; native transcript search match counter + create clip from matches + selection clip) | native Transcript tab + `POST /api/jobs/{id}/suggestions` |
| Cover image PNG | N (+W) | Done | native render `/api/renders/{id}/cover`; wrapped cover export |
| Export 1080p MP4/WebM, SRT, cover, batch | W + N | Done (browser WebCodecs in Chromium; wrapped Studio detects Firefox/missing WebCodecs and routes Export to server FFmpeg with progress + MP4/SRT/cover links and Native Studio shortcut; native FFmpeg render is browser-agnostic, with optional hardware H.264 encode/decode; quick clip export unchanged) | `RenderService`, `RenderCommandBuilder`, `HwAccelProvider`/`HwAccelService`, `ovc-bridge.js`, `app.js`, `studio-native.js` |
| Hardware-accelerated rendering (all vendors/platforms) | N | Done (HwAccelProvider enum NVENC/QSV/AMF/VIDEOTOOLBOX/VAAPI/NONE; platform order Windows nvenc→qsv→amf, macOS videotoolbox, Linux nvenc→qsv→vaapi→libx264; tiny test-encode probe cached; per-vendor quality args; VAAPI `format=nv12,hwupload` + `-vaapi_device`; optional hw decode retried in software; runtime fallback to next candidate then libx264 with warnings; `ovc.render.hw-accel`, Setup/Settings dropdown + probe summary, `GET /api/render/hw-accel`, encoder in render status/log; NVENC+CUDA verified on local Windows box, mocked unit tests cover all vendors; filters remain CPU, audio AAC) | `HwAccelProvider`, `HwAccelService`, `RenderService`, `RenderCommandBuilder`, `OvcConfig` |
| Keyboard shortcuts | W + N | Partial (wrapped full; native Space play/pause, S split at playhead, Ctrl+Z/Ctrl+Shift+Z undo/redo; remaining inspector shortcuts wrapped-only) | wrapped editor, native Studio |
| Persistent transcripts/edits | Have | Done | SQLite |
| Cloud AI providers (Groq/Gemini/Claude/etc.) | Skip | Not used | OVC local LLM via `LlmClient` (Ollama/Bionic) |
| Playwright smoke + CI | N | Done (verified locally in Chromium desktop + iPhone 13, Firefox desktop + Firefox iPhone 13 on 2026-12-30; CI matrix runs chromium-desktop, firefox-desktop, firefox-iphone13; local wrapped/native caption comparison frames in temp storage) | `tests/`, `.github/workflows/studio-smoke.yml` |
| Firefox-first browser support | N | Done (core pages, SSE transcription, pickup/review/suggestions/moments/timeline, wrapped boot/preview/export→server render, native edit/save/render/download verified in Firefox; no PWA/Electron/Chromium-only APIs; downloadable server MP4 ffprobe-validated) | `ovc-bridge.js`, `studio-native.js`, `tests/studio-smoke.mjs` |
| Optional dependency checks (OpenCV + Pillow) | N | Done (Setup lists prerequisites; Settings shows optional native feature checks; OpenCV 4.x pin + Pillow install hints; WARN logs when unavailable) | `PrerequisiteService`, setup/settings templates |
| UI motion polish | Optional | Not ported | out of parity scope |
