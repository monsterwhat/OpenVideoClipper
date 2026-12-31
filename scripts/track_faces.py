"""Optional face/subject tracking for OVC auto-reframe and split-screen layouts.

Usage: python track_faces.py <video-path> [--interval 0.5] [--max-samples 600]
Requires opencv-python (cv2). Prints JSON lines:
  {"type":"progress","pct":...}
  {"type":"complete","samples":[{"t":0.0,"x":0.5,"y":0.4,"confidence":0.8,
                                  "faces":[{"x":0.1,"y":0.05,"w":0.2,"h":0.25}]},...],
   "webcamBox":{"x":0.7,"y":0.02,"w":0.28,"h":0.32} | null}
  {"type":"error","error":"..."}
When OpenCV is unavailable the script exits 1 and the Java side falls back to
center crop with a logged warning.
"""
import json
import sys


def emit(obj):
    sys.stdout.write(json.dumps(obj) + "\n")
    sys.stdout.flush()


def smooth_samples(raw, window=1):
    """Confidence-weighted moving average over confident neighbouring samples."""
    out = []
    for idx, s in enumerate(raw):
        lo = max(0, idx - window)
        hi = min(len(raw), idx + window + 1)
        sw = 0.0
        sx = 0.0
        sy = 0.0
        for j in range(lo, hi):
            conf = float(raw[j].get("confidence", 0.0))
            if conf <= 0.05:
                continue
            sw += conf
            sx += raw[j]["x"] * conf
            sy += raw[j]["y"] * conf
        out.append({
            "t": s["t"],
            "x": round(sx / sw, 4) if sw > 0 else s["x"],
            "y": round(sy / sw, 4) if sw > 0 else s["y"],
            "confidence": s.get("confidence", 0.0),
            "faces": s.get("faces", []),
        })
    return out


def detect_webcam_box(raw):
    """Find a small, steady face that stays in one corner across a good share of ALL samples.

    Using the full sample count (not just frames where some face was found)
    prevents a single face panning around the frame from being mistaken for a
    fixed corner webcam.
    """
    with_faces = [s for s in raw if s.get("faces")]
    if len(with_faces) < 3:
        return None
    corners = {"tl": [], "tr": [], "bl": [], "br": []}
    for s in with_faces:
        for f in s["faces"]:
            cx = f["x"] + f["w"] / 2.0
            cy = f["y"] + f["h"] / 2.0
            if f["w"] > 0.30 or f["h"] > 0.38 or f["w"] * f["h"] > 0.10:
                continue
            if cy < 0.55:
                key = "tl" if cx < 0.5 else "tr"
            else:
                key = "bl" if cx < 0.5 else "br"
            # must be reasonably close to the assigned corner
            near_h = cx < 0.38 if key.endswith("l") else cx > 0.62
            near_v = cy < 0.42 if key.startswith("t") else cy > 0.58
            if near_h and near_v:
                corners[key].append(f)

    best = None
    best_count = 0
    for key, faces in corners.items():
        if len(faces) > best_count:
            best_count = len(faces)
            best = faces
    min_corner = max(3, int(round(0.35 * len(raw))))
    min_with_faces = max(2, int(round(0.50 * len(with_faces))))
    if not best or best_count < max(min_corner, min_with_faces):
        return None

    # keep faces that agree with the median position (steady webcam)
    xs = sorted(f["x"] + f["w"] / 2.0 for f in best)
    ys = sorted(f["y"] + f["h"] / 2.0 for f in best)
    mx = xs[len(xs) // 2]
    my = ys[len(ys) // 2]
    steady = [f for f in best
              if abs((f["x"] + f["w"] / 2.0) - mx) < 0.12
              and abs((f["y"] + f["h"] / 2.0) - my) < 0.12]
    min_steady = max(2, int(round(0.25 * len(raw))))
    if len(steady) < min_steady:
        return None
    ws = sorted(f["w"] for f in steady)
    hs = sorted(f["h"] for f in steady)
    mw = ws[len(ws) // 2]
    mh = hs[len(hs) // 2]
    if mw > 0.30 or mh > 0.37 or mw * mh > 0.10:
        return None
    # expand a little around the face for a natural webcam framing
    pad_x = mw * 0.55
    pad_y = mh * 0.55
    x = max(0.0, mx - mw / 2.0 - pad_x)
    y = max(0.0, my - mh / 2.0 - pad_y)
    w = min(1.0 - x, mw + pad_x * 2.0)
    h = min(1.0 - y, mh + pad_y * 2.0)
    return {"x": round(x, 4), "y": round(y, 4), "w": round(w, 4), "h": round(h, 4)}


def main(argv):
    if len(argv) < 2:
        emit({"type": "error", "error": "No video path provided"})
        return 1
    video = argv[1]
    interval = 0.5
    max_samples = 600
    i = 2
    while i < len(argv):
        if argv[i] == "--interval" and i + 1 < len(argv):
            interval = max(0.25, float(argv[i + 1]))
            i += 2
        elif argv[i] == "--max-samples" and i + 1 < len(argv):
            max_samples = max(1, int(argv[i + 1]))
            i += 2
        else:
            i += 1
    try:
        import cv2
        import os
    except Exception as exc:
        emit({"type": "error", "error": "OpenCV not available: %s" % exc})
        return 1

    try:
        cap = cv2.VideoCapture(video)
        if not cap.isOpened():
            emit({"type": "error", "error": "Could not open video: %s" % video})
            return 1
        fps = cap.get(cv2.CAP_PROP_FPS) or 0
        frame_count = cap.get(cv2.CAP_PROP_FRAME_COUNT) or 0
        duration = frame_count / fps if fps > 0 else 0
        if duration <= 0:
            emit({"type": "error", "error": "Unknown video duration"})
            return 1

        cascade_path = os.path.join(cv2.data.haarcascades, "haarcascade_frontalface_default.xml")
        cascade = cv2.CascadeClassifier(cascade_path)
        use_face = not cascade.empty() if cascade is not None else False

        # Cover the whole video even when it is longer than interval*max_samples.
        step = max(interval, duration / float(max_samples))
        times = []
        t = 0.0
        while t < duration and len(times) < max_samples:
            times.append(t)
            t += step
        if not times:
            times = [0.0]

        raw = []
        last_x, last_y = 0.5, 0.4
        for idx, t in enumerate(times):
            cap.set(cv2.CAP_PROP_POS_MSEC, t * 1000.0)
            ok, frame = cap.read()
            if not ok or frame is None:
                continue
            fh, fw = frame.shape[:2]
            faces = []
            if use_face:
                scale = 480.0 / max(1, fw)
                small = cv2.resize(frame, (max(1, int(fw * scale)), max(1, int(fh * scale))))
                gray = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY)
                detected = cascade.detectMultiScale(gray, 1.1, 5, minSize=(28, 28))
                if len(detected) > 0:
                    ordered = sorted(detected, key=lambda f: f[2] * f[3], reverse=True)
                    for (x, y, w, h) in ordered[:3]:
                        faces.append({
                            "x": round(x / small.shape[1], 4),
                            "y": round(y / small.shape[0], 4),
                            "w": round(w / small.shape[1], 4),
                            "h": round(h / small.shape[0], 4),
                        })
            if faces:
                primary = faces[0]
                cx = primary["x"] + primary["w"] / 2.0
                cy = primary["y"] + primary["h"] / 2.0
                conf = max(0.2, min(1.0, 0.4 + primary["w"] * primary["h"] * 12.0))
                last_x, last_y = cx, cy
            else:
                # keep previous position with low confidence so Java smoothing
                # can bridge brief detection misses without jumping to center
                cx, cy = last_x, last_y
                conf = 0.0
            raw.append({"t": round(t, 3), "x": round(cx, 4), "y": round(cy, 4),
                        "confidence": round(conf, 3), "faces": faces})
            if idx % 10 == 0:
                emit({"type": "progress", "pct": int((idx + 1) / len(times) * 100)})
        cap.release()

        samples = smooth_samples(raw, 1)
        webcam_box = detect_webcam_box(raw)
        emit({"type": "complete", "samples": samples, "webcamBox": webcam_box,
              "faceDetector": use_face})
        return 0
    except Exception as exc:
        emit({"type": "error", "error": "%s: %s" % (type(exc).__name__, exc)})
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
