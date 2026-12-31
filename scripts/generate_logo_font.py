#!/usr/bin/env python3
"""
Join logo (fonts viavisuals:logo and viavisuals:logo_shaded), drawn from vector shapes and shown on the action bar.

Writes into resource-pack-src/overlay/assets/viavisuals:
  font/logo.json, font/logo_shaded.json     the pictures of the animation as characters, and two spacers
  textures/font/logo/, logo_shaded/         logo: the client adds the text shadow (1.19+); logo_shaded: it is in the picture
  lang/en_us.json                           viavisuals.logo = the first picture, for 1.19.4+ clients that are still loading
and src/main/resources/logo.json: the picture for every step of the animation.

Geometry (gui px): the circle spans +161 to +209 from the middle of the screen and ends 4 px above the bottom, which fits
every 16:9 window at GUI scale Auto. From 1.17 the text shader (assets/minecraft/shaders/core and the text_* overlays)
recognises the text colour #FEFAF6 at that place and moves it to the right edge of the window.
One picture is 208 x 208 texels = 52 x 52 gui px.
"""
import json
import math
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "resource-pack-src/overlay/assets/viavisuals"
FIRST_GLYPH, SPACERS = 0xE000, (0xE0F0, 0xE0F1)
ASCENT, AHEAD, NET_ADVANCE = -11, 157, -4

GREY = (200, 200, 200)
NAVY = (1, 67, 102)
BLUE = (1, 107, 163)
BLUE_RIGHT = (7, 104, 163)
SHADE = (227, 227, 227)
TEAL = (10, 180, 211)
PUPIL = (35, 32, 32)
WHITE = (255, 255, 255)

RING_X, RING_Y, RING_OUTER, RING_INNER = 189.6, 189.6, 215.44, 196.5
TOP, BOTTOM = 141.18, 302.56
SHADE_X, SHADE_Y, SHADE_R = 144.06, 120.76, 237.74
EYE_X, EYE_Y, EYE_R = 240.53, 90.56, 73.45
PUPIL_R, SPIKE_R, SPIKES, SPIKE_ANGLE, SPIKE_WIDTH = 31.0, 56.6, 17, 17.35, 4.7
DOT_X, DOT_Y, DOT_R = 279.43 - EYE_X, 41.37 - EYE_Y, 20.02
# the eyeball looks rounder when the eye looks around than when it rolls in
BALL_R, ROLL_BALL_R = 218.0, 300.0

CELL = 208
TEXELS_PER_GUI = 4
SUPERSAMPLE = 8
SCALE = 72 / (BOTTOM - TOP)
BANNER_ROW = 82
RING_LEFT = 8

# (milliseconds, bezier points, easing): the iris rolls in from the lower right, looks to the left, swings over to the
# right and settles; the pauses drift a little, because an eye never stands perfectly still
FRAME_MS = 30
START = (418.0, 398.0)
LEFT, RIGHT = (118.0, 102.0), (344.0, 218.0)
MOVES = [(990, (START, (330.0, 330.0), (272.0, 58.0), (188.0, 88.0)), "roll"),
         (690, ((188.0, 88.0), (166.0, 95.0), (142.0, 99.0), LEFT), "look"),
         (330, (LEFT, (117.0, 102.5), (116.5, 102.5), (116.5, 101.5)), "drift"),
         (1320, ((116.5, 101.5), (196.0, 88.0), (306.0, 132.0), RIGHT), "look"),
         (420, (RIGHT, (344.5, 219.0), (345.0, 219.0), (345.0, 218.0)), "drift"),
         (1020, ((345.0, 218.0), (332.0, 164.0), (286.0, 106.0), (EYE_X, EYE_Y)), "look")]
SPIN = 0.3
OPACITY = 0.9
SHADOW_SHIFT = 1


def line_x(x, y, slope):
    return lambda at: x + slope * (at - y)


def cross(p, q, r, s):
    d1, d2 = (q[0] - p[0], q[1] - p[1]), (s[0] - r[0], s[1] - r[1])
    t = ((r[0] - p[0]) * d2[1] - (r[1] - p[1]) * d2[0]) / (d1[0] * d2[1] - d1[1] * d2[0])
    return p[0] + t * d1[0], p[1] + t * d1[1]


def bezier(p0, p1, p2, p3, steps=40):
    t = np.linspace(0, 1, steps)[:, None]
    p0, p1, p2, p3 = (np.array(p, float) for p in (p0, p1, p2, p3))
    return ((1 - t) ** 3 * p0 + 3 * (1 - t) ** 2 * t * p1 + 3 * (1 - t) * t * t * p2 + t ** 3 * p3).tolist()


def rounded(corners):
    """Polygon of (x, y, cut): each corner becomes an arc that starts cut pixels before it."""
    out = []
    for i, (x, y, cut) in enumerate(corners):
        at = np.array((x, y))
        a = np.array(corners[i - 1][:2]) - at
        b = np.array(corners[(i + 1) % len(corners)][:2]) - at
        a, b = a / np.linalg.norm(a), b / np.linalg.norm(b)
        if not cut:
            out.append((x, y))
            continue
        inside = math.acos(max(-1.0, min(1.0, float(a @ b))))
        handle = cut * (1 - 4 / 3 * math.tan((math.pi - inside) / 4) * math.tan(inside / 2))
        out += bezier(at + a * cut, at + a * handle, at + b * handle, at + b * cut, 24)
    return out


def banner():
    left, right = line_x(46.11, 186.0, 0.3289), line_x(334.69, 250.0, 0.3218)
    outer_left, outer_right = line_x(44.82, 263.0, -0.3922), line_x(339.01, 183.0, -0.3972)
    navy = rounded([(left(TOP), TOP, 5.5), (right(TOP), TOP, 0), (right(BOTTOM), BOTTOM, 5.0), (left(BOTTOM), BOTTOM, 0)])
    apex_left = cross((left(TOP), TOP), (left(BOTTOM), BOTTOM), (outer_left(TOP), TOP), (outer_left(BOTTOM), BOTTOM))
    apex_right = cross((right(TOP), TOP), (right(BOTTOM), BOTTOM), (outer_right(TOP), TOP), (outer_right(BOTTOM), BOTTOM))
    low = rounded([(*apex_left, 0), (left(BOTTOM) + 1, BOTTOM, 0), (outer_left(BOTTOM + 1.2), BOTTOM + 1.2, 5.0)])
    high = rounded([(*apex_right, 0), (right(TOP) - 1, TOP, 0), (outer_right(TOP + 0.9), TOP + 0.9, 5.0)])
    return navy, low, high


def letter_v():
    top, bottom = 152.1, 292.0
    a, b = (96.95, 288.5), (49.05, 160.5)
    c, d = (92.29, 166.5), (114.5, 227.21)
    e, f = (118.5, 226.89), (145.5, 155.65)
    g, h = (185.04, 159.5), (135.36, 288.5)
    t0, t1, b0, b1 = (0, top), (1, top), (0, bottom), (1, bottom)
    return rounded([(*cross(a, b, t0, t1), 8.0), (*cross(c, d, t0, t1), 5.5), (*cross(c, d, e, f), 5.5),
                    (*cross(e, f, t0, t1), 5.5), (*cross(g, h, t0, t1), 8.0), (*cross(g, h, b0, b1), 6.0),
                    (*cross(a, b, b0, b1), 6.0)])


def letter_i():
    a, b = (156.7, 266.5), (195.5, 152.77)
    c, d = (228.79, 161.5), (184.5, 291.24)
    t0, t1 = (198.5, 151.1), (226.0, 155.4)
    b0, b1 = (182.5, 292.95), (152.34, 288.5)
    return rounded([(*cross(a, b, t0, t1), 2.6), (*cross(c, d, t0, t1), 4.0), (*cross(c, d, b0, b1), 2.4),
                    (*cross(a, b, b0, b1), 3.6)])


def corner(a, tip, b):
    a, tip, b = np.array(a), np.array(tip), np.array(b)
    return bezier(a, a + (tip - a) * 0.6, b + (tip - b) * 0.6, b, 16)


def letter_s():
    upper = [((243.4, 240.5), (245.2, 250.0), (248.6, 260.0), (257.5, 263.8)),
             ((257.5, 263.8), (267.6, 268.1), (285.0, 266.1), (283.0, 251.5)),
             ((283.0, 251.5), (281.5, 240.5), (249.1, 226.0), (239.0, 213.5)),
             ((239.0, 213.5), (219.9, 189.7), (233.2, 156.3), (263.5, 152.2)),
             ((263.5, 152.2), (272.4, 151.0), (280.9, 152.3), (289.5, 154.1))]
    lower = [((294.1, 195.5), (293.0, 192.9), (292.4, 189.8), (290.7, 187.5)),
             ((290.7, 187.5), (284.7, 179.4), (268.2, 177.0), (262.8, 186.5)),
             ((262.8, 186.5), (261.7, 188.4), (261.0, 190.4), (261.3, 192.5)),
             ((261.3, 192.5), (262.3, 199.3), (279.9, 208.6), (285.5, 212.1)),
             ((285.5, 212.1), (305.8, 224.8), (321.7, 242.9), (312.8, 268.5)),
             ((312.8, 268.5), (298.2, 310.4), (232.2, 299.8), (216.2, 262.5)),
             ((216.2, 262.5), (213.7, 256.6), (212.5, 250.8), (211.8, 244.5))]
    out = []
    for curve in upper:
        out += bezier(*curve)
    out += corner((289.5, 154.1), (291.6, 154.5), (292.2, 156.4)) + [(305.3, 198.6)]
    out += corner((298.4, 199.8), (295.3, 200.4), (294.1, 195.5))
    for curve in lower:
        out += bezier(*curve)
    out += corner((211.8, 244.5), (211.2, 240.5), (214.2, 240.0)) + corner((239.3, 236.5), (242.7, 236.1), (243.4, 240.5))
    return out


def arrow(tip, middle, way):
    """Tip of the arrow head, the height of the shaft and the direction: 1 = right, -1 = left."""
    back = lambda dx: tip - way * dx
    return [[(back(3.6), middle), (back(19.7), middle)], [(back(8.6), middle - 9.2), (back(3.1), middle), (back(8.6), middle + 9.2)]]


class Canvas:
    def __init__(self, cell=CELL, scale=SCALE, left=RING_LEFT - (RING_X - RING_OUTER) * SCALE, top=BANNER_ROW - TOP * SCALE):
        self.cell, self.scale, self.left, self.top = cell, scale, left, top
        self.size = cell * SUPERSAMPLE
        self.rgb = Image.new("RGB", (self.size, self.size))
        self.alpha = Image.new("L", (self.size, self.size))

    def to(self, x, y):
        return (self.left + x * self.scale) * SUPERSAMPLE, (self.top + y * self.scale) * SUPERSAMPLE

    def fill(self, mask, color):
        self.rgb.paste(color, (0, 0), mask)
        self.alpha.paste(255, (0, 0), mask)

    def mask(self):
        img = Image.new("L", (self.size, self.size))
        return img, ImageDraw.Draw(img)

    def disc(self, draw, x, y, r, value=255):
        cx, cy = self.to(x, y)
        r *= self.scale * SUPERSAMPLE
        draw.ellipse((cx - r, cy - r, cx + r, cy + r), fill=value)

    def shape(self, points, color):
        img, draw = self.mask()
        draw.polygon([self.to(*p) for p in points], fill=255)
        self.fill(img, color)

    def stroke(self, lines, width, color):
        img, draw = self.mask()
        for pts in lines:
            draw.line([self.to(*p) for p in pts], fill=255, width=round(width * self.scale * SUPERSAMPLE))
            for p in pts:
                self.disc(draw, *p, width / 2)
        self.fill(img, color)

    def finish(self):
        """Average with premultiplied alpha, so edges keep their own colour and get no dark or light rim."""
        n = SUPERSAMPLE
        rgb, alpha = np.asarray(self.rgb, float), np.asarray(self.alpha, float) / 255
        cut = lambda a: a.reshape(self.cell, n, self.cell, n, -1).mean((1, 3))
        a = cut(alpha)
        c = cut(rgb * alpha[..., None]) / np.maximum(a, 1e-6)
        out = np.dstack([np.where(a > 0, c, 0), a * 255]).round().astype(np.uint8)
        out[out[..., 3] == 0] = 0
        return Image.fromarray(out, "RGBA")


def draw_banner(canvas):
    navy, low, high = banner()
    canvas.shape(low, BLUE)
    canvas.shape(high, BLUE_RIGHT)
    canvas.shape(navy, NAVY)
    for points in (letter_v(), letter_i(), letter_s()):
        canvas.shape(points, WHITE)
    canvas.stroke(arrow(46.9, 282.6, -1), 6.6, TEAL)
    canvas.stroke(arrow(336.9, 161.4, 1), 6.6, TEAL)


def on_ball(x, y, ball_r=BALL_R):
    """Places a point of the iris: near the edge of the eyeball the iris gets narrower, like on a real ball."""
    dx, dy = x - RING_X, y - RING_Y
    r = math.hypot(dx, dy)
    flat = lambda at: math.sqrt(max(0.0, 1 - (at / ball_r) ** 2))
    f = min(1.0, flat(r) / flat(math.hypot(EYE_X - RING_X, EYE_Y - RING_Y)))
    ux, uy = (dx / r, dy / r) if r else (0.0, 0.0)

    def place(px, py):
        along = (px * ux + py * uy) * (f - 1)
        return x + px + along * ux, y + py + along * uy
    return place


def circle(place, cx, cy, r):
    return [place(cx + r * math.cos(t), cy + r * math.sin(t)) for t in np.linspace(0, 2 * math.pi, 180, endpoint=False)]


def draw_iris(canvas, x, y, ball_r, ball):
    spin = (x - EYE_X) * SPIN
    place = on_ball(x, y, ball_r)
    iris, draw = canvas.mask()
    draw.polygon([canvas.to(*p) for p in circle(place, 0, 0, EYE_R)], fill=255)
    iris = ImageChops.multiply(iris, ball)
    dark, draw = canvas.mask()
    half = math.degrees(SPIKE_WIDTH / 2 / PUPIL_R)
    at = lambda deg, r: place(r * math.sin(math.radians(deg)), -r * math.cos(math.radians(deg)))
    for i in range(SPIKES):
        deg = SPIKE_ANGLE + spin + i * 360 / SPIKES
        draw.polygon([canvas.to(*at(deg - half, PUPIL_R - 0.6)), canvas.to(*at(deg, SPIKE_R)),
                      canvas.to(*at(deg + half, PUPIL_R - 0.6))], fill=255)
    draw.polygon([canvas.to(*p) for p in circle(place, 0, 0, PUPIL_R)], fill=255)
    dot, draw = canvas.mask()
    draw.polygon([canvas.to(*p) for p in circle(place, DOT_X, DOT_Y, DOT_R)], fill=255)
    canvas.rgb.paste(TEAL, (0, 0), iris)
    canvas.rgb.paste(PUPIL, (0, 0), ImageChops.multiply(dark, iris))
    canvas.rgb.paste(WHITE, (0, 0), ImageChops.multiply(dot, iris))


def draw(canvas, iris=None):
    ball, pen = canvas.mask()
    canvas.disc(pen, RING_X, RING_Y, (RING_INNER + RING_OUTER) / 2)
    canvas.fill(ball, WHITE)
    if iris is not None:
        draw_iris(canvas, *iris, ball)
    shade, pen = canvas.mask()
    canvas.disc(pen, RING_X, RING_Y, (RING_INNER + RING_OUTER) / 2)
    canvas.disc(pen, SHADE_X, SHADE_Y, SHADE_R, 0)
    canvas.rgb = Image.composite(ImageChops.multiply(canvas.rgb, Image.new("RGB", canvas.rgb.size, SHADE)), canvas.rgb, shade)
    ring, pen = canvas.mask()
    canvas.disc(pen, RING_X, RING_Y, RING_OUTER)
    canvas.disc(pen, RING_X, RING_Y, RING_INNER, 0)
    canvas.fill(ring, GREY)
    draw_banner(canvas)
    return canvas.finish()


def ease(kind, t):
    if kind == "drift":
        return t
    if kind == "roll":
        return 1 - (1 - t) ** 2
    # speeds up gently and slows down gently, the fastest moment just after the middle
    u = t ** 1.12
    return u * u * (3 - 2 * u)


def iris_at(ms):
    ball_r = ROLL_BALL_R if ms <= MOVES[0][0] else BALL_R
    for time, points, kind in MOVES:
        if ms <= time:
            t = ease(kind, ms / time)
            p0, p1, p2, p3 = (np.array(p, float) for p in points)
            at = (1 - t) ** 3 * p0 + 3 * (1 - t) ** 2 * t * p1 + 3 * (1 - t) * t * t * p2 + t ** 3 * p3
            return round(float(at[0]) * 2) / 2, round(float(at[1]) * 2) / 2, ball_r
        ms -= time
    return EYE_X, EYE_Y, BALL_R


def picture(at):
    return soften(draw(Canvas(), at))


def soften(img):
    out = np.asarray(img).copy()
    out[..., 3] = (out[..., 3] * OPACITY).round()
    return Image.fromarray(out, "RGBA")


def with_shadow(img):
    """For clients that draw the action bar without a shadow: the same shadow as Minecraft's text, in the picture."""
    step = SHADOW_SHIFT * TEXELS_PER_GUI
    top = np.asarray(img, float) / 255
    low = np.zeros_like(top)
    low[step:, step:] = top[:-step, :-step]
    a, b = top[..., 3:], low[..., 3:]
    alpha = a + b * (1 - a)
    rgb = (top[..., :3] * a + low[..., :3] / 4 * b * (1 - a)) / np.maximum(alpha, 1e-6)
    return Image.fromarray((np.dstack([rgb, alpha]) * 255).round().astype(np.uint8), "RGBA")


def spacer(width):
    """A transparent row that moves the text by width; the space provider only exists from 1.19."""
    size = width - 1 if width > 0 else 2 - width
    img = Image.new("RGBA", (size, 1))
    img.putpixel((size - 1, 0), (255, 255, 255, 1))
    return img


def write_font(name, pictures):
    folder = ASSETS / "textures/font" / name
    folder.mkdir(parents=True, exist_ok=True)
    columns = 9
    rows = math.ceil(len(pictures) / columns)
    sheet = Image.new("RGBA", (columns * CELL, rows * CELL))
    for i, img in enumerate(pictures):
        sheet.paste(img, (i % columns * CELL, i // columns * CELL))
    sheet.save(folder / "frames.png", optimize=True)
    glyph = CELL // TEXELS_PER_GUI
    advance = int(0.5 + pictures[0].getchannel("A").getbbox()[2] / TEXELS_PER_GUI) + 1
    providers = [{"type": "bitmap", "file": f"viavisuals:font/{name}/frames.png", "ascent": ASCENT, "height": glyph,
                  "chars": ["".join(chr(FIRST_GLYPH + r * columns + c) for c in range(columns)) for r in range(rows)]}]
    for char, width, file in zip(SPACERS, (AHEAD, NET_ADVANCE - AHEAD - advance), ("ahead", "back")):
        spacer(width).save(folder / f"{file}.png")
        providers.append({"type": "bitmap", "file": f"viavisuals:font/{name}/{file}.png", "ascent": -40,
                          "height": 1 if width > 0 else -1, "chars": [chr(char)]})
    (ASSETS / "font" / f"{name}.json").write_text(json.dumps({"providers": providers}, indent=2) + "\n", encoding="utf-8")


def main():
    places, steps = [None], []
    for ms in range(FRAME_MS, sum(move[0] for move in MOVES) + 1, FRAME_MS):
        at = iris_at(ms)
        if at not in places:
            places.append(at)
        steps.append(places.index(at))
    if (EYE_X, EYE_Y, BALL_R) not in places:
        places.append((EYE_X, EYE_Y, BALL_R))
        steps[-1] = len(places) - 1
    assert FIRST_GLYPH + len(places) <= SPACERS[0]
    with ProcessPoolExecutor(6) as pool:
        pictures = list(pool.map(picture, places))
    write_font("logo", pictures)
    write_font("logo_shaded", [with_shadow(img) for img in pictures])
    lang = ASSETS / "lang/en_us.json"
    lang.parent.mkdir(exist_ok=True)
    lang.write_text(json.dumps({"viavisuals.logo": chr(SPACERS[0]) + chr(FIRST_GLYPH) + chr(SPACERS[1])}, indent=2) + "\n", encoding="utf-8")
    (ROOT / "src/main/resources/logo.json").write_text(json.dumps({"frameMillis": FRAME_MS, "steps": steps}) + "\n", encoding="utf-8")
    print(f"{len(pictures)} pictures for {len(steps) * FRAME_MS} ms")


if __name__ == "__main__":
    main()
