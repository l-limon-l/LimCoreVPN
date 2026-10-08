"""Draws LimCore's artwork for Steam's library (linux/resources/steam/*.png): the grid capsule,
the wide capsule, the hero and the logo, put next to the shortcut "Add to Steam" makes, so
LimCore looks like a game in Game Mode. The shield is the app icon's (windows/resources/limcore.png,
desktop/icons/make_icon.py); the type is Inter Display Bold (OFL, rsms/inter).

    python make_artwork.py <InterDisplay-Bold.ttf>
"""
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, "..", "..")
OUT = os.path.join(HERE, "..", "resources", "steam")
ICON = Image.open(os.path.join(ROOT, "windows", "resources", "limcore.png")).convert("RGBA")
FONT = sys.argv[1]


def background(w, h, glow_at):
    """The app's neutral dark gray, lit softly behind the logo."""
    img = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(img)
    for y in range(h):
        k = y / max(h - 1, 1)
        c = int(0x26 * (1 - k) + 0x0E * k)
        d.line([(0, y), (w, y)], fill=(c, c, c))
    glow = Image.new("L", (w, h), 0)
    gx, gy = glow_at
    r = max(w, h) * 0.42
    ImageDraw.Draw(glow).ellipse([gx - r, gy - r, gx + r, gy + r], fill=70)
    glow = glow.filter(ImageFilter.GaussianBlur(r * 0.45))
    img.paste(Image.new("RGB", (w, h), (0x9A, 0x9A, 0x9A)), (0, 0), glow)
    # A faint grain of diagonal lines, like a screen's.
    lines = Image.new("L", (w, h), 0)
    ld = ImageDraw.Draw(lines)
    for x in range(-h, w, 14):
        ld.line([(x, h), (x + h, 0)], fill=6, width=1)
    img.paste(Image.new("RGB", (w, h), (0xFF, 0xFF, 0xFF)), (0, 0), lines)
    return img


def icon(size):
    return ICON.resize((size, size), Image.LANCZOS)


def shadowed(base, item, at, blur, strength=150):
    shadow = Image.new("RGBA", item.size, (0, 0, 0, 0))
    shadow.putalpha(item.getchannel("A").point(lambda a: a * strength // 255))
    pad = blur * 3
    layer = Image.new("RGBA", (item.width + 2 * pad, item.height + 2 * pad), (0, 0, 0, 0))
    layer.paste(shadow, (pad, pad))
    layer = layer.filter(ImageFilter.GaussianBlur(blur))
    base.alpha_composite(layer, (at[0] - pad, at[1] - pad + blur // 2))
    base.alpha_composite(item, at)


def text(draw, xy, s, size, fill, anchor="mm", spacing=0):
    font = ImageFont.truetype(FONT, size)
    if spacing == 0:
        draw.text(xy, s, font=font, fill=fill, anchor=anchor)
        return
    # Letter-spaced, centred on xy.
    widths = [draw.textlength(ch, font=font) for ch in s]
    total = sum(widths) + spacing * (len(s) - 1)
    x = xy[0] - total / 2
    for ch, cw in zip(s, widths):
        draw.text((x, xy[1]), ch, font=font, fill=fill, anchor="lm")
        x += cw + spacing


def portrait():
    w, h = 600, 900
    img = background(w, h, (w / 2, h * 0.40)).convert("RGBA")
    i = icon(300)
    shadowed(img, i, ((w - i.width) // 2, int(h * 0.40 - i.height / 2)), 24)
    d = ImageDraw.Draw(img)
    text(d, (w / 2, h * 0.68), "LimCore", 92, (0xF2, 0xF2, 0xF2))
    text(d, (w / 2, h * 0.76), "VPN", 30, (0x9A, 0x9A, 0x9A), spacing=14)
    return img.convert("RGB")


def wide(w=920, h=430):
    img = background(w, h, (w * 0.5, h * 0.5)).convert("RGBA")
    i = icon(int(h * 0.56))
    font = ImageFont.truetype(FONT, int(h * 0.24))
    d = ImageDraw.Draw(img)
    tw = d.textlength("LimCore", font=font)
    gap = h * 0.08
    x0 = (w - (i.width + gap + tw)) / 2
    shadowed(img, i, (int(x0), (h - i.height) // 2), 18)
    d.text((x0 + i.width + gap, h / 2), "LimCore", font=font, fill=(0xF2, 0xF2, 0xF2), anchor="lm")
    return img.convert("RGB")


def hero():
    w, h = 1920, 620
    img = background(w, h, (w * 0.72, h * 0.5)).convert("RGBA")
    # A large shield, faded into the right side; Steam puts the logo over the left.
    big = icon(820)
    alpha = big.getchannel("A").point(lambda a: a * 28 // 255)
    big.putalpha(alpha)
    img.alpha_composite(big, (int(w * 0.72 - 410), int(h / 2 - 410)))
    # Rings around it, like the app's orb.
    rings = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(rings)
    cx, cy = w * 0.72, h / 2
    for k, a in ((300, 26), (380, 16), (470, 9)):
        d.ellipse([cx - k, cy - k, cx + k, cy + k], outline=(255, 255, 255, a), width=2)
    img.alpha_composite(rings)
    return img.convert("RGB")


def logo():
    w, h = 1000, 300
    img = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    i = icon(220)
    font = ImageFont.truetype(FONT, 150)
    d = ImageDraw.Draw(img)
    tw = d.textlength("LimCore", font=font)
    gap = 36
    x0 = (w - (i.width + gap + tw)) / 2
    shadowed(img, i, (int(x0), (h - i.height) // 2), 14, 120)
    # The name with a soft shadow, readable on any hero.
    layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    ImageDraw.Draw(layer).text((x0 + i.width + gap, h / 2 + 6), "LimCore", font=font, fill=(0, 0, 0, 150), anchor="lm")
    img.alpha_composite(layer.filter(ImageFilter.GaussianBlur(8)))
    ImageDraw.Draw(img).text((x0 + i.width + gap, h / 2), "LimCore", font=font, fill=(0xF4, 0xF4, 0xF4), anchor="lm")
    return img


os.makedirs(OUT, exist_ok=True)
portrait().save(os.path.join(OUT, "capsule.png"), optimize=True)
wide().save(os.path.join(OUT, "wide.png"), optimize=True)
hero().save(os.path.join(OUT, "hero.png"), optimize=True)
logo().save(os.path.join(OUT, "logo.png"), optimize=True)
icon(256).save(os.path.join(OUT, "icon.png"), optimize=True)
print("ok")
