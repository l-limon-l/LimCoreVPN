"""Draws the installer's pictures in LimCore's colours (windows/installer/images): the side
panel of the welcome and finish pages and the small logo at the top of the other pages, in a
dark and a light version (Setup follows the Windows theme, WizardStyle=modern dynamic). Run
again after changing the design: python make_images.py"""
import os
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "images")
ICON = os.path.join(HERE, "..", "resources", "limcore.png")

# The app's neutral palettes (qml/Palette.js): panels, text, and the default accent for a glow.
THEMES = {
    "dark": {"top": (0x1B, 0x1B, 0x1B), "bottom": (0x0A, 0x0A, 0x0A), "ink": (0xE6, 0xE6, 0xE6),
             "muted": (0x8A, 0x8A, 0x8A), "glow": (0x3B, 0x82, 0xF6), "glow_alpha": 70},
    "light": {"top": (0xFF, 0xFF, 0xFF), "bottom": (0xE7, 0xE7, 0xE7), "ink": (0x1B, 0x1B, 0x1B),
              "muted": (0x6A, 0x6A, 0x6A), "glow": (0x3B, 0x82, 0xF6), "glow_alpha": 45},
}
# The side picture keeps Inno Setup's 164:314; sizes for 100%, 150% and 250% scaling.
SIDE_SIZES = [(202, 386), (336, 643), (534, 1022)]
SMALL_SIZES = [64, 96, 128]


def font(size, bold=True):
    names = ["segoeuib.ttf", "Inter-SemiBold.otf", "DejaVuSans-Bold.ttf"] if bold else ["segoeui.ttf", "Inter-Regular.otf", "DejaVuSans.ttf"]
    for name in names:
        for d in ("C:/Windows/Fonts", "/usr/share/fonts/opentype/inter", "/usr/share/fonts/truetype/dejavu"):
            path = os.path.join(d, name)
            if os.path.exists(path):
                return ImageFont.truetype(path, size)
    return ImageFont.load_default(size)


def side(theme, w, h):
    t = THEMES[theme]
    img = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(img)
    for y in range(h):
        k = y / (h - 1)
        d.line([(0, y), (w, y)], fill=tuple(int(a * (1 - k) + b * k) for a, b in zip(t["top"], t["bottom"])))
    # A soft accent glow behind the logo, as the connected power button has.
    glow = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    r = w * 0.55
    cx, cy = w / 2, h * 0.36
    ImageDraw.Draw(glow).ellipse([cx - r, cy - r, cx + r, cy + r], fill=t["glow"] + (t["glow_alpha"],))
    img.paste(glow.filter(ImageFilter.GaussianBlur(w * 0.18)), (0, 0), glow.filter(ImageFilter.GaussianBlur(w * 0.18)))
    icon = Image.open(ICON).convert("RGBA").resize((int(w * 0.46),) * 2, Image.LANCZOS)
    img.paste(icon, (int((w - icon.width) / 2), int(cy - icon.height / 2)), icon)
    d = ImageDraw.Draw(img)
    title = font(int(w * 0.13))
    d.text((w / 2, cy + icon.height / 2 + w * 0.12), "LimCore", font=title, fill=t["ink"], anchor="mt")
    caption = font(int(w * 0.058), bold=False)
    d.text((w / 2, cy + icon.height / 2 + w * 0.12 + w * 0.17), "VPN · Xray", font=caption, fill=t["muted"], anchor="mt")
    return img


def main():
    os.makedirs(OUT, exist_ok=True)
    for theme in THEMES:
        for w, h in SIDE_SIZES:
            side(theme, w, h).save(os.path.join(OUT, f"side-{theme}-{w}.png"), optimize=True)
    # The small logo has no background: it sits on the page's own colour in both themes.
    icon = Image.open(ICON).convert("RGBA")
    for s in SMALL_SIZES:
        icon.resize((s, s), Image.LANCZOS).save(os.path.join(OUT, f"small-{s}.png"), optimize=True)
    print("ok")


if __name__ == "__main__":
    main()
