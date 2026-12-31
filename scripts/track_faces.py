"""Optional face/subject tracking for OVC auto-reframe.

Usage: python track_faces.py <video-path> [--interval 1.0] [--max-samples 600]
Requires opencv-python (cv2). Prints JSON lines:
  {"type":"progress","pct":...}
  {"type":"complete","samples":[{"t":0.0,"x":0.5,"y":0.4},...]}
  {"type":"error","error":"..."}
When OpenCV is unavailable the script exits 1 and the Java side falls back to
center crop with a logged warning.
"""
import json
import sys


def emit(obj):
    sys.stdout.write(json.dumps(obj) + "\n")
    sys.stdout.flush()


def main(argv):
    if len(argv) < 2:
        emit({"type": "error", "error": "No video path provided"})
        return 1
    video = argv[1]
    interval = 1.0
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

        times = []
        t = 0.0
        while t < duration and len(times) < max_samples:
            times.append(t)
            t += interval
        if not times:
            times = [0.0]

        raw = []
        for idx, t in enumerate(times):
            cap.set(cv2.CAP_PROP_POS_MSEC, t * 1000.0)
            ok, frame = cap.read()
            if not ok or frame is None:
                continue
            h, w = frame.shape[:2]
            cx, cy = 0.5, 0.4
            if use_face:
                scale = 480.0 / max(1, w)
                small = cv2.resize(frame, (max(1, int(w * scale)), max(1, int(h * scale))))
                gray = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY)
                faces = cascade.detectMultiScale(gray, 1.1, 5, minSize=(30, 30))
                if len(faces) > 0:
                    x, y, fw, fh = max(faces, key=lambda f: f[2] * f[3])
                    cx = (x + fw / 2.0) / small.shape[1]
                    cy = (y + fh / 2.0) / small.shape[0]
            raw.append({"t": round(t, 3), "x": round(cx, 4), "y": round(cy, 4)})
            if idx % 10 == 0:
                emit({"type": "progress", "pct": int((idx + 1) / len(times) * 100)})
        cap.release()

        # Smooth with a simple 5-sample moving average
        samples = []
        for idx, s in enumerate(raw):
            lo = max(0, idx - 2)
            hi = min(len(raw), idx + 3)
            xs = [raw[j]["x"] for j in range(lo, hi)]
            ys = [raw[j]["y"] for j in range(lo, hi)]
            samples.append({"t": s["t"], "x": round(sum(xs) / len(xs), 4), "y": round(sum(ys) / len(ys), 4)})
        emit({"type": "complete", "samples": samples, "faceDetector": use_face})
        return 0
    except Exception as exc:
        emit({"type": "error", "error": "%s: %s" % (type(exc).__name__, exc)})
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
