"""Render color emoji PNGs / animated frames for native OVC caption overlays.

Usage: python render_emoji.py <plan.json>
plan.json: {"items":[{"emoji":"💰","size":180,"out":"/path/emoji-0.png",
  "animate":true,"duration":2.5,"fps":15,"framesPrefix":"/path/emoji-0-",
  "maxAnim":2.5}, ...]}
Outputs JSON progress/complete/error lines; requires Pillow (PIL) and an OS
color emoji font (Segoe UI Emoji on Windows, Noto Color Emoji on Linux,
Apple Color Emoji on macOS). When animate is requested, a short RGBA frame
sequence is rendered with a Canvas-like easeOutBack pop-in + gentle sinusoidal
rotation (padded canvas, centered) while the static PNG is also written as a
fallback. Java falls back to ASS glyphs when this fails.
"""
import json
import math
import os
import sys


def emit(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def find_emoji_font():
    env = os.environ.get("OVC_EMOJI_FONT")
    if env and os.path.isfile(env):
        return env
    candidates = [
        r"C:\Windows\Fonts\seguiemj.ttf",
        "/System/Library/Fonts/Apple Color Emoji.ttc",
        "/usr/share/fonts/truetype/noto/NotoColorEmoji.ttf",
        "/usr/share/fonts/truetype/noto-emoji/NotoColorEmoji.ttf",
        "/usr/share/fonts/google-noto-emoji/NotoColorEmoji.ttf",
        "/usr/share/fonts/noto/NotoColorEmoji.ttf",
        "/usr/share/fonts/truetype/noto/NotoColorEmoji.ttf",
    ]
    for p in candidates:
        if os.path.isfile(p):
            return p
    return None


def render_base(emoji, size, font_path, Image, ImageDraw, ImageFont):
    size = max(8, int(size))
    font = None
    scale_target = None
    try:
        font = ImageFont.truetype(font_path, size)
    except Exception:
        # Bitmap fonts such as NotoColorEmoji only support a fixed size; render
        # at 109px then resize down/up with alpha preserved.
        font = ImageFont.truetype(font_path, 109)
        scale_target = size
    try:
        bbox = font.getbbox(emoji)
    except Exception:
        bbox = (0, 0, size, size)
    if scale_target is not None:
        factor = scale_target / 109.0
        glyph_w = max(1, int(round((bbox[2] - bbox[0]) * factor)))
        glyph_h = max(1, int(round((bbox[3] - bbox[1]) * factor)))
    else:
        glyph_w = max(1, bbox[2] - bbox[0])
        glyph_h = max(1, bbox[3] - bbox[1])
    pad = max(2, int(round(size * 0.08)))
    canvas = Image.new("RGBA", (glyph_w + 2 * pad, glyph_h + 2 * pad), (0, 0, 0, 0))
    draw = ImageDraw.Draw(canvas)
    draw_x = pad - (bbox[0] if scale_target is None else round(bbox[0] * scale_target / 109.0))
    draw_y = pad - (bbox[1] if scale_target is None else round(bbox[1] * scale_target / 109.0))
    try:
        draw.text((draw_x, draw_y), emoji, font=font, embedded_color=True)
    except Exception:
        # Some emoji fonts do not implement embedded_color; fall back to a
        # normal glyph draw (still better than failing the whole render).
        draw.text((draw_x, draw_y), emoji, font=font, fill=(255, 255, 255, 255))
    if scale_target is not None:
        target = (max(1, int(round(canvas.width * factor))),
                  max(1, int(round(canvas.height * factor))))
        canvas = canvas.resize(target, Image.LANCZOS)
    return canvas


def ease_out_back(x):
    x = max(0.0, min(1.0, x))
    c1 = 1.70158
    c3 = c1 + 1.0
    return 1.0 + c3 * (x - 1.0) ** 3 + c1 * (x - 1.0) ** 2


def animation_params(t, duration):
    """Canvas-like pop-in (~0.25s easeOutBack overshoot) + gentle sine wiggle."""
    pop_dur = 0.25
    v = max(0.0, min(1.0, t / pop_dur))
    back = ease_out_back(v)
    scale = 0.25 + 0.75 * back
    angle = 0.0
    if duration > pop_dur:
        w_t = max(0.0, t - pop_dur)
        span = max(0.01, duration - pop_dur)
        cycles = max(1, int(round(span / 0.65)))
        phase = 2.0 * math.pi * cycles * (w_t / span)
        ramp = min(1.0, w_t / 0.12)
        # Ends at sin(2π*cycles)=0 so the held last frame is upright.
        angle = 3.5 * math.sin(phase) * ramp * (1.0 - 0.35 * (w_t / span))
        scale *= 1.0 + 0.02 * math.sin(phase) * ramp * (1.0 - 0.5 * (w_t / span))
    return max(0.05, scale), angle


def render_animation(base, prefix, duration, fps, Image):
    duration = max(0.3, min(float(duration), 2.5))
    fps = max(6, min(30, int(fps)))
    count = max(2, int(round(duration * fps)) + 1)
    pad_factor = 1.35
    fw = max(2, int(math.ceil(base.width * pad_factor)))
    fh = max(2, int(math.ceil(base.height * pad_factor)))
    if fw % 2:
        fw += 1
    if fh % 2:
        fh += 1
    out_dir = os.path.dirname(os.path.abspath(prefix))
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
    for i in range(count):
        t = duration * i / (count - 1)
        scale, angle = animation_params(t, duration)
        nw = max(1, int(round(base.width * scale)))
        nh = max(1, int(round(base.height * scale)))
        resized = base.resize((nw, nh), Image.LANCZOS)
        if abs(angle) > 0.01:
            resized = resized.rotate(angle, resample=Image.BICUBIC, expand=True)
        frame = Image.new("RGBA", (fw, fh), (0, 0, 0, 0))
        x = (fw - resized.width) // 2
        y = (fh - resized.height) // 2
        frame.paste(resized, (x, y), resized)
        frame.save("%s%03d.png" % (prefix, i))
    return fw, fh, count, fps, duration


def main(argv):
    if len(argv) < 2:
        emit({"type": "error", "error": "No emoji plan JSON path provided"})
        return 1
    try:
        from PIL import Image, ImageDraw, ImageFont
    except Exception as exc:
        emit({"type": "error", "error": "Pillow not available: %s" % exc})
        return 1
    font_path = find_emoji_font()
    if not font_path:
        emit({"type": "error", "error": "No color emoji font found (set OVC_EMOJI_FONT)"})
        return 1
    try:
        with open(argv[1], "r", encoding="utf-8-sig") as fh:
            plan = json.load(fh)
        items = plan.get("items") or []
        rendered = []
        for idx, item in enumerate(items):
            emoji = str(item.get("emoji") or "")
            if not emoji:
                continue
            out_path = str(item.get("out") or "")
            if not out_path:
                continue
            size = item.get("size", 128)
            base = render_base(emoji, size, font_path, Image, ImageDraw, ImageFont)
            os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
            base.save(out_path)
            rec = {"index": idx, "out": out_path, "width": base.width, "height": base.height,
                   "staticWidth": base.width, "staticHeight": base.height,
                   "frameCount": 0, "fps": 0}
            if item.get("animate"):
                prefix = str(item.get("framesPrefix") or "")
                if prefix:
                    fw, fh, count, fps, anim_dur = render_animation(
                        base, prefix, item.get("duration", 1.0),
                        item.get("fps", 15), Image)
                    rec.update({"width": fw, "height": fh, "frameCount": count,
                                "fps": fps, "animDuration": anim_dur})
            rendered.append(rec)
            if idx % 5 == 0:
                emit({"type": "progress", "pct": int((idx + 1) / max(1, len(items)) * 100)})
        emit({"type": "complete", "font": font_path, "items": rendered})
        return 0
    except Exception as exc:
        emit({"type": "error", "error": "%s: %s" % (type(exc).__name__, exc)})
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
