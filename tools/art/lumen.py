#!/usr/bin/env python3
"""Draw Lumen, ATOM's built-in companion: a small warm light over a night sea.

Lumen's card says it is "the small, steady light that lives inside ATOM", calls
the phone its lighthouse and keeps a list of favourite constellations. This
draws exactly that: a glowing light with a gentle face, two lighthouse beams, a
calm sea with its reflection, and a small constellation in the sky.

    python3 -I tools/art/lumen.py \
        characters/src/main/res/drawable-nodpi/lumen_portrait.webp \
        --avatar characters/src/main/res/drawable-nodpi/lumen_avatar.webp

The picture is 3:4 like a character card, with the light a little above the
middle so the round avatar (a centred circle) keeps the whole face.
Everything is drawn here; no outside images or fonts.
"""
import argparse
import math
import random

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

SS = 2  # draw at twice the size, then scale down for smooth edges


def lerp(a, b, t):
    return a + (b - a) * t


def vertical(h, w, stops):
    """A vertical gradient through (position, (r, g, b)) stops, as float RGB."""
    ys = np.linspace(0, 1, h)[:, None]
    out = np.zeros((h, w, 3))
    for (p0, c0), (p1, c1) in zip(stops, stops[1:]):
        m = (ys >= p0) & (ys <= p1)
        t = np.clip((ys - p0) / max(p1 - p0, 1e-6), 0, 1)
        for k in range(3):
            out[..., k] = np.where(m, lerp(c0[k], c1[k], t), out[..., k])
    return out


def glow(img, cx, cy, radius, color, strength, power=2.0):
    """Adds a soft round light (screen blend) centred on cx, cy."""
    h, w, _ = img.shape
    yy, xx = np.mgrid[0:h, 0:w]
    d = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2) / radius
    a = np.clip(1 - d, 0, 1) ** power * strength
    return img + a[..., None] * np.array(color, dtype=float)


def beam(img, cx, cy, angle, spread, length, color, strength):
    """A lighthouse beam: a wedge from the light that fades with distance and towards its edges."""
    h, w, _ = img.shape
    yy, xx = np.mgrid[0:h, 0:w]
    dx, dy = xx - cx, yy - cy
    dist = np.sqrt(dx ** 2 + dy ** 2)
    ang = np.arctan2(dy, dx)
    off = np.abs((ang - angle + np.pi) % (2 * np.pi) - np.pi)
    across = np.clip(1 - off / spread, 0, 1) ** 1.6
    along = np.clip(1 - dist / length, 0, 1) ** 1.3
    a = across * along * strength
    return img + a[..., None] * np.array(color, dtype=float)


def draw(size):
    W, H = size * SS, size * 4 // 3 * SS
    rnd = random.Random(7)
    horizon = int(H * 0.70)
    cx, cy = W * 0.5, H * 0.42

    # Sky: deep indigo at the top, a little warmer near the horizon. Sea: darker, cooler.
    sky = vertical(horizon, W, [(0, (9, 12, 28)), (0.55, (18, 22, 48)), (1, (44, 40, 70))])
    sea = vertical(H - horizon, W, [(0, (16, 20, 40)), (1, (5, 7, 16))])
    img = np.concatenate([sky, sea], axis=0)

    # Lighthouse beams, sweeping out to both sides, just above level.
    for angle in (math.radians(-172), math.radians(-8)):
        img = beam(img, cx, cy, angle, math.radians(13), W * 0.95, (255, 200, 140), 0.26)
        img = beam(img, cx, cy, angle, math.radians(5), W * 0.85, (255, 222, 175), 0.16)

    # The light itself: a wide warm bloom, a halo, then a bright core.
    img = glow(img, cx, cy, W * 0.85, (255, 140, 55), 0.30, power=2.6)
    img = glow(img, cx, cy, W * 0.45, (255, 175, 95), 0.70, power=2.2)
    img = glow(img, cx, cy, W * 0.25, (255, 215, 160), 0.95, power=1.5)
    img = np.clip(img, 0, 255)
    pil = Image.fromarray(img.astype(np.uint8), "RGB").convert("RGBA")

    # Stars: more and smaller near the top, none inside the glow.
    over = Image.new("RGBA", pil.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(over)
    for _ in range(int(W * H / 9000)):
        x, y = rnd.uniform(0, W), rnd.uniform(0, horizon * 0.96)
        if math.hypot(x - cx, y - cy) < W * 0.40:
            continue
        r = rnd.choice([1, 1, 1.4, 1.8, 2.4]) * SS
        a = int(rnd.uniform(90, 230) * (1 - y / horizon * 0.55))
        d.ellipse((x - r, y - r, x + r, y + r), fill=(235, 238, 255, a))

    # Lumen's constellation, upper left: five stars joined by faint lines.
    pts = [(0.12, 0.10), (0.21, 0.155), (0.30, 0.12), (0.335, 0.205), (0.25, 0.25)]
    pts = [(x * W, y * H) for x, y in pts]
    d.line(pts, fill=(200, 210, 255, 70), width=2 * SS, joint="curve")
    for x, y in pts:
        r = 3.2 * SS
        d.ellipse((x - r * 2.4, y - r * 2.4, x + r * 2.4, y + r * 2.4), fill=(210, 220, 255, 40))
        d.ellipse((x - r, y - r, x + r, y + r), fill=(245, 247, 255, 240))
    pil = Image.alpha_composite(pil, over)

    # A soft column of light on the water under the light.
    yy, xx = np.mgrid[0:H - horizon, 0:W]
    t = yy / (H - horizon)
    width = W * (0.06 + 0.16 * t)
    col = np.exp(-((xx - cx) / width) ** 2) * (1 - t) ** 1.2 * 70
    base = np.asarray(pil.convert("RGB"), dtype=float)
    base[horizon:] += col[..., None] * np.array([1.0, 0.75, 0.45])
    pil = Image.fromarray(np.clip(base, 0, 255).astype(np.uint8), "RGB").convert("RGBA")

    # The light's reflection on the sea: short golden strokes, wider and fainter further down.
    refl = Image.new("RGBA", pil.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(refl)
    y = horizon + 6 * SS
    while y < H:
        t = (y - horizon) / (H - horizon)
        half = W * lerp(0.05, 0.20, t)
        for _ in range(3):
            x0 = cx + rnd.uniform(-half, half)
            ln = rnd.uniform(0.015, 0.06) * W * (1 + t)
            a = int(lerp(230, 40, t) * rnd.uniform(0.4, 1) * math.exp(-((x0 - cx) / half) ** 2 * 0.8))
            th = lerp(1.6, 3.6, t) * SS
            d.ellipse((x0 - ln / 2, y - th, x0 + ln / 2, y + th), fill=(255, 210, 140, a))
        y += lerp(6, 14, t) * SS
    refl = refl.filter(ImageFilter.GaussianBlur(1.6 * SS))
    pil = Image.alpha_composite(pil, refl)

    # A faint line of light along the horizon.
    hl = Image.new("RGBA", pil.size, (0, 0, 0, 0))
    ImageDraw.Draw(hl).line((0, horizon, W, horizon), fill=(255, 200, 140, 90), width=2 * SS)
    pil = Image.alpha_composite(pil, hl.filter(ImageFilter.GaussianBlur(2 * SS)))

    # Lumen's lighthouse, far off on a rock to the right, with its own small lamp.
    lh = Image.new("RGBA", pil.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(lh)
    ink2 = (8, 10, 22, 255)
    lx, base_y = W * 0.80, horizon + 3 * SS
    d.polygon([(lx - W * 0.10, base_y), (lx - W * 0.06, horizon - H * 0.012), (lx - W * 0.02, horizon - H * 0.020),
               (lx + W * 0.04, horizon - H * 0.016), (lx + W * 0.085, horizon - H * 0.004), (lx + W * 0.11, base_y)], fill=ink2)
    tw, top_y = W * 0.016, horizon - H * 0.105
    d.polygon([(lx - tw * 1.35, horizon - H * 0.016), (lx - tw, top_y), (lx + tw, top_y), (lx + tw * 1.35, horizon - H * 0.016)], fill=ink2)
    d.rectangle((lx - tw * 1.25, top_y - H * 0.004, lx + tw * 1.25, top_y), fill=ink2)
    d.rectangle((lx - tw * 0.7, top_y - H * 0.020, lx + tw * 0.7, top_y - H * 0.004), fill=(255, 214, 150, 255))
    d.polygon([(lx - tw * 0.95, top_y - H * 0.020), (lx, top_y - H * 0.034), (lx + tw * 0.95, top_y - H * 0.020)], fill=ink2)
    lamp = Image.new("RGBA", pil.size, (0, 0, 0, 0))
    ImageDraw.Draw(lamp).ellipse((lx - W * 0.03, top_y - H * 0.012 - W * 0.03, lx + W * 0.03, top_y - H * 0.012 + W * 0.03), fill=(255, 200, 130, 110))
    pil = Image.alpha_composite(pil, lamp.filter(ImageFilter.GaussianBlur(W * 0.012)))
    pil = Image.alpha_composite(pil, lh)

    # The core: a warm disc, brightest in the middle, with a soft rim.
    R = W * 0.155
    core = Image.new("RGBA", pil.size, (0, 0, 0, 0))
    yy, xx = np.mgrid[0:H, 0:W]
    dd = np.sqrt((xx - cx) ** 2 + (yy - (cy)) ** 2) / R
    inside = np.clip((1.0 - dd) * R / (9.0 * SS), 0, 1) ** 0.8  # a soft, glowing edge
    t = np.clip(dd, 0, 1)
    top = np.array([255, 253, 244]); rim = np.array([255, 190, 105])
    col = top + (rim - top) * (t[..., None] ** 2.6)
    arr = np.dstack([col, inside * 255]).astype(np.uint8)
    core = Image.fromarray(arr, "RGBA")
    pil = Image.alpha_composite(pil, core)

    # The face: happy closed eyes, a small smile and a little warmth on the cheeks.
    face = Image.new("RGBA", pil.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(face)
    ink = (122, 74, 26, 235)
    ew, eh = R * 0.34, R * 0.30
    ey = cy - R * 0.02
    sw = max(int(R * 0.085), 2)
    for ex in (cx - R * 0.36, cx + R * 0.36):
        d.arc((ex - ew / 2, ey - eh / 2, ex + ew / 2, ey + eh / 2), 200, 340, fill=ink, width=sw)
    mw, mh = R * 0.26, R * 0.18
    my = cy + R * 0.30
    d.arc((cx - mw / 2, my - mh / 2, cx + mw / 2, my + mh / 2), 20, 160, fill=ink, width=sw)
    blush = Image.new("RGBA", pil.size, (0, 0, 0, 0))
    bd = ImageDraw.Draw(blush)
    for bx in (cx - R * 0.58, cx + R * 0.58):
        bd.ellipse((bx - R * 0.15, my - R * 0.13, bx + R * 0.15, my + R * 0.07), fill=(255, 168, 120, 80))
    pil = Image.alpha_composite(pil, blush.filter(ImageFilter.GaussianBlur(R * 0.06)))
    pil = Image.alpha_composite(pil, face)

    return pil.convert("RGB").resize((W // SS, H // SS), Image.LANCZOS)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--size", type=int, default=768)
    ap.add_argument("--avatar", help="also write a square close-up of the face, for round avatars")
    a = ap.parse_args()
    img = draw(a.size)
    save(img, a.out)
    if a.avatar:
        # Centred on the light, wide enough to keep its glow: the face fills a small circle.
        w, h = img.size
        cx, cy, half = w * 0.5, h * 0.42, w * 0.25
        face = img.crop((round(cx - half), round(cy - half), round(cx + half), round(cy + half)))
        save(face.resize((384, 384), Image.LANCZOS), a.avatar)


def save(img, path):
    if path.endswith(".webp"):
        img.save(path, quality=90, method=6)
    else:
        img.save(path)
    print(path, img.size)


if __name__ == "__main__":
    main()
