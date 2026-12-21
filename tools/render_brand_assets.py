"""Render Lingxu's editable SVG into desktop assets and a local brand sheet.

Run with the project Python: .venv/Scripts/python.exe tools/render_brand_assets.py
Only Pillow is required. The intentionally small SVG uses absolute M/L/C/Q/Z paths.
Android vectors mirror assets/brand/lingxu.svg in a 108-unit viewport.
"""
from __future__ import annotations

import re
from pathlib import Path
import xml.etree.ElementTree as ET

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[1]
NS = {"s": "http://www.w3.org/2000/svg"}


def polygon(path: str) -> list[tuple[float, float]]:
    tokens = re.findall(r"[MLCQZ]|-?\d+(?:\.\d+)?", path)
    points: list[tuple[float, float]] = []
    cursor = 0
    while cursor < len(tokens):
        command = tokens[cursor]
        cursor += 1
        count = {"M": 2, "L": 2, "C": 6, "Q": 4, "Z": 0}[command]
        values = list(map(float, tokens[cursor:cursor + count]))
        cursor += count
        if command in ("M", "L"):
            points.append((values[0], values[1]))
        elif command in ("C", "Q"):
            start = points[-1]
            for step in range(1, 33):
                t = step / 32
                u = 1 - t
                if command == "C":
                    point = tuple(u**3 * start[k] + 3*u*u*t*values[k]
                                  + 3*u*t*t*values[k+2] + t**3*values[k+4]
                                  for k in (0, 1))
                else:
                    point = tuple(u*u*start[k] + 2*u*t*values[k] + t*t*values[k+2]
                                  for k in (0, 1))
                points.append(point)
    return points


def icon(size: int, *, shape: str = "rounded", monochrome: bool = False) -> Image.Image:
    svg = ET.parse(ROOT / "assets/brand/lingxu.svg").getroot()
    scale = size * 4 / 108
    edge = size * 4
    canvas = Image.new("RGBA", (edge, edge))
    draw = ImageDraw.Draw(canvas)
    stops = [node.attrib["stop-color"] for node in svg.findall("s:defs/s:linearGradient/s:stop", NS)]
    colors = [tuple(bytes.fromhex(value.lstrip("#"))) for value in stops]
    for y in range(edge):
        t = y / max(1, edge - 1)
        color = tuple(round(a*(1-t) + b*t) for a, b in zip(*colors))
        draw.line((0, y, edge, y), fill="#E1E8DD" if monochrome else color)
    for path in svg.findall("s:g/s:path", NS):
        draw.polygon([(x*scale, y*scale) for x, y in polygon(path.attrib["d"])],
                     fill="#245046" if monochrome else path.attrib["fill"])
    mask = Image.new("L", (edge, edge))
    md = ImageDraw.Draw(mask)
    if shape == "circle":
        md.ellipse((0, 0, edge-1, edge-1), fill=255)
    else:
        md.rounded_rectangle((0, 0, edge-1, edge-1), radius=25*scale, fill=255)
    canvas.putalpha(mask)
    return canvas.resize((size, size), Image.Resampling.LANCZOS)


def font(size: int, *, chinese: bool = False) -> ImageFont.FreeTypeFont:
    candidates = (["C:/Windows/Fonts/msyh.ttc", "C:/Windows/Fonts/simhei.ttf"] if chinese else
                  ["C:/Windows/Fonts/segoeui.ttf", "C:/Windows/Fonts/arial.ttf"])
    for filename in candidates:
        if Path(filename).is_file():
            return ImageFont.truetype(filename, size)
    return ImageFont.load_default(size=size)


def brand_sheet() -> Image.Image:
    sheet = Image.new("RGB", (1440, 900), "#F5F1E8")
    d = ImageDraw.Draw(sheet)
    d.text((84, 65), "L I N G X U  /  0 1", font=font(17), fill="#667970")
    shadow = Image.new("RGBA", sheet.size)
    ImageDraw.Draw(shadow).rounded_rectangle((98, 199, 430, 531), radius=80, fill=(16, 47, 43, 36))
    sheet.paste(shadow.filter(ImageFilter.GaussianBlur(27)), (0, 0), shadow.filter(ImageFilter.GaussianBlur(27)))
    sheet.paste(icon(336), (96, 176), icon(336))
    d.text((500, 180), "聆序", font=font(94, chinese=True), fill="#163C35")
    d.text((507, 305), "L I N G X U", font=font(25), fill="#667970")
    d.text((505, 389), "记录，让日常有序。", font=font(32, chinese=True), fill="#163C35")
    d.text((505, 451), "录音  /  笔记  /  课表  /  待办", font=font(21, chinese=True), fill="#667970")
    d.line((84, 600, 1356, 600), fill="#D5DACF", width=1)
    d.text((84, 643), "一页收拢，一页展开。", font=font(25, chinese=True), fill="#163C35")
    d.text((84, 692), "两片纸页与一角暖金，留住所闻，也为下一步留白。", font=font(19, chinese=True), fill="#667970")
    for x, size, shape, mono in [(900, 80, "rounded", False), (1024, 80, "circle", False), (1148, 80, "rounded", True)]:
        small = icon(size, shape=shape, monochrome=mono)
        sheet.paste(small, (x, 644), small)
    for x, label in [(900, "STANDARD"), (1024, "ROUND"), (1148, "THEMED")]:
        d.text((x, 745), label, font=font(12), fill="#667970")
    d.text((84, 819), "聆序 · 个人工作台", font=font(15, chinese=True), fill="#667970")
    return sheet


def main() -> None:
    rendered = icon(1024)
    rendered.save(ROOT / "assets/app_icon.png", optimize=True)
    rendered.save(ROOT / "assets/app.ico", sizes=[(n, n) for n in (16, 20, 24, 32, 40, 48, 64, 96, 128, 256)])
    brand_sheet().save(ROOT / "assets/brand/lingxu-brand-sheet.png", optimize=True)
    print("Rendered assets/app_icon.png, assets/app.ico, assets/brand/lingxu-brand-sheet.png")


if __name__ == "__main__":
    main()
