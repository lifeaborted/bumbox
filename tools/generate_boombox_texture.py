#!/usr/bin/env python3
"""Генерирует 16x16 RGBA-текстуру бумбокса без внешних библиотек.

Запуск: python3 tools/generate_boombox_texture.py
Результат: src/main/resources/assets/customdiscs/textures/item/boombox.png
"""

from __future__ import annotations

import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "src/main/resources/assets/customdiscs/textures/item/boombox.png"
SIZE = 16


def rgba(hex_value: str) -> tuple[int, int, int, int]:
    value = hex_value.lstrip("#")
    return (int(value[0:2], 16), int(value[2:4], 16), int(value[4:6], 16), 255)


OUTLINE = rgba("07131d")
BODY = rgba("193847")
BODY_HI = rgba("2d6470")
PANEL = rgba("102835")
SPEAKER = rgba("0b1a26")
RING = rgba("426277")
CONE = rgba("2ba4a0")
ACCENT = rgba("4fe0d1")
GOLD = rgba("e2b85a")
RED = rgba("d7555e")
HANDLE = rgba("8399a8")
HANDLE_DARK = rgba("31495c")
FOOT = rgba("1b2d3b")


def draw_boombox() -> list[list[tuple[int, int, int, int]]]:
    pixels = [[(0, 0, 0, 0) for _ in range(SIZE)] for _ in range(SIZE)]

    def put(x: int, y: int, color: tuple[int, int, int, int]) -> None:
        if 0 <= x < SIZE and 0 <= y < SIZE:
            pixels[y][x] = color

    def rect(x0: int, y0: int, x1: int, y1: int, color: tuple[int, int, int, int]) -> None:
        for yy in range(y0, y1 + 1):
            for xx in range(x0, x1 + 1):
                put(xx, yy, color)

    # Ручка: тёмный контур, светлая дужка и боковины.
    rect(4, 1, 11, 1, OUTLINE)
    rect(4, 2, 11, 2, HANDLE)
    rect(4, 3, 4, 5, OUTLINE)
    rect(11, 3, 11, 5, OUTLINE)
    put(5, 2, HANDLE_DARK)
    put(10, 2, HANDLE_DARK)

    # Антенна.
    put(14, 4, HANDLE_DARK)
    put(15, 3, GOLD)
    put(15, 2, GOLD)
    put(15, 1, ACCENT)

    # Корпус.
    rect(1, 5, 14, 14, OUTLINE)
    rect(2, 6, 13, 13, BODY)
    rect(2, 6, 13, 6, BODY_HI)
    rect(2, 7, 2, 12, BODY_HI)
    rect(13, 7, 13, 13, PANEL)
    rect(2, 13, 13, 13, PANEL)

    # Верхние кнопки: запись/питание/индикатор.
    put(6, 6, RED)
    put(7, 6, GOLD)
    put(8, 6, ACCENT)
    put(9, 6, PANEL)

    # Левый и правый динамики.
    for base_x in (2, 9):
        rect(base_x, 8, base_x + 4, 8, OUTLINE)
        rect(base_x, 12, base_x + 4, 12, OUTLINE)
        rect(base_x, 8, base_x, 12, OUTLINE)
        rect(base_x + 4, 8, base_x + 4, 12, OUTLINE)
        rect(base_x + 1, 8, base_x + 3, 8, RING)
        rect(base_x + 1, 12, base_x + 3, 12, RING)
        rect(base_x, 9, base_x, 11, RING)
        rect(base_x + 4, 9, base_x + 4, 11, RING)
        rect(base_x + 1, 9, base_x + 3, 11, SPEAKER)
        put(base_x + 2, 10, CONE)
        put(base_x + 2, 9, RING)
        put(base_x + 2, 11, RING)

    # Кассетный отсек по центру.
    rect(7, 8, 8, 11, PANEL)
    rect(7, 9, 8, 10, BODY_HI)
    put(7, 9, ACCENT)
    put(8, 9, ACCENT)
    put(7, 10, RING)
    put(8, 10, RING)

    # Индикатор и ножки.
    put(4, 14, FOOT)
    put(11, 14, FOOT)
    put(2, 15, FOOT)
    put(3, 15, FOOT)
    put(12, 15, FOOT)
    put(13, 15, FOOT)

    return pixels


def png_chunk(kind: bytes, payload: bytes) -> bytes:
    crc = zlib.crc32(kind + payload) & 0xFFFFFFFF
    return struct.pack(">I", len(payload)) + kind + payload + struct.pack(">I", crc)


def main() -> None:
    pixels = draw_boombox()
    raw = bytearray()
    for row in pixels:
        raw.append(0)
        for red, green, blue, alpha in row:
            raw.extend((red, green, blue, alpha))
    header = struct.pack(">IIBBBBB", SIZE, SIZE, 8, 6, 0, 0, 0)
    png = (
        b"\x89PNG\r\n\x1a\n"
        + png_chunk(b"IHDR", header)
        + png_chunk(b"IDAT", zlib.compress(bytes(raw), 9))
        + png_chunk(b"IEND", b"")
    )
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_bytes(png)
    print(f"Wrote {OUT} ({SIZE}x{SIZE}, {len(png)} bytes)")


if __name__ == "__main__":
    main()
