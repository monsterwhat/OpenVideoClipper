# Vendored Clipmint editor subset (OVC `/studio/`)

This folder contains a minimal subset of the Clipmint web client (v1.9.2, commit
`5960cf903717b32a4771d1bc0f795efb155c4994`) vendored under the MIT license.
Clipmint is Copyright (c) 2026 Bennett Church (BencStudio) — see `LICENSE-CLIPMINT.txt`.

Source: https://github.com/bennettc1213/clipmint-app

## What is included

- `index.html`, `app.js`, `ui.js`, `packs.js`, `framereader.js` (editor only)
- `vendor/mp4-muxer.js`, `vendor/mp4box.min.js` (browser MP4 export)
- `face/face_detection*` and `packs/face_*` + `packs/manifest.json` (MediaPipe face tracking in editor)
- `fonts/*.woff2` (SIL OFL 1.1 caption fonts, from Fontsource; Figtree 700 added for the Clean template)
- `icons/*` (favicon/PWA icons)

## What is intentionally NOT included

- `worker.js`, `longaudio.js`, `pwa.js`, `web/models/*`, Whisper packs, `vendor/transformers.min.js`,
  `vendor/ort/*` — OVC transcribes server-side (Parakeet/Faster-Whisper).
- Clipmint's cloud AI provider integration — OVC uses local LLMs via its own `LlmClient`.

## OVC modifications (Track W bridge)

1. `index.html`:
   - Removed external Google Fonts `<link>` tags, `manifest.webmanifest` link, `longaudio.js`,
     `pwa.js`, and Clipmint's host `claude` integration module script.
   - Added `<script src="ovc-bridge.js"></script>` after `ui.js`.
   - Added the Fontsource Figtree 700 `@font-face` (matching the Clean template).
   - `.mainnav button` now has `flex: 0 0 auto` so narrow/mobile widths scroll the
     nav instead of compressing buttons and overlapping their labels.
2. `app.js`:
   - Appended an exposure seam at the end of the IIFE block:
     `window.OVCStudio = { S, finishClip, showResults, renderGrid, drawThumb, scoreClip, renderScore,
     updateCard, autoStyle, startOver, refresh, loadMedia, trackClip, getFD, openTranscript,
     closeTranscript, renderLookPanel, renderTL, renderOvPanel, ensureSegs, get openEditor(),
     get sampleFn(), setSampleFn(fn) };`
   - No behavioural changes to the editor itself, except a small OVC export hook: `exportClip()` asks
     `window.OVCBridge.serverRenderPreferred()` first (Firefox / missing WebCodecs route to server FFmpeg),
     `hqSupported()` disables the WebCodecs MP4 path in Firefox (mp4-muxer DTS errors), and `exportRealtime()`
     falls back to the server renderer when MediaRecorder/captureStream is missing; batch rows show server
     download links when present.
3. `ovc-bridge.js` (new, OVC-authored): boots the editor from `GET /api/jobs/{id}/studio`
   (video URL, words/segments, suggestions + `aiMeta` + saved `editConfig`), hides Clipmint's
   upload/cloud-AI shell, restores saved edit configs, opens `?clip=<suggestionId>` in the editor
   when requested, autosaves edits back via `PUT /api/jobs/{id}/suggestions/{sid}/edit`,
   mirrors OVC's `data-theme` light/dark setting into the iframe, and maps the shared
   normalized edit-config caption/hook/CTA/cam fields produced by the native Studio.
4. `packs/manifest.json`: filtered to face-tracking entries only (Whisper packs removed).
5. `packs.js`: unchanged (used for face pack reconstruction).

All derived files remain under Clipmint's MIT license; OVC's bridge and server integration are
under OVC's MIT license (see repository root `LICENSE` and `THIRD_PARTY_NOTICES.md`).
