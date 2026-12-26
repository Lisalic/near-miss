#!/usr/bin/env python3
"""Draw the app icon and write it in the formats that each system needs."""

import math
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ICONS = ROOT / "tools/icons"
WINDOW_ICON = ROOT / "desktop/src/main/resources/near-miss.png"

CLEAR = (0, 0, 0, 0)
BACKGROUND = (9, 9, 11, 255)
GLOBE = (112, 112, 123, 255)
ORBIT = (250, 250, 250, 255)

TILT = 0.48
ICNS_SIZES = {
    b"ic11": 32,
    b"ic12": 64,
    b"ic07": 128,
    b"ic08": 256,
    b"ic13": 256,
    b"ic09": 512,
    b"ic14": 512,
    b"ic10": 1024,
}
ICO_SIZES = (16, 24, 32, 48, 64, 128, 256)


def on_ellipse(x: float, y: float, a: float, b: float, width: float) -> bool:
    return abs(math.hypot(x / a, y / b) - 1) < width


def color(x: float, y: float, pixel: float) -> tuple[int, int, int, int]:
    """The color at a point; the icon spans -0.5 to 0.5 in both directions."""
    corner_x, corner_y = abs(x) - 0.34, abs(y) - 0.34
    if corner_x > 0 and corner_y > 0 and math.hypot(corner_x, corner_y) > 0.14:
        return CLEAR
    u = math.cos(TILT) * x + math.sin(TILT) * y
    v = math.cos(TILT) * y - math.sin(TILT) * x
    if on_ellipse(u, v, 0.37, 0.13, max(0.018, 1.2 * pixel)):
        return ORBIT
    if math.hypot(x - 0.303, y - 0.149) < 0.031:  # the satellite
        return ORBIT
    outline = abs(math.hypot(x, y) - 0.235) < max(0.004, 0.9 * pixel)
    meridian = on_ellipse(x, y, 0.11, 0.235, max(0.02, 1.2 * pixel))
    equator = abs(y) < max(0.003, 0.7 * pixel) and abs(x) < 0.235
    return GLOBE if outline or meridian or equator else BACKGROUND


def png(size: int) -> bytes:
    rows = bytearray()
    for j in range(size):
        rows.append(0)
        for i in range(size):
            rows.extend(color((i + 0.5) / size - 0.5, (j + 0.5) / size - 0.5, 1 / size))

    def chunk(kind: bytes, data: bytes) -> bytes:
        checksum = zlib.crc32(kind + data)
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", checksum)

    header = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", header)
        + chunk(b"IDAT", zlib.compress(bytes(rows), 9))
        + chunk(b"IEND", b"")
    )


def icns(images: dict[int, bytes]) -> bytes:
    entries = b"".join(
        kind + struct.pack(">I", len(images[size]) + 8) + images[size]
        for kind, size in ICNS_SIZES.items()
    )
    return b"icns" + struct.pack(">I", len(entries) + 8) + entries


def ico(images: dict[int, bytes]) -> bytes:
    offset = 6 + 16 * len(ICO_SIZES)
    directory, body = b"", b""
    for size in ICO_SIZES:
        side = size % 256  # 0 stands for 256
        directory += struct.pack(
            "<BBBBHHII", side, side, 0, 0, 1, 32, len(images[size]), offset + len(body)
        )
        body += images[size]
    return struct.pack("<HHH", 0, 1, len(ICO_SIZES)) + directory + body


def main() -> None:
    images = {n: png(n) for n in sorted({*ICNS_SIZES.values(), *ICO_SIZES})}
    ICONS.mkdir(exist_ok=True)
    (ICONS / "near-miss.icns").write_bytes(icns(images))
    (ICONS / "near-miss.ico").write_bytes(ico(images))
    WINDOW_ICON.write_bytes(images[256])


if __name__ == "__main__":
    main()
