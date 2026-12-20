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
