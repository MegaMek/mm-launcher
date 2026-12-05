# Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
#
# This file is part of MegaMek Launcher.
#
# MegaMek Launcher is free software: you can redistribute it and/or modify
# it under the terms of the GNU General Public License (GPL),
# version 3 or (at your option) any later version,
# as published by the Free Software Foundation.
#
# MegaMek Launcher is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty
# of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
# See the GNU General Public License for more details.
#
# A copy of the GPL should have been included with this project;
# if not, see <https://www.gnu.org/licenses/>.
#
# NOTICE: The MegaMek organization is a non-profit group of volunteers
# creating free software for the BattleTech community.
#
# MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
# of The Topps Company, Inc. All Rights Reserved.
#
# Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
# InMediaRes Productions, LLC.
#
# MechWarrior Copyright Microsoft Corporation. MegaMek was created under
# Microsoft's "Game Content Usage Rules"
# <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
# affiliated with Microsoft.
#

"""Rebuild the setup bundle theme images from MegaMek suite splash art and the
launcher design tokens (dark palette).

Run from the repository root with: python src/distribution/windows/bundle/generate_art.py
Requires Pillow. Sizes are logical pixels of theme.xml at 100% scale; the art
strips are drawn at 2x so thmutil downscales them sharply on high-DPI screens.
"""

from pathlib import Path

from PIL import Image, ImageDraw, ImageEnhance, ImageOps


ROOT = Path(__file__).resolve().parents[4]
DEST = Path(__file__).resolve().parent / "art"
ARTWORK = ROOT / "artwork" / "setup"

SURFACE_BASE = (0x0E, 0x13, 0x14)
SURFACE_RAISED = (0x1C, 0x24, 0x26)
SURFACE_INPUT = (0x1D, 0x24, 0x26)
INVERSE = (0xF0, 0xF2, 0xEE)
ACCENT = (0x82, 0xE2, 0xCE)
DANGER = (0xF2, 0x77, 0x7A)
BORDER_CONTROL = (0x6B, 0x77, 0x74)
BORDER_SUBTLE = (0x2A, 0x31, 0x33)
BORDER_STRONG = (0xE8, 0xF1, 0xEB)

STRIP = (342, 480)  # 340 of art plus the 2px edge
SCALE = 2
BUTTON = (136, 38)
FRAME_WIDTH = 476
TICK = 10

DEST.mkdir(exist_ok=True)


def save(image: Image.Image, name: str) -> None:
    if name.endswith(".jpg"):
        image.save(DEST / name, format="JPEG", quality=88, optimize=True, progressive=False)
    else:
        image.save(DEST / name, format="PNG", optimize=True)


def mix(a, b, t):
    return tuple(round(x + (y - x) * t) for x, y in zip(a, b))


def strip(source: str, center: float, name: str, edge=ACCENT, failed=False) -> None:
    """A full-height slice of a splash centred at `center` (0-1 across the
    image), with the accent edge on its right."""
    w, h = STRIP[0] * SCALE, STRIP[1] * SCALE
    edge_w = 2 * SCALE
    with Image.open(ARTWORK / source) as image:
        art = image.convert("RGB")
    crop_w = round(art.height * (w - edge_w) / h)
    left = round((art.width - crop_w) * center)
    slice_ = art.crop((left, 0, left + crop_w, art.height)).resize((w - edge_w, h), Image.Resampling.LANCZOS)
    if failed:
        slice_ = ImageEnhance.Brightness(ImageOps.grayscale(slice_).convert("RGB")).enhance(0.5)
    out = Image.new("RGB", (w, h), edge)
    out.paste(slice_, (0, 0))
    save(out, name)


strip("megamek_splash.webp", 0.22, "art-install.jpg")
strip("mml_load.webp", 0.30, "art-progress.jpg")
strip("mekhq_start.webp", 0.62, "art-success.jpg")
strip("mekhq_load.webp", 0.55, "art-modify.jpg")
strip("megamek_splash.webp", 0.22, "art-failure.jpg", edge=DANGER, failed=True)


def frame_edge(bottom: bool) -> Image.Image:
    """Top or bottom of the corner-ticked frame: a subtle rule with strong
    corner ticks, 10px tall so the ticks run down (or up) the sides."""
    image = Image.new("RGB", (FRAME_WIDTH, TICK), SURFACE_BASE)
    draw = ImageDraw.Draw(image)
    y = TICK - 1 if bottom else 0
    draw.line((0, y, FRAME_WIDTH - 1, y), fill=BORDER_SUBTLE)
    for x in (0, FRAME_WIDTH - 2):
        draw.rectangle((x, 0, x + 1, TICK - 1), fill=BORDER_STRONG)
    ty = (TICK - 2, TICK - 1) if bottom else (0, 1)
    draw.rectangle((0, ty[0], TICK - 1, ty[1]), fill=BORDER_STRONG)
    draw.rectangle((FRAME_WIDTH - TICK, ty[0], FRAME_WIDTH - 1, ty[1]), fill=BORDER_STRONG)
    return image


save(frame_edge(False), "frame-top.png")
save(frame_edge(True), "frame-bottom.png")
save(Image.new("RGB", (1, 4), BORDER_SUBTLE), "frame-side.png")

def button(face, edge, ring=None, ticks=None):
    image = Image.new("RGB", BUTTON, face)
    draw = ImageDraw.Draw(image)
    w, h = BUTTON
    draw.rectangle((0, 0, w - 1, h - 1), outline=edge)
    if ring:
        draw.rectangle((1, 1, w - 2, h - 2), outline=ring)
        draw.rectangle((2, 2, w - 3, h - 3), outline=ring)
    if ticks:
        for x0, y0, dx, dy in ((0, 0, 1, 1), (w - 1, 0, -1, 1), (0, h - 1, 1, -1), (w - 1, h - 1, -1, -1)):
            draw.line((x0, y0, x0 + 7 * dx, y0), fill=ticks, width=2)
            draw.line((x0, y0, x0, y0 + 7 * dy), fill=ticks, width=2)
    return image


# Primary: the cream inverse face. Secondary: raised surface with a control edge.
save(button(INVERSE, INVERSE), "primary.png")
save(button((0xFF, 0xFF, 0xFF), (0xFF, 0xFF, 0xFF), ticks=ACCENT), "primary-hover.png")
save(button(mix(INVERSE, SURFACE_BASE, 0.18), mix(INVERSE, SURFACE_BASE, 0.18)), "primary-pressed.png")
save(button(INVERSE, INVERSE, ring=ACCENT), "primary-focus.png")
save(button(SURFACE_RAISED, BORDER_CONTROL), "secondary.png")
save(button(mix(SURFACE_RAISED, (0xFF, 0xFF, 0xFF), 0.06), BORDER_STRONG, ticks=BORDER_STRONG), "secondary-hover.png")
save(button(SURFACE_BASE, BORDER_STRONG), "secondary-pressed.png")
save(button(SURFACE_RAISED, BORDER_CONTROL, ring=ACCENT), "secondary-focus.png")

# thmutil progress bars: column 0 left cap, 1 used, 2 unused, 3 right cap.
bar = Image.new("RGB", (4, 6))
for x, color in enumerate((BORDER_SUBTLE, ACCENT, SURFACE_INPUT, BORDER_SUBTLE)):
    for y in range(6):
        bar.putpixel((x, y), color)
save(bar, "progress.png")
