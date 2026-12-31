# Third-party notices

OpenVideoClipper (OVC) is MIT licensed (see `LICENSE`). It uses or adapts the following third-party
components, models and assets; each keeps its own license.

## Wrapped editor UI (Track W, `/studio/`)

| Component | Used for | License | Source |
| --- | --- | --- | --- |
| Clipmint v1.9.2 (web client editor subset) | Wrapped `/studio/` editor, caption templates, preview, WebCodecs/MSE export, AI prompt rubrics, offline scorer heuristics, emoji/hook word maps | MIT — Copyright (c) 2026 Bennett Church (BencStudio) | https://github.com/bennettc1213/clipmint-app at commit `5960cf903717b32a4771d1bc0f795efb155c4994` |

Modifications made to the wrapped Clipmint subset are listed in
`src/main/resources/META-INF/resources/studio/NOTICE.md`.

`tests/fixture.mp4` is copied from Clipmint's `tests/fixture.mp4` (commit `5960cf9`, MIT) for the
Playwright smoke test. `tests/studio-smoke.mjs` is adapted from Clipmint's `tests/web-smoke.mjs`.

Clipmint's Whisper / Transformers.js stack (`worker.js`, `longaudio.js`, `web/models/*`,
Transformers.js, ONNX Runtime Web, Whisper model packs) is **not** bundled. OVC transcribes
server-side (Parakeet / Faster-Whisper).

Clipmint's cloud AI provider integration is **not** bundled. OVC uses local LLMs through
`LlmClient` (Ollama native API or Bionic OpenAI-compatible API).

## Fonts (SIL Open Font License 1.1)

The following fonts from Fontsource (https://fontsource.org, upstream Google Fonts, SIL OFL 1.1)
are bundled for caption styles (browser preview in `/studio/` and the native Studio preview, plus
server-side FFmpeg/libass and drawtext rendering):

Montserrat (800/900), Poppins (700/800), Figtree (700), Anton, Bangers, Archivo Black, Bebas Neue,
Luckiest Guy, Permanent Marker.

Copies are bundled as woff2 under `src/main/resources/META-INF/resources/studio/fonts/` and as TTF
extracts under `src/main/resources/fonts/` (same outlines/weights, family names normalized for
libass font selection); both are covered by the SIL Open Font License 1.1.

Color emoji overlays use the host operating system's color emoji font via Pillow at render time
(e.g. Segoe UI Emoji on Windows, Noto Color Emoji on Linux, Apple Color Emoji on macOS); no emoji
font is bundled.

License: https://openfontlicense.org / SIL Open Font License 1.1.

## Models

| Component | Used for | License | Source |
| --- | --- | --- | --- |
| NVIDIA Parakeet TDT 0.6B v3 | Transcription provider | CC-BY-4.0 (NVIDIA) | Hugging Face `nvidia/parakeet-tdt-0.6b-v3` |
| Faster-Whisper / CTranslate2 Whisper models | Transcription provider | MIT (faster-whisper), MIT (OpenAI Whisper weights) | https://github.com/SYSTRAN/faster-whisper |
| `MIT/ast-finetuned-audioset-10-10-0.4593` (AST) | Audio event analysis | BSD-3-Clause | https://huggingface.co/MIT/ast-finetuned-audioset-10-10-0.4593 |
| pyannote.audio (optional) | Speaker diarization | MIT (library); pipeline gated by HF terms | https://github.com/pyannote/pyannote-audio |
| PySceneDetect | Scene cut detection | BSD-3-Clause | https://github.com/Breakthrough/PySceneDetect |
| MediaPipe Face Detection (wrapped Studio face tracking, vendored files) | Speaker/cam tracking in browser | Apache-2.0 | https://github.com/google-ai-edge/mediapipe |

## Libraries

| Component | Used for | License |
| --- | --- | --- |
| mp4-muxer (vendored under `/studio/vendor/`, via Clipmint) | Browser MP4 export in wrapped Studio | MIT |
| mp4box.js (vendored under `/studio/vendor/`, via Clipmint) | Browser MP4 muxing in wrapped Studio | BSD-3-Clause |
| Bulma CSS, HTMX | OVC UI | MIT, BSD-2-Clause (HTMX 2) |
| yt-dlp (downloaded at runtime into storage tools dir, not bundled) | Link import | Unlicense |

## OVC's own changes

OVC's MIT copyright is "Copyright (c) 2026 monsterwhat". OVC's own services, render engine,
templates, prompts/constants adapted from Clipmint (credited above) remain under OVC's MIT license.
