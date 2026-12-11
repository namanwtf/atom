#!/usr/bin/env python3
"""Compose the README plates in docs/assets from real screenshots.

Each plate is a rounded card with up to three phone frames, each under a
spaced capital label ("PICK · PER CHAT"). Screens come from the Screenshots
and E2E workflows (pulled out of their job logs with extract.py), so what the
README shows is what the app looked like on that run. Nothing is retouched.

    python3 -I tools/screenshots/plates.py SPEC.json SHOTS_DIR OUT_DIR

SPEC.json lists the plates:

    [{"name": "plate-models", "height": 1140,
      "panels": [{"label": ["PICK", "PER CHAT"],
                  "dark": "dark_05_model_picker.png",
                  "light": "light_05_model_picker.png",
                  "top": 0}, ...]}]

"top" crops that many pixels (of the source image) off the top first, which
is how a plate starts below the status bar or scrolls into a screen. A panel
with only one of "dark"/"light" uses it on both cards. Writes NAME-dark.png
and NAME-light.png into OUT_DIR, with clear rounded corners.
"""
import json
import sys
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFont

W = 2000
RADIUS = 40
INTER = "/usr/share/fonts/opentype/inter/Inter-Medium.otf"
MONO = "/usr/share/fonts/truetype/jetbrains-mono/JetBrainsMono-Regular.ttf"

THEMES = {
    "dark": dict(card=(0, 0, 0), glow=(26, 26, 30), frame=(38, 38, 42),
                 bezel=(12, 12, 12), label=(242, 242, 242), sub=(150, 150, 156)),
    "light": dict(card=(244, 244, 241), glow=(255, 255, 255), frame=(214, 214, 210),
                  bezel=(250, 250, 248), label=(24, 24, 24), sub=(128, 128, 124)),
}


def font(path, size):
    try:
        return ImageFont.truetype(path, size)
    except OSError:
        return ImageFont.load_default()


def spaced(draw, xy, text, fnt, fill, tracking):
    x, y = xy
    for ch in text:
        draw.text((x, y), ch, font=fnt, fill=fill, anchor="ls")
        x += draw.textlength(ch, font=fnt) + tracking
    return x


def rounded_mask(size, radius):
    m = Image.new("L", size, 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), radius, fill=255)
    return m


def card(height, t):
    img = Image.new("RGB", (W, height), t["card"])
    # A soft light from the top, as on the earlier plates.
    glow = Image.new("RGB", (W, height), t["glow"])
    fade = Image.linear_gradient("L").resize((W, height)).point(lambda v: 255 - v)
    img = Image.composite(glow, img, fade.point(lambda v: v * 0.6))
    out = Image.new("RGBA", (W, height), (0, 0, 0, 0))
    out.paste(img, (0, 0), rounded_mask((W, height), RADIUS))
    return out


def phone(shot, width, t):
    """A phone frame around the screenshot, as tall as the screen needs."""
    border, inset = 10, 4
    sw = width - 2 * (border + inset)
    sh = round(shot.height * sw / shot.width)
    screen = shot.convert("RGB").resize((sw, sh), Image.LANCZOS)
    h = sh + 2 * (border + inset)
    frame = Image.new("RGBA", (width, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(frame)
    d.rounded_rectangle((0, 0, width - 1, h - 1), 64, fill=t["frame"])
    d.rounded_rectangle((border, border, width - 1 - border, h - 1 - border), 56, fill=t["bezel"])
    frame.paste(screen, (border + inset, border + inset), rounded_mask((sw, sh), 50))
    return frame


def compose(spec, shots, theme):
    t = THEMES[theme]
    height = spec.get("height", 1140)
    img = card(height, t)
    d = ImageDraw.Draw(img)
    panels = spec["panels"]
    n = len(panels)
    margin, gap = 130, 84
    pw = (W - 2 * margin - (n - 1) * gap) // n
    for i, p in enumerate(panels):
        x = margin + i * (pw + gap)
        head, *rest = p["label"]
        tail = " ".join(rest).upper()
        # The label fits over its phone: shrink the type until it does.
        size, track = 32, 7
        while size > 18:
            f = font(MONO, size)
            need = sum(d.textlength(c, font=f) + track for c in head.upper() + " · " + tail)
            if need <= pw:
                break
            size -= 1
            track = max(3, round(size * 0.22))
        f = font(MONO, size)
        end = spaced(d, (x, 108), head.upper(), f, t["label"], track)
        if rest:
            end = spaced(d, (end + track, 108), "·", f, t["sub"], track)
            spaced(d, (end + track, 108), tail, f, t["sub"], track)
        src = p.get(theme) or p.get("dark") or p.get("light")
        shot = Image.open(shots / src)
        top = p.get("top", 0)
        if top:
            shot = shot.crop((0, top, shot.width, shot.height))
        frame = phone(shot, pw, t)
        layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
        layer.paste(frame, (x, 135), frame)
        # Keep the phones inside the card's rounded corners.
        alpha = ImageChops.multiply(layer.getchannel("A"), rounded_mask(img.size, RADIUS))
        layer.putalpha(alpha)
        img = Image.alpha_composite(img, layer)
        d = ImageDraw.Draw(img)
    return img


def save(img, path):
    # Full colour: a palette would band the gradients some apps draw.
    img.save(path, optimize=True)


def main():
    spec_path, shots, out = sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3])
    for spec in json.loads(Path(spec_path).read_text()):
        for theme in ("dark", "light"):
            path = out / f"{spec['name']}-{theme}.png"
            save(compose(spec, shots, theme), path)
            print(path)


if __name__ == "__main__":
    main()
