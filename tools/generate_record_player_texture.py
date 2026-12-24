#!/usr/bin/env python3
"""Рисует HD-текстуры для блочного проигрывателя (без внешних библиотек).

Вдохновлено винтажными деревянными проигрывателями и ламповыми радиолами:
ореховый шкаф, латунные накладки, чёрный винил и тканевый динамик.

Запуск: python3 tools/generate_record_player_texture.py
"""

from __future__ import annotations

import math
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "src/main/resources/assets/customdiscs/textures/block"

DARK = (36, 19, 12)
MID = (94, 48, 24)
LIGHT = (156, 93, 48)
BRASS_DARK = (117, 76, 27)
BRASS = (203, 151, 66)
BRASS_HI = (246, 211, 124)
INK = (11, 14, 16)


def clamp(value: float) -> int:
    return max(0, min(255, int(value)))


def mix(a: tuple[int, int, int], b: tuple[int, int, int], t: float) -> tuple[int, int, int]:
    return tuple(clamp(a[i] + (b[i] - a[i]) * t) for i in range(3))


def noise(x: int, y: int, seed: int) -> float:
    n = (x * 374761393 + y * 668265263 + seed * 1442695041) & 0xFFFFFFFF
    n = ((n ^ (n >> 13)) * 1274126177) & 0xFFFFFFFF
    return ((n ^ (n >> 16)) & 0xFFFFFFFF) / 4294967295.0


def canvas(w: int, h: int, color: tuple[int, int, int] = DARK) -> list[list[tuple[int, int, int]]]:
    return [[color for _ in range(w)] for _ in range(h)]


def put(img: list[list[tuple[int, int, int]]], x: int, y: int, color: tuple[int, int, int]) -> None:
    h, w = len(img), len(img[0])
    if 0 <= x < w and 0 <= y < h:
        img[y][x] = color


def rect(img: list[list[tuple[int, int, int]]], x0: int, y0: int,
         x1: int, y1: int, color: tuple[int, int, int]) -> None:
    for y in range(y0, y1 + 1):
        for x in range(x0, x1 + 1):
            put(img, x, y, color)


def outline(img: list[list[tuple[int, int, int]]], x0: int, y0: int,
            x1: int, y1: int, color: tuple[int, int, int], width: int = 1) -> None:
    for i in range(width):
        rect(img, x0 + i, y0 + i, x1 - i, y0 + i, color)
        rect(img, x0 + i, y1 - i, x1 - i, y1 - i, color)
        rect(img, x0 + i, y0 + i, x0 + i, y1 - i, color)
        rect(img, x1 - i, y0 + i, x1 - i, y1 - i, color)


def disc(img: list[list[tuple[int, int, int]]], cx: float, cy: float, radius: float,
         color: tuple[int, int, int], r_inner: float = 0.0) -> None:
    w, h = len(img[0]), len(img)
    for y in range(h):
        for x in range(w):
            d = math.hypot(x + 0.5 - cx, y + 0.5 - cy)
            if r_inner <= d <= radius:
                put(img, x, y, color)


def line(img: list[list[tuple[int, int, int]]], x0: int, y0: int, x1: int, y1: int,
         color: tuple[int, int, int], width: int = 1) -> None:
    dx, dy = x1 - x0, y1 - y0
    steps = max(abs(dx), abs(dy), 1)
    for i in range(steps + 1):
        x = round(x0 + dx * i / steps)
        y = round(y0 + dy * i / steps)
        r = width // 2
        rect(img, x - r, y - r, x - r + width - 1, y - r + width - 1, color)


def wood(w: int, h: int, seed: int, vertical: bool = False,
         dark: tuple[int, int, int] = DARK, mid: tuple[int, int, int] = MID,
         light: tuple[int, int, int] = LIGHT) -> list[list[tuple[int, int, int]]]:
    img = canvas(w, h)
    for y in range(h):
        for x in range(w):
            u, v = (y, x) if vertical else (x, y)
            wave = math.sin(u * 0.43 + 1.7 * math.sin(v * 0.058 + seed * 0.71)
                            + 0.28 * math.sin(v * 0.13 + seed))
            fine = math.sin(u * 2.1 + v * 0.09 + seed)
            n = noise(x, y, seed) - 0.5
            t = 0.50 + 0.23 * wave + 0.06 * fine + 0.10 * n
            seam = v % 16
            if seam == 0:
                t *= 0.58
            elif seam == 1:
                t = min(1.0, t + 0.10)
            joint = (28 + (v // 16) * 19 + seed * 7) % 48
            if (u % 48) == joint % 48:
                t *= 0.66
            base = dark if t < 0.5 else mid
            other = mid if t < 0.5 else light
            k = t * 2 if t < 0.5 else (t - 0.5) * 2
            img[y][x] = mix(base, other, max(0.0, min(1.0, k)))
    return img


def brass(w: int, h: int, seed: int) -> list[list[tuple[int, int, int]]]:
    img = canvas(w, h)
    for y in range(h):
        for x in range(w):
            t = 0.46 + 0.18 * math.sin((x + y * 0.35) * 0.41 + seed)
            t += 0.14 * (noise(x // 2, y, seed) - 0.5)
            t = max(0.0, min(1.0, t))
            img[y][x] = mix(BRASS_DARK, BRASS_HI, t) if t > 0.35 else mix(brass_shadow(), BRASS, t / 0.35)
    return img


def brass_shadow() -> tuple[int, int, int]:
    return (73, 46, 19)


def add_frame(img: list[list[tuple[int, int, int]]], inset: int = 2) -> None:
    h, w = len(img), len(img[0])
    outline(img, inset, inset, w - 1 - inset, h - 1 - inset, BRASS_DARK, 3)
    outline(img, inset + 2, inset + 2, w - 3 - inset, h - 3 - inset, BRASS, 1)
    outline(img, inset + 5, inset + 5, w - 6 - inset, h - 6 - inset, BRASS_DARK, 1)


def front_texture() -> list[list[tuple[int, int, int]]]:
    img = wood(128, 64, 4)
    add_frame(img, 2)

    # Тёплое окно VU-индикатора.
    rect(img, 11, 11, 56, 43, (5, 20, 25))
    rect(img, 13, 13, 54, 41, (8, 39, 45))
    outline(img, 10, 10, 57, 44, BRASS_DARK, 2)
    outline(img, 11, 11, 56, 43, BRASS, 1)
    for i in range(9):
        x = 16 + i * 4
        bar_h = 4 + ((i * 7 + 3) % 15)
        color = mix((50, 160, 161), (231, 180, 88), i / 10.0)
        rect(img, x, 39 - bar_h, x + 2, 39, color)
    line(img, 33, 38, 49, 17, (250, 220, 143), 2)
    disc(img, 33, 38, 2.4, INK)
    disc(img, 33, 38, 1.2, BRASS_HI)
    rect(img, 15, 15, 22, 16, (78, 224, 209))
    rect(img, 15, 18, 19, 19, (64, 120, 122))

    # Круглый тканевый динамик в латунном ободе.
    cx, cy = 99, 32
    for y in range(64):
        for x in range(128):
            d = math.hypot(x + 0.5 - cx, y + 0.5 - cy)
            if d <= 26:
                if d > 23.3:
                    c = BRASS_HI if ((x + y) // 5) % 2 == 0 else BRASS
                elif d > 21.2:
                    c = BRASS_DARK
                else:
                    wave = 0.5 + 0.5 * math.sin((x * 0.85 + y * 0.52))
                    c = mix((24, 20, 17), (77, 55, 35), wave * 0.65 + (1 - d / 23.0) * 0.2)
                    if (y + 1) % 4 == 0 or (x + y) % 5 == 0:
                        c = mix(c, (15, 13, 12), 0.45)
                    if d > 17:
                        c = mix(c, (16, 13, 12), 0.35)
                img[y][x] = c
    disc(img, cx, cy, 3.0, BRASS_DARK)
    disc(img, cx, cy, 1.8, BRASS_HI)
    outline(img, 86, 20, 111, 44, (53, 34, 18), 1)

    # Латунные ручки слева снизу.
    for kx in (19, 39):
        disc(img, kx, 52, 5.8, BRASS_DARK)
        disc(img, kx, 52, 4.7, BRASS)
        disc(img, kx, 52, 2.0, (65, 40, 20))
        rect(img, kx - 1, 48, kx, 49, BRASS_HI)
        line(img, kx, 50, kx, 53, INK, 1)
    # Красный светодиод и маленький переключатель.
    disc(img, 57, 51, 2.4, (72, 20, 20))
    disc(img, 57, 51, 1.5, (235, 88, 73))
    rect(img, 60, 49, 66, 52, (43, 30, 21))
    rect(img, 60, 49, 64, 50, BRASS)
    return img


def top_texture() -> list[list[tuple[int, int, int]]]:
    img = wood(128, 128, 8)
    add_frame(img, 2)
    outline(img, 9, 9, 118, 118, (55, 35, 19), 1)
    outline(img, 10, 10, 117, 117, BRASS_DARK, 1)
    # Угловые латунные накладки.
    for x0, y0, sx, sy in ((9, 9, 1, 1), (118, 9, -1, 1), (9, 118, 1, -1), (118, 118, -1, -1)):
        for i in range(10):
            for j in range(10 - i):
                put(img, x0 + i * sx, y0 + j * sy, BRASS if (i + j) % 3 else BRASS_HI)
    # Табличка сбоку от вертушки.
    rect(img, 86, 94, 116, 111, (39, 26, 17))
    outline(img, 85, 93, 117, 112, BRASS_DARK, 1)
    for i in range(5):
        rect(img, 89 + i * 5, 99 + (i % 2), 91 + i * 5, 104 + (i % 2), BRASS)
    for i in range(10):
        rect(img, 88 + i * 2, 107, 89 + i * 2, 107, (78, 58, 37))
    return img


def side_texture(seed: int = 14) -> list[list[tuple[int, int, int]]]:
    img = wood(64, 64, seed, vertical=True)
    add_frame(img, 2)
    # Утопленная ручка на боку.
    rect(img, 18, 24, 47, 38, (30, 17, 11))
    outline(img, 17, 23, 48, 39, BRASS_DARK, 2)
    rect(img, 21, 27, 44, 35, (18, 12, 10))
    rect(img, 23, 29, 42, 30, (64, 43, 23))
    for sx, sy in ((8, 8), (55, 8), (8, 55), (55, 55)):
        disc(img, sx, sy, 2.4, BRASS_DARK)
        disc(img, sx, sy, 1.3, BRASS_HI)
    return img


def back_texture() -> list[list[tuple[int, int, int]]]:
    img = wood(64, 64, 21, vertical=True)
    add_frame(img, 2)
    for y in (16, 23, 30):
        rect(img, 14, y, 50, y + 3, (15, 12, 11))
        rect(img, 15, y + 1, 49, y + 1, (48, 31, 20))
        outline(img, 13, y - 1, 51, y + 4, BRASS_DARK, 1)
    rect(img, 16, 43, 48, 55, (40, 27, 19))
    outline(img, 15, 42, 49, 56, BRASS_DARK, 2)
    for i in range(8):
        rect(img, 19 + i * 3, 46, 20 + i * 3, 51 - (i % 2) * 2, BRASS)
    for sx, sy in ((8, 8), (55, 8), (8, 55), (55, 55)):
        disc(img, sx, sy, 2.0, BRASS_DARK)
        disc(img, sx, sy, 1.0, BRASS_HI)
    return img


def bottom_texture() -> list[list[tuple[int, int, int]]]:
    img = wood(64, 64, 31)
    rect(img, 0, 0, 63, 63, (29, 21, 17))
    outline(img, 2, 2, 61, 61, (57, 38, 25), 2)
    for cx, cy in ((12, 12), (52, 12), (12, 52), (52, 52)):
        disc(img, cx, cy, 8.0, (21, 17, 15))
        disc(img, cx, cy, 3.0, (65, 44, 24))
        disc(img, cx, cy, 1.5, BRASS_DARK)
    for i in range(4):
        rect(img, 24, 20 + i * 6, 40, 22 + i * 6, (38, 25, 18))
    return img


def vinyl_texture() -> list[list[tuple[int, int, int]]]:
    img = canvas(64, 64, (24, 20, 18))
    # Небольшая деревянная рамка-плинт с латунными винтами.
    outline(img, 1, 1, 62, 62, (66, 45, 26), 1)
    for sx, sy in ((4, 4), (59, 4), (4, 59), (59, 59)):
        disc(img, sx, sy, 1.6, BRASS_DARK)
        disc(img, sx, sy, 0.8, BRASS_HI)
    cx = cy = 32.0
    for y in range(64):
        for x in range(64):
            d = math.hypot(x + 0.5 - cx, y + 0.5 - cy)
            if d <= 30.0:
                if d > 29.1:
                    img[y][x] = BRASS
                elif d > 10.6:
                    groove = 0.5 + 0.5 * math.sin(d * 4.35)
                    glint = max(0.0, 1.0 - abs((x - 20) + (y - 20) * 0.35) / 19.0)
                    glint *= 1.0 if y < 33 else 0.4
                    base = 11 + groove * 10 + glint * 28
                    img[y][x] = (clamp(base), clamp(base + 1), clamp(base + 4))
                elif d > 9.6:
                    img[y][x] = BRASS_HI
                elif d > 3.0:
                    angle = math.atan2(y - 32, x - 32)
                    c = mix((38, 159, 155), (182, 118, 39), (math.sin(angle * 3) + 1) * 0.25)
                    if d > 7.4:
                        c = mix(c, (237, 214, 145), 0.45)
                    img[y][x] = c
                elif d > 1.1:
                    img[y][x] = (20, 17, 15)
                else:
                    img[y][x] = (4, 4, 5)
    return img


def frame_texture() -> list[list[tuple[int, int, int]]]:
    img = wood(64, 64, 13)
    outline(img, 0, 0, 63, 63, (64, 39, 20), 2)
    outline(img, 3, 3, 60, 60, BRASS, 2)
    outline(img, 6, 6, 57, 57, BRASS_DARK, 1)
    outline(img, 10, 10, 53, 53, (104, 58, 27), 1)
    for x in range(15, 50, 5):
        put(img, x, 5, BRASS_HI)
        put(img, x, 58, BRASS_HI)
    for y in range(15, 50, 5):
        put(img, 5, y, BRASS_HI)
        put(img, 58, y, BRASS_HI)
    return img


def png_chunk(kind: bytes, payload: bytes) -> bytes:
    crc = zlib.crc32(kind + payload) & 0xFFFFFFFF
    return struct.pack(">I", len(payload)) + kind + payload + struct.pack(">I", crc)


def save(name: str, img: list[list[tuple[int, int, int]]]) -> None:
    h, w = len(img), len(img[0])
    raw = bytearray()
    for row in img:
        raw.append(0)
        for r, g, b in row:
            raw.extend((r, g, b, 255))
    header = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    png = (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", header)
           + png_chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + png_chunk(b"IEND", b""))
    OUT.mkdir(parents=True, exist_ok=True)
    path = OUT / name
    path.write_bytes(png)
    print(f"Wrote {path.relative_to(ROOT)} ({w}x{h}, {len(png)} bytes)")


def main() -> None:
    save("record_player_front.png", front_texture())
    save("record_player_top.png", top_texture())
    save("record_player_side.png", side_texture())
    save("record_player_back.png", back_texture())
    save("record_player_bottom.png", bottom_texture())
    save("record_player_vinyl.png", vinyl_texture())
    save("record_player_gold.png", brass(32, 32, 9))
    save("record_player_frame.png", frame_texture())


if __name__ == "__main__":
    main()
