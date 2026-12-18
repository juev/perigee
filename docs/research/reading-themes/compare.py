"""Run with uv run --no-project --with pillow python compare.py."""
import csv
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

OUT = Path(__file__).resolve().parent
FONTS = OUT.parents[2] / "engine/src/main/assets/crengine/fonts"
SCHEMES = {
    "Day": ("000000", "FFFFFF"),
    "Sepia": ("644D32", "F0DEC7"),
    "Night": ("C8C8C8", "1E1E1E"),
    "OLED": ("FFFFFF", "000000"),
    "Paper": ("33312D", "FAF9F5"),
    "Soft": ("4A4A4A", "EBEBEB"),
    "Slate": ("2C3440", "EEF1F4"),
    "RW Sepia": ("3A332A", "F8F2E3"),
    "PSL page": ("4A2413", "F8E3CB"),
    "PSL swatch": ("8A3B0F", "F8E3CB"),
    "RW Night": ("D8C3A0", "000000"),
    "RW Ink": ("000000", "FFFFFF"),
}
MARKS = {"yellow": "FFE066", "green": "9BE38A", "blue": "8FC8FF", "pink": "FFA8C5"}


def rgb(s):
    return tuple(bytes.fromhex(s))


def luminance(color):
    def linear(channel):
        x = channel / 255
        return x / 12.92 if x <= .04045 else ((x + .055) / 1.055) ** 2.4
    return sum(linear(x) * w for x, w in zip(color, (.2126, .7152, .0722)))


def contrast(a, b):
    low, high = sorted(map(luminance, (a, b)))
    return (high + .05) / (low + .05)


def colors(name):
    ink, paper = map(rgb, SCHEMES[name])
    dark = sum(c*w for c, w in zip(paper, (299, 587, 114))) < 128000
    # engine_jni.cpp maps the mean channel to the page gradient, then restores hue.
    link = rgb("0000EE")
    grey = sum(link) // 3
    mapped = tuple(max(0, min(255, i + int((p-i)*grey/255) + c-grey))
                   for i, p, c in zip(ink, paper, link))
    pairs = {"text": (ink, paper), "css link": (mapped, paper)}
    for key, tint in {**MARKS, "selection": "3D8BFD"}.items():
        def paint(base):
            if key != "selection" and not dark:
                return tuple(round(x*y/255) for x, y in zip(base, rgb(tint)))
            alpha = 85 if key == "selection" else 102
            return tuple(round((x*(255-alpha) + y*alpha)/255) for x, y in zip(base, rgb(tint)))
        pairs[key] = paint(ink), paint(paper)
    return pairs


def font(size, bold=False):
    return ImageFont.truetype(str(FONTS / ("PTSerif-Bold.ttf" if bold else "PTSerif-Regular.ttf")), size)


def page(name):
    pairs = colors(name)
    ink, paper = pairs["text"]
    im = Image.new("RGB", (640, 800), paper)
    draw = ImageDraw.Draw(im)
    draw.text((48, 42), name, font=font(25, True), fill=ink)
    draw.text((590, 42), f"{contrast(ink, paper):.2f}:1", anchor="ra", font=font(25), fill=ink)
    draw.text((48, 111), "У старой пристани", font=font(46, True), fill=ink)
    body = font(32)
    for n, line in enumerate([
        [("Ещё до рассвета мы вышли", "text")],
        [("на берег", "yellow"), (". За рекой горели", "text")],
        [("два окна", "green"), (" и ", "text"), ("красный огонь", "blue"), (".", "text")],
        [("На ", "text"), ("старой карте", "link"), (" пристань", "text")],
        [("была ", "text"), ("чуть севернее", "pink"), ("¹.", "text")],
        [("Я раскрыл ", "text"), ("судовой журнал", "css link")],
        [("и прочёл ", "text"), ("первую запись", "selection"), (".", "text")],
    ]):
        x, y = 48, 229 + n * 49
        for text, key in line:
            fg, bg = pairs["text" if key == "link" else key]
            end = x + round(body.getlength(text))
            assert end <= 600
            if bg != paper:
                draw.rectangle((x, y-32, end-1, y+10), fill=bg)
            draw.text((x, y), text, anchor="ls", font=body, fill=fg)
            if key in ("link", "css link"):
                draw.line((x, y+5, end-1, y+5), fill=fg, width=2)
            x = end
    draw.line((48, 640, 217, 640), fill=ink, width=2)
    draw.text((48, 662), "1. Весной пристань перенесли ниже", font=font(26), fill=ink)
    draw.text((48, 698), "по течению, за излучину реки.", font=font(26), fill=ink)
    return im


if __name__ == "__main__":
    assert contrast(rgb("FFFFFF"), rgb("000000")) == 21
    assert colors("Day")["css link"][0] == rgb("0000EE")
    assert colors("OLED")["yellow"][1] == (102, 90, 41)
    order = ["Day", "Paper", "Soft", "Slate", "RW Sepia", "Sepia", "PSL page", "PSL swatch",
             "Night", "RW Night", "OLED", "RW Ink"]
    assert set(order) == SCHEMES.keys()
    sheet = Image.new("RGB", (2560, 2400), "#363636")
    with (OUT / "contrast.csv").open("w", newline="") as f:
        rows = csv.writer(f, lineterminator="\n")
        rows.writerow(["scheme", "sample", "ink", "background", "text_contrast", "background_vs_page"])
        for index, name in enumerate(order):
            tile = page(name)
            sheet.paste(tile, (640*(index % 4), 800*(index // 4)))
            for key, (fg, bg) in colors(name).items():
                rows.writerow([name, key, bytes(fg).hex(), bytes(bg).hex(), f"{contrast(fg,bg):.2f}",
                               f"{contrast(bg, rgb(SCHEMES[name][1])):.2f}"])
    sheet.save(OUT / "comparison.png")
