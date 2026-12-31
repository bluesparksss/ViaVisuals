#!/usr/bin/env python3
"""
Crosshair attack indicator font (viavisuals:attack_indicator), drawn as a subtitle.

Writes into <out>/assets/viavisuals (default <out> = the plugin's resource-pack-src/overlay):
  font/attack_indicator.json
  textures/font/attack_indicator/steps.png

Geometry (gui px; line y = 5 in the subtitle, which is scaled 2x around (guiWidth/2, guiHeight/2)):
  glyph top = guiHeight/2 + 2 * (5 + 7 - ascent) = guiHeight/2 + 8 with ascent 8
  one texel = 1 gui px (height / cell height = 0.5), sprite in texel row 1 -> guiHeight/2 + 9
  vanilla: guiHeight/2 - 7 + 16

Clients below 1.21.4 always draw the text shadow (2 gui px right and down). From 1.17 the text shader
(rendertype_text.vsh) drops it by its colour. In 1.16 the title is drawn first and nearer, so its nearly
invisible pixels keep the shadow behind them from being drawn. The title is scaled 4x at y = -10:
  mask top = guiHeight/2 + 4 * (-10 + 7 - ascent) = guiHeight/2 + 8 with ascent -5, left = guiWidth/2 - 16
"""
import argparse
import json
from pathlib import Path

from PIL import Image

STEPS = 17
CELL = 16
HEIGHT = 8
ASCENT = 8
SPRITE_ROW = 1
FIRST_GLYPH = 0xE000
SHADOW = 2
MASK = 32
MASK_ASCENT = -5
# the lowest alpha that is not discarded in 1.16
MASKS = {0xE030: 2}
SPACERS = {4: 0xE020, 6: 0xE021, 7: 0xE022}


def plugin_root():
    for base in Path(__file__).resolve().parents:
        for cand in (base, base / "ViaVisuals Plugin"):
            if (cand / "resource-pack-src").is_dir():
                return cand
    raise SystemExit("plugin folder not found, pass --assets and --out")


def sprites(assets):
    gui = assets / "textures" / "gui"
    if (gui / "icons.png").exists():
        icons = Image.open(gui / "icons.png").convert("RGBA")
        return icons.crop((36, 94, 52, 98)), icons.crop((52, 94, 68, 98))
    hud = gui / "sprites" / "hud"
    return (Image.open(hud / "crosshair_attack_indicator_background.png").convert("RGBA"),
            Image.open(hud / "crosshair_attack_indicator_progress.png").convert("RGBA"))


def faded(img, share):
    """Vanilla blends the bar with the world; lower alpha comes closest."""
    out = img.copy()
    out.putalpha(img.getchannel("A").point(lambda a: int(a * share)))
    return out


def atlas(background, progress):
    background, progress = faded(background, 0.35), faded(progress, 0.9)
    out = Image.new("RGBA", (16, CELL * STEPS), (255, 255, 255, 0))
    for step in range(STEPS):
        bar = background.copy()
        if step:
            part = progress.crop((0, 0, step, 4))
            bar.alpha_composite(part)
        out.paste(bar, (0, step * CELL + SPRITE_ROW))
        # keeps the counted glyph width at 16
        out.putpixel((15, step * CELL), (255, 255, 255, 1))
    return out


def shadow_mask(bars, alpha):
    drawn = {(x, y % CELL) for y in range(bars.height) for x in range(bars.width) if bars.getpixel((x, y))[3] > 1}
    out = Image.new("RGBA", (MASK, MASK), (255, 255, 255, 0))
    for x, y in {(x + SHADOW, y + SHADOW) for x, y in drawn} - drawn:
        out.putpixel((x + (MASK - bars.width) // 2, y), (128, 128, 128, alpha))
    out.putpixel((MASK - 1, 0), (255, 255, 255, 1))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--assets", type=Path, help="assets/minecraft of a client (default .vanilla-cache/1.16.5)")
    ap.add_argument("--out", type=Path)
    args = ap.parse_args()
    root = None if args.assets and args.out else plugin_root()
    assets = args.assets or root / ".vanilla-cache" / "1.16.5" / "assets" / "minecraft"
    out = (args.out or root / "resource-pack-src" / "overlay") / "assets" / "viavisuals"

    tex = out / "textures" / "font" / "attack_indicator"
    tex.mkdir(parents=True, exist_ok=True)
    (out / "font").mkdir(parents=True, exist_ok=True)
    bars = atlas(*sprites(assets))
    bars.save(tex / "steps.png")
    providers = [{"type": "bitmap", "file": "viavisuals:font/attack_indicator/steps.png",
                  "ascent": ASCENT, "height": HEIGHT, "chars": [chr(FIRST_GLYPH + s) for s in range(STEPS)]}]
    for code, alpha in MASKS.items():
        shadow_mask(bars, alpha).save(tex / f"mask_{alpha}.png")
        providers.append({"type": "bitmap", "file": f"viavisuals:font/attack_indicator/mask_{alpha}.png",
                          "ascent": MASK_ASCENT, "height": MASK // 4, "chars": [chr(code)]})
    # negative advances: a bitmap glyph of width k + 2 and height -1 advances -k (the space provider needs 1.19)
    for k, code in SPACERS.items():
        img = Image.new("RGBA", (k + 2, 1), (255, 255, 255, 0))
        img.putpixel((k + 1, 0), (255, 255, 255, 1))
        img.save(tex / f"space_n{k}.png")
        providers.append({"type": "bitmap", "file": f"viavisuals:font/attack_indicator/space_n{k}.png",
                          "ascent": -1, "height": -1, "chars": [chr(code)]})
    (out / "font" / "attack_indicator.json").write_text(json.dumps({"providers": providers}, indent=1), encoding="utf-8")
    print(f"wrote {STEPS} glyphs to {out}")


if __name__ == "__main__":
    main()
