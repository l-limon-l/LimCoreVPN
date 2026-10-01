"""Draws LimCore's Windows icon (desktop/icons/limcore.ico, .png): the Android app's shield
on a dark tile, in the neutral palette. Run again after changing the design."""
from PIL import Image, ImageDraw

S = 1024  # drawn large, scaled down for each icon size


def bezier(p0, p1, p2, p3, n=40):
    return [tuple((1 - t) ** 3 * a + 3 * (1 - t) ** 2 * t * b + 3 * (1 - t) * t ** 2 * c + t ** 3 * d
                  for a, b, c, d in zip(p0, p1, p2, p3)) for t in (i / n for i in range(n + 1))]


# The shield of app/src/main/res/drawable/ic_launcher.xml (24x24 viewport).
shield = [(12, 1), (3, 5), (3, 11)] + bezier((3, 11), (3, 16.55), (6.84, 21.74), (12, 23)) + \
    bezier((12, 23), (17.16, 21.74), (21, 16.55), (21, 11)) + [(21, 5)]


def draw():
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    # Tile: a vertical gray gradient with rounded corners.
    tile = Image.new("RGBA", (S, S))
    td = ImageDraw.Draw(tile)
    for y in range(S):
        k = y / S
        c = int(0x3A * (1 - k) + 0x14 * k)
        td.line([(0, y), (S, y)], fill=(c, c, c, 255))
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.22), fill=255)
    img.paste(tile, (0, 0), mask)
    # Shield, centered, 66% of the tile.
    scale = S * 0.66 / 24
    off = (S - 24 * scale) / 2
    pts = [(off + x * scale, off + y * scale) for x, y in shield]
    d.polygon(pts, fill=(0xE6, 0xE6, 0xE6, 255))
    # A tick inside, cut in the tile's dark gray.
    tick = [(8.3, 12.2), (11, 14.9), (15.8, 9.6)]
    d.line([(off + x * scale, off + y * scale) for x, y in tick], fill=(0x1E, 0x1E, 0x1E, 255),
           width=int(scale * 2.1), joint="curve")
    r = scale * 1.05
    for x, y in (tick[0], tick[-1]):
        cx, cy = off + x * scale, off + y * scale
        d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=(0x1E, 0x1E, 0x1E, 255))
    return img


big = draw()
big.resize((512, 512), Image.LANCZOS).save("limcore.png")
sizes = [16, 20, 24, 32, 40, 48, 64, 128, 256]
big.resize((256, 256), Image.LANCZOS).save("limcore.ico", sizes=[(s, s) for s in sizes])
print("ok")
