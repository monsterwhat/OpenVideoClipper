"""Optional speaker diarization helper for OpenVideoClipper.

Usage: python diarize_speakers.py <audio-or-video-path>

Requires:
    pip install pyannote.audio
    A Hugging Face access token in HF_TOKEN (or HUGGINGFACE_HUB_TOKEN) with
    access to pyannote/speaker-diarization-3.1.

Prints a single JSON object: {"segments": [{"start": 0.0, "end": 2.5, "speaker": "SPEAKER_00"}, ...]}
"""
import json
import os
import sys


def main():
    if len(sys.argv) < 2:
        print(json.dumps({"error": "No audio path provided"}))
        return 1
    audio_path = sys.argv[1]
    token = os.environ.get("HF_TOKEN") or os.environ.get("HUGGINGFACE_HUB_TOKEN")
    try:
        from pyannote.audio import Pipeline
    except Exception as exc:
        print(json.dumps({"error": "pyannote.audio is not installed: %s" % exc}))
        return 1

    try:
        try:
            pipeline = Pipeline.from_pretrained(
                "pyannote/speaker-diarization-3.1", use_auth_token=token
            )
        except TypeError:
            pipeline = Pipeline.from_pretrained(
                "pyannote/speaker-diarization-3.1", token=token
            )
        if pipeline is None:
            print(json.dumps({"error": "Could not load pyannote pipeline (check HF_TOKEN access)"}))
            return 1
        try:
            import torch
            if torch.cuda.is_available():
                pipeline.to(torch.device("cuda"))
        except Exception:
            pass
        diarization = pipeline(audio_path)
        segments = []
        annotation = getattr(diarization, "speaker_diarization", diarization)
        for turn, _, speaker in annotation.itertracks(yield_label=True):
            segments.append({
                "start": float(turn.start),
                "end": float(turn.end),
                "speaker": str(speaker),
            })
        print(json.dumps({"segments": segments}))
        return 0
    except Exception as exc:
        print(json.dumps({"error": "Speaker diarization failed: %s" % exc}))
        return 1


if __name__ == "__main__":
    sys.exit(main())
