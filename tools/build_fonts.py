#!/usr/bin/env python3
"""Cut the app's fonts from the originals in tools/fonts.

JavaFX can't use variable fonts, weights between regular and bold, or letter
spacing, so each becomes a font family of its own. Needs `pip install fonttools`.
"""

from pathlib import Path

from fontTools.pens.recordingPen import DecomposingRecordingPen
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.ttGlyphPen import TTGlyphPen
from fontTools.subset import Options, Subsetter
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / "tools/fonts"
TARGET = ROOT / "desktop/src/main/resources/fonts"

# family: (optical size, weight, letter spacing in em)
INTER = {
    "Inter": (14, 400, 0),
    "Inter Medium": (14, 500, 0),
    "Inter SemiBold": (14, 600, 0),
    "Inter Display": (32, 600, -0.015),
    "Inter Caps": (14, 600, 0.05),
}
# Latin, Greek, punctuation, superscripts, arrows and mathematical signs.
CHARACTERS = [
    *range(0x20, 0x250),
    *range(0x370, 0x400),
    *range(0x2000, 0x2300),
    0x2713,
]
SUPERSCRIPT_MINUS = 0x207B


def rename(font: TTFont, family: str) -> None:
    names = font["name"]
    names.names = [n for n in names.names if n.nameID not in (3, 16, 17, 21, 22, 25)]
    for name_id, text in {
        1: family,
        2: "Regular",
        3: f"{family}; Near Miss",
        4: family,
        6: family.replace(" ", "") + "-Regular",
    }.items():
        names.setName(text, name_id, 3, 1, 0x409)


def subset(font: TTFont) -> None:
    options = Options()
    options.layout_features = ["kern", "mark", "mkmk", "ccmp", "calt"]
    options.name_IDs = ["*"]
    options.notdef_outline = True
    subsetter = Subsetter(options)
    subsetter.populate(unicodes=CHARACTERS)
    subsetter.subset(font)


def track(font: TTFont, em: float) -> None:
    extra = round(em * font["head"].unitsPerEm)
    advances = font["hmtx"].metrics
    for glyph, (width, bearing) in advances.items():
        if width:
            advances[glyph] = (width + extra, bearing)


def add_superscript_minus(font: TTFont) -> None:
    """JetBrains Mono has superscript digits but no minus, as in 10⁻⁴."""
    glyphs, cmap = font.getGlyphSet(), font.getBestCmap()
    table = font["glyf"]
    digit, minus = table[cmap[0x2074]], table[cmap[0x2212]]
    scale = 0.7
    middle = (digit.yMin + digit.yMax) / 2
    up = middle - scale * (minus.yMin + minus.yMax) / 2
    # Narrower than the other characters, so that it stays close to its digit.
    width = 400
    left = (width - scale * (minus.xMin + minus.xMax)) / 2
    outline = DecomposingRecordingPen(glyphs)
    glyphs[cmap[0x2212]].draw(outline)
    pen = TTGlyphPen(None)
    outline.replay(TransformPen(pen, (scale, 0, 0, scale, left, up)))
    name = "minus.superior"
    font.setGlyphOrder([*font.getGlyphOrder(), name])
    table[name] = pen.glyph()
    table[name].recalcBounds(table)
    font["hmtx"][name] = (width, table[name].xMin)
    for encoding in font["cmap"].tables:
        if encoding.isUnicode():
            encoding.cmap[SUPERSCRIPT_MINUS] = name


def main() -> None:
    TARGET.mkdir(parents=True, exist_ok=True)
    for family, (size, weight, spacing) in INTER.items():
        font = instantiateVariableFont(
            TTFont(SOURCES / "Inter.ttf"), {"opsz": size, "wght": weight}
        )
        subset(font)
        track(font, spacing)
        rename(font, family)
        font.save(TARGET / f"{family.replace(' ', '')}.ttf")
    mono = TTFont(SOURCES / "JetBrainsMono.ttf")
    for hinting in ("fpgm", "prep", "cvt ", "gasp"):  # made for the original glyphs only
        if hinting in mono:
            del mono[hinting]
    for glyph in mono["glyf"].glyphs.values():
        glyph.removeHinting()
    add_superscript_minus(mono)
    subset(mono)
    rename(mono, "JetBrains Mono")
    mono.save(TARGET / "JetBrainsMono.ttf")


if __name__ == "__main__":
    main()
