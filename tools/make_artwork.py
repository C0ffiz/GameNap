"""
Generate the app artwork: assets/presplash.png (loading screen) and assets/icon.png.

    python tools/make_artwork.py

Original artwork drawn with Pillow: a pickaxe cracking open a treasure chest
on a purple background. Everything is drawn at 4x and downscaled for smooth
edges. The presplash background colour must match android.presplash_color
in buildozer.spec, so the image blends into the rest of the screen.
"""
from __future__ import annotations

import math
import random
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "assets"

BG = (27, 10, 51)            # #1B0A33 — keep in sync with android.presplash_color
GLOW = (145, 70, 255)        # purple glow behind the chest
WOOD = (106, 63, 181)        # chest body
WOOD_DARK = (72, 38, 130)
WOOD_LIGHT = (140, 96, 214)
GOLD = (247, 197, 72)
GOLD_DARK = (196, 140, 32)
STEEL = (196, 204, 222)
STEEL_DARK = (120, 128, 150)
HANDLE = (139, 90, 43)
HANDLE_DARK = (96, 58, 25)
GEM = (255, 92, 205)
WHITE = (255, 255, 255)

SS = 4  # supersampling factor


def _font(size: int, bold: bool = True) -> ImageFont.FreeTypeFont:
    candidates = [
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if bold else
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    ]
    try:
        import kivy  # noqa: F401  (Roboto ships with Kivy)
        kivy_fonts = Path(sys.modules["kivy"].__file__).parent / "data" / "fonts"
        candidates.insert(0, str(kivy_fonts / ("Roboto-Bold.ttf" if bold else "Roboto-Regular.ttf")))
    except Exception:
        pass
    for path in candidates:
        if Path(path).exists():
            return ImageFont.truetype(path, size)
    return ImageFont.load_default()


def radial_glow(size: int, center: tuple[int, int], radius: int, color, strength: float) -> Image.Image:
    """RGBA layer with a soft radial glow."""
    # radial_gradient() reaches 255 at the corners (distance r*sqrt(2)), not at the edge:
    # rescale so the glow fades to exactly 0 at distance r (no visible square border)
    grad = Image.radial_gradient("L").resize((radius * 2, radius * 2), Image.BICUBIC)
    alpha = grad.point(lambda v: int(255 * strength * max(0.0, 1 - v * math.sqrt(2) / 255) ** 2))
    layer = Image.new("RGBA", (size, size), color + (0,))
    glow = Image.new("RGBA", (radius * 2, radius * 2), color + (255,))
    glow.putalpha(alpha)
    layer.alpha_composite(glow, (center[0] - radius, center[1] - radius))
    return layer


def draw_light_rays(img: Image.Image, origin, length: int, count: int = 9, spread: float = 100.0) -> None:
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    ox, oy = origin
    for i in range(count):
        ang = math.radians(-90 - spread / 2 + spread * i / (count - 1))
        width = math.radians(4.5)
        p1 = (ox + length * math.cos(ang - width), oy + length * math.sin(ang - width))
        p2 = (ox + length * math.cos(ang + width), oy + length * math.sin(ang + width))
        d.polygon([origin, p1, p2], fill=(255, 236, 160, 255))
    layer = layer.filter(ImageFilter.GaussianBlur(length // 30))
    # fade the rays out with the distance from the crack
    fade = radial_glow(img.size[0], (int(ox), int(oy)), length, (0, 0, 0), 1.0).getchannel("A")
    layer.putalpha(_multiply(layer.getchannel("A"), fade))
    img.alpha_composite(layer)


def _multiply(a: Image.Image, b: Image.Image) -> Image.Image:
    from PIL import ImageChops
    return ImageChops.multiply(a, b)


def draw_chest(img: Image.Image, cx: int, cy: int, w: int) -> tuple[int, int]:
    """Draw the chest centred at (cx, cy) with width w. Returns the lock position."""
    d = ImageDraw.Draw(img)
    h_body = int(w * 0.52)
    h_lid = int(w * 0.34)
    r = int(w * 0.06)
    left, right = cx - w // 2, cx + w // 2
    body_top = cy - int(h_body * 0.15)
    body_bottom = body_top + h_body
    lid_top = body_top - h_lid

    # shadow
    shadow = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(shadow).ellipse(
        (left - w * 0.05, body_bottom - w * 0.05, right + w * 0.05, body_bottom + w * 0.10),
        fill=(0, 0, 0, 120),
    )
    img.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(w // 25)))

    # body
    d.rounded_rectangle((left, body_top, right, body_bottom), radius=r, fill=WOOD, outline=WOOD_DARK, width=w // 60)
    for k in (1, 2):  # plank lines
        y = body_top + h_body * k // 3
        d.line((left + w * 0.04, y, right - w * 0.04, y), fill=WOOD_DARK, width=w // 90)
    # lid (slightly raised = cracked open)
    lift = int(w * 0.035)
    d.rounded_rectangle(
        (left - w * 0.02, lid_top - lift, right + w * 0.02, body_top - lift + r),
        radius=int(w * 0.14), fill=WOOD_LIGHT, outline=WOOD_DARK, width=w // 60,
    )
    d.line((left + w * 0.06, lid_top - lift + h_lid * 0.45, right - w * 0.06, lid_top - lift + h_lid * 0.45),
           fill=WOOD, width=w // 90)
    # gold bands
    band = int(w * 0.09)
    for x0 in (left + int(w * 0.12), right - int(w * 0.12) - band):
        d.rectangle((x0, lid_top - lift + int(w * 0.02), x0 + band, body_top - lift + r // 2), fill=GOLD, outline=GOLD_DARK, width=w // 120)
        d.rectangle((x0, body_top, x0 + band, body_bottom - r // 2), fill=GOLD, outline=GOLD_DARK, width=w // 120)
    d.rounded_rectangle((left, body_bottom - int(w * 0.06), right, body_bottom), radius=r, fill=GOLD, outline=GOLD_DARK, width=w // 120)
    # lock plate + gem
    lw = int(w * 0.20)
    lock_cx, lock_cy = cx, body_top + int(h_body * 0.18)
    d.rounded_rectangle((lock_cx - lw // 2, lock_cy - lw // 2, lock_cx + lw // 2, lock_cy + lw // 2 + lw // 6),
                        radius=lw // 5, fill=GOLD, outline=GOLD_DARK, width=w // 90)
    g = int(lw * 0.30)
    d.polygon([(lock_cx, lock_cy - g), (lock_cx + g, lock_cy), (lock_cx, lock_cy + g + g // 3), (lock_cx - g, lock_cy)],
              fill=GEM, outline=(170, 30, 130))
    d.polygon([(lock_cx, lock_cy - g), (lock_cx + g // 2, lock_cy - g // 4), (lock_cx, lock_cy)],
              fill=(255, 190, 240))
    # glowing crack between lid and body
    crack_y = body_top - lift // 2
    pts = []
    for i in range(9):
        x = left + w * 0.05 + (w * 0.9) * i / 8
        y = crack_y + (lift * 0.6 if i % 2 else -lift * 0.3)
        pts.append((x, y))
    d.line(pts, fill=(255, 238, 170), width=max(2, lift // 2), joint="curve")
    return lock_cx, crack_y


def draw_pickaxe(img: Image.Image, tip: tuple[int, int], size: int, angle: float) -> None:
    """Pickaxe whose striking tip lands on `tip`; `angle` rotates it (degrees)."""
    s = size
    layer = Image.new("RGBA", (s * 2, s * 2), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    c = s  # layer centre = where handle meets head
    # handle (pointing down-right from the head)
    hw = int(s * 0.075)
    d.rounded_rectangle((c - hw, c - int(s * 0.02), c + hw, c + int(s * 0.92)), radius=hw, fill=HANDLE, outline=HANDLE_DARK, width=max(2, s // 90))
    for k in range(3):  # grip wraps
        y = c + int(s * (0.62 + k * 0.09))
        d.line((c - hw, y, c + hw, y + hw // 2), fill=HANDLE_DARK, width=max(2, s // 60))
    # head: curved bar with pointed ends
    head_r = int(s * 0.62)
    bbox = (c - head_r, c - int(s * 0.12), c + head_r, c - int(s * 0.12) + head_r * 2)
    d.arc(bbox, start=200, end=340, fill=STEEL, width=int(s * 0.13))
    d.arc(bbox, start=200, end=340, fill=STEEL_DARK, width=int(s * 0.03))
    # collar
    d.rounded_rectangle((c - int(s * 0.11), c - int(s * 0.16), c + int(s * 0.11), c + int(s * 0.06)),
                        radius=int(s * 0.03), fill=STEEL_DARK, outline=(80, 86, 105), width=max(2, s // 90))
    # find left tip of the arc (start angle 200deg)
    a = math.radians(200)
    ax = c + head_r * math.cos(a)
    ay = (c - int(s * 0.12) + head_r) + head_r * math.sin(a)
    rotated = layer.rotate(angle, resample=Image.BICUBIC, center=(c, c))
    # where did the tip go after rotation?
    rad = math.radians(-angle)
    dx, dy = ax - c, ay - c
    rx = c + dx * math.cos(rad) - dy * math.sin(rad)
    ry = c + dx * math.sin(rad) + dy * math.cos(rad)
    img.alpha_composite(rotated, (int(tip[0] - rx), int(tip[1] - ry)))


def draw_impact(img: Image.Image, at, r: int, seed: int = 7) -> None:
    rnd = random.Random(seed)
    layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    x, y = at
    pts = []
    for i in range(16):
        ang = math.pi * 2 * i / 16
        rr = r if i % 2 == 0 else r * 0.42
        pts.append((x + rr * math.cos(ang), y + rr * math.sin(ang)))
    d.polygon(pts, fill=(255, 244, 190, 235))
    d.ellipse((x - r * 0.3, y - r * 0.3, x + r * 0.3, y + r * 0.3), fill=WHITE)
    for _ in range(14):  # sparks
        ang = rnd.uniform(-math.pi, 0.2)
        dist = rnd.uniform(r * 1.2, r * 2.6)
        sx, sy = x + dist * math.cos(ang), y + dist * math.sin(ang)
        sr = rnd.uniform(r * 0.06, r * 0.14)
        d.polygon([(sx, sy - sr * 2), (sx + sr, sy), (sx, sy + sr * 2), (sx - sr, sy)], fill=(255, 226, 120, 230))
    img.alpha_composite(layer.filter(ImageFilter.GaussianBlur(max(1, r // 40))))


def draw_scene(size: int, *, with_text: bool) -> Image.Image:
    img = Image.new("RGBA", (size, size), BG + (255,))
    cx = size // 2
    chest_cy = int(size * (0.50 if with_text else 0.58))
    chest_w = int(size * (0.44 if with_text else 0.62))
    img.alpha_composite(radial_glow(size, (cx, chest_cy - chest_w // 6), int(chest_w * 1.15), GLOW, 0.95))
    # stars
    rnd = random.Random(3)
    d = ImageDraw.Draw(img)
    for _ in range(40 if with_text else 0):
        sx, sy = rnd.uniform(0, size), rnd.uniform(0, size * 0.85)
        if abs(sx - cx) < chest_w * 0.7 and abs(sy - chest_cy) < chest_w * 0.6:
            continue
        sr = rnd.uniform(size * 0.0015, size * 0.004)
        d.ellipse((sx - sr, sy - sr, sx + sr, sy + sr), fill=(200, 170, 255, int(rnd.uniform(90, 200))))
    lock = draw_chest(img, cx, chest_cy, chest_w)
    draw_light_rays(img, lock, int(chest_w * 0.75))
    draw_chest(img, cx, chest_cy, chest_w)  # redraw chest over the ray bases
    hit = (lock[0] + int(chest_w * 0.02), lock[1] - int(chest_w * 0.02))
    draw_pickaxe(img, hit, int(chest_w * 0.62), angle=-28)
    draw_impact(img, hit, int(chest_w * 0.11))
    if with_text:
        d = ImageDraw.Draw(img)
        title = "TWITCH DROPS MINER"
        f = _font(int(size * 0.062))
        tw = d.textlength(title, font=f)
        ty = int(size * 0.80)
        d.text((cx - tw / 2, ty), title, font=f, fill=WHITE)
        sub = "mining your drops\u2026"
        f2 = _font(int(size * 0.034), bold=False)
        sw = d.textlength(sub, font=f2)
        d.text((cx - sw / 2, ty + int(size * 0.085)), sub, font=f2, fill=(190, 160, 255))
    return img


def make_icon(size: int) -> Image.Image:
    scene = draw_scene(size * SS, with_text=False)
    mask = Image.new("L", scene.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, scene.size[0] - 1, scene.size[1] - 1), radius=int(scene.size[0] * 0.22), fill=255)
    icon = Image.new("RGBA", scene.size, (0, 0, 0, 0))
    icon.paste(scene, (0, 0), mask)
    return icon.resize((size, size), Image.LANCZOS)


def main() -> None:
    ASSETS.mkdir(exist_ok=True)
    presplash = draw_scene(1080 * SS, with_text=True).resize((1080, 1080), Image.LANCZOS)
    presplash.convert("RGB").save(ASSETS / "presplash.png", optimize=True)
    make_icon(512).save(ASSETS / "icon.png", optimize=True)
    print(f"Wrote {ASSETS / 'presplash.png'} and {ASSETS / 'icon.png'}")


if __name__ == "__main__":
    main()
