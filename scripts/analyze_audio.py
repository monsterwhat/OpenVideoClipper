"""Audio event analysis for OpenVideoClipper using AudioSet AST.

Uses the Audio Spectrogram Transformer model
``MIT/ast-finetuned-audioset-10-10-0.4593`` (BSD-3-Clause) via transformers,
which reuses the existing torch/transformers/soundfile/numpy stack and emits
AudioSet-style event labels such as Laughter, Clapping, Cheering, Applause,
Screaming, Shouting, Singing, Music and Crowd noise.

Usage:
    python analyze_audio.py <audio-or-video-path> [options]

Output is JSON-lines on stdout:
    {"type":"progress","pct":10,"window":1,"total_windows":5}
    {"type":"complete","events":[{"start":0.0,"end":10.0,"label":"Laughter",
                                  "confidence":0.82,"raw_label":"Laughter"}]}
"""
import argparse
import json
import math
import sys

DEFAULT_MODEL = "MIT/ast-finetuned-audioset-10-10-0.4593"

# Canonical output labels -> matching AudioSet label aliases (lowercase).
TARGET_GROUPS = {
    "Laughter": ["laughter", "giggle", "snicker", "belly laugh", "chuckle, chortle"],
    "Clapping": ["clapping"],
    "Cheering": ["cheering"],
    "Applause": ["applause"],
    "Screaming": ["screaming"],
    "Shouting": ["shout", "yell", "whoop", "bellow", "children shouting"],
    "Singing": ["singing", "male singing", "female singing", "child singing", "choir"],
    "Music": ["music"],
    "Crowd": ["crowd", "crowd noise", "hubbub, speech noise, speech babble"],
    "Siren": ["siren"],
    "Alarm": ["alarm", "smoke detector, smoke alarm", "fire alarm"],
}


def build_label_map(id2label):
    """Maps AudioSet class index -> canonical event label."""
    mapping = {}
    for idx, name in id2label.items():
        original = str(name)
        lower = original.lower().strip()
        canonical = None
        for category, aliases in TARGET_GROUPS.items():
            if lower in aliases:
                canonical = category
                break
        if canonical is None and "music" in lower:
            canonical = "Music"
        if canonical is None and ("crowd" in lower or "babble" in lower or "chatter" in lower):
            canonical = "Crowd"
        if canonical is not None:
            mapping[int(idx)] = canonical
    return mapping


def load_model(model_name, device):
    """Loads the AST model and returns (predict_window_fn, sample_rate).

    predict_window_fn(waveform) -> dict[canonical_label, confidence].
    Kept as a separate function so tests/embedders can substitute a stub.
    """
    import numpy as np
    import torch
    from transformers import AutoFeatureExtractor, AutoModelForAudioClassification

    if device == "auto":
        device = "cuda" if torch.cuda.is_available() else "cpu"
    feature_extractor = AutoFeatureExtractor.from_pretrained(model_name)
    model = AutoModelForAudioClassification.from_pretrained(model_name)
    model.to(device)
    model.eval()
    label_map = build_label_map(model.config.id2label)

    def predict_window(waveform):
        inputs = feature_extractor(
            waveform, sampling_rate=feature_extractor.sampling_rate, return_tensors="pt"
        )
        inputs = {k: v.to(device) for k, v in inputs.items()}
        with torch.no_grad():
            logits = model(**inputs).logits
        probs = torch.sigmoid(logits)[0].detach().cpu().numpy()
        best = {}
        for idx, canonical in label_map.items():
            score = float(probs[idx])
            if score > best.get(canonical, 0.0):
                best[canonical] = score
        return best

    return predict_window, int(feature_extractor.sampling_rate)


def resample_linear(waveform, source_rate, target_rate):
    if source_rate == target_rate or len(waveform) == 0:
        return waveform
    import numpy as np
    new_len = max(1, int(round(len(waveform) * target_rate / float(source_rate))))
    old_x = np.linspace(0, len(waveform) - 1, num=len(waveform), dtype=np.float64)
    new_x = np.linspace(0, len(waveform) - 1, num=new_len, dtype=np.float64)
    return np.interp(new_x, old_x, waveform).astype(np.float32)


def merge_events(raw_events, merge_gap, min_duration, total_duration):
    """Merges same-label detections across overlapping/adjacent windows."""
    by_label = {}
    for ev in raw_events:
        by_label.setdefault(ev["label"], []).append(ev)

    merged = []
    for label, items in by_label.items():
        items.sort(key=lambda e: (e["start"], e["end"]))
        current = None
        for item in items:
            if current is None:
                current = dict(item)
                continue
            if item["start"] <= current["end"] + merge_gap:
                current["end"] = max(current["end"], item["end"])
                if item["confidence"] > current["confidence"]:
                    current["confidence"] = item["confidence"]
                    current["raw_label"] = item.get("raw_label", item["label"])
            else:
                merged.append(current)
                current = dict(item)
        if current is not None:
            merged.append(current)

    result = []
    for ev in merged:
        start = max(0.0, float(ev["start"]))
        end = min(float(total_duration), float(ev["end"])) if total_duration > 0 else float(ev["end"])
        if end - start < min_duration:
            continue
        result.append({
            "start": round(start, 3),
            "end": round(end, 3),
            "label": ev["label"],
            "confidence": round(min(1.0, max(0.0, float(ev["confidence"]))), 4),
            "raw_label": ev.get("raw_label", ev["label"]),
        })
    result.sort(key=lambda e: (e["start"], e["label"]))
    return result


def analyze(audio_path, args, predict_window=None, sample_rate=None):
    import numpy as np
    import soundfile as sf

    data, source_rate = sf.read(audio_path, dtype="float32", always_2d=True)
    if len(data) == 0:
        return [], 0.0, sample_rate or 16000
    mono = data.mean(axis=1).astype(np.float32)
    if predict_window is None:
        predict_window, sample_rate = load_model(args.model, args.device)
    if sample_rate is None:
        sample_rate = 16000
    mono = resample_linear(mono, source_rate, sample_rate)
    total_duration = len(mono) / float(sample_rate) if sample_rate > 0 else 0.0
    if total_duration <= 0:
        return [], 0.0, sample_rate

    window_size = max(1, int(round(args.window_seconds * sample_rate)))
    hop_size = max(1, int(round(args.hop_seconds * sample_rate)))
    if hop_size > window_size:
        hop_size = window_size

    total_windows = max(1, int(math.ceil(max(0, len(mono) - window_size) / float(hop_size))) + 1)
    raw_events = []
    window_index = 0
    start_idx = 0
    while start_idx < len(mono):
        window_index += 1
        chunk = mono[start_idx:start_idx + window_size]
        if len(chunk) < window_size:
            chunk = np.pad(chunk, (0, window_size - len(chunk)), mode="constant")
        win_start = start_idx / float(sample_rate)
        win_end = min(total_duration, (start_idx + window_size) / float(sample_rate))
        scores = predict_window(chunk)
        for label, score in scores.items():
            if score is not None and float(score) >= args.threshold:
                raw_events.append({
                    "start": win_start,
                    "end": win_end,
                    "label": label,
                    "confidence": float(score),
                    "raw_label": label,
                })
        pct = min(99, int(round(window_index / float(total_windows) * 100)))
        emit({
            "type": "progress",
            "pct": pct,
            "window": window_index,
            "total_windows": total_windows,
        })
        if start_idx + window_size >= len(mono):
            break
        start_idx += hop_size

    events = merge_events(raw_events, args.merge_gap, args.min_duration, total_duration)
    return events, total_duration, sample_rate


def emit(payload):
    sys.stdout.write(json.dumps(payload) + "\n")
    sys.stdout.flush()


def parse_args(argv):
    parser = argparse.ArgumentParser(description="Detect AudioSet-style events in an audio file.")
    parser.add_argument("audio_path", help="Audio/video file to analyze (WAV from FFmpeg recommended)")
    parser.add_argument("--model", default=DEFAULT_MODEL, help="Transformers audio-classification model")
    parser.add_argument("--window-seconds", type=float, default=10.0)
    parser.add_argument("--hop-seconds", type=float, default=5.0)
    parser.add_argument("--threshold", type=float, default=0.35)
    parser.add_argument("--min-duration", type=float, default=1.0)
    parser.add_argument("--merge-gap", type=float, default=0.5)
    parser.add_argument("--device", default="auto", choices=["auto", "cpu", "cuda"])
    return parser.parse_args(argv)


def main(argv=None):
    args = parse_args(sys.argv[1:] if argv is None else argv)
    try:
        events, duration, _ = analyze(args.audio_path, args)
        emit({
            "type": "complete",
            "model": args.model,
            "duration": round(duration, 3),
            "events": events,
        })
        return 0
    except Exception as exc:
        emit({"type": "error", "error": "%s: %s" % (type(exc).__name__, exc)})
        return 1


if __name__ == "__main__":
    sys.exit(main())
