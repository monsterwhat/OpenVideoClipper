"""Render color emoji PNGs for native OVC caption overlays.

Usage: python render_emoji.py <plan.json>
plan.json: {"items":[{"emoji":"💰","size":180,"out":"/path/emoji-0.png"}, ...]}
Outputs JSON progress/complete/error lines; requires Pillow (PIL) and an OS
color emoji font (Segoe UI Emoji on Windows, Noto Color Emoji on Linux,
Apple Color Emoji on macOS). Java falls back to ASS glyphs when this fails.
"""
import json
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


def render_item(emoji, size, out_path, font_path, Image, ImageDraw, ImageFont):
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
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    canvas.save(out_path)
    return canvas.width, canvas.height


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
            w, h = render_item(emoji, item.get("size", 128), out_path, font_path,
                               Image, ImageDraw, ImageFont)
            rendered.append({"index": idx, "out": out_path, "width": w, "height": h})
            if idx % 5 == 0:
                emit({"type": "progress", "pct": int((idx + 1) / max(1, len(items)) * 100)})
        emit({"type": "complete", "font": font_path, "items": rendered})
        return 0
    except Exception as exc:
        emit({"type": "error", "error": "%s: %s" % (type(exc).__name__, exc)})
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
