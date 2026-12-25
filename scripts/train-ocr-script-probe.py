#!/usr/bin/env python3
"""Train the linear probe that tells which writing system each step of a line is in.

PP-OCRv6 Tiny reads scripts it has no characters for as confident look-alikes, but the features it computes on
the way still differ by script. The probe is one linear layer over those features and their neighbours, so
SnipSearch learns a line's script from the inference it runs anyway. quantize-ocr-model.py --script-probe adds
the result to the bundled recognizer.

It learns from words of the Unicode CLDR (language, region, unit and date names) drawn in Google Fonts, with
icons that are in no script. Everything is downloaded at a pinned revision. Needs numpy, Pillow with Raqm, fontTools and onnxruntime:

  python3 scripts/train-ocr-script-probe.py fetch WORK
  python3 scripts/train-ocr-script-probe.py render WORK tiny_rec_inference.onnx --shard N    # for N in 0..7
  python3 scripts/train-ocr-script-probe.py fit WORK scripts/ocr-script-probe.json
"""

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
import functools
import importlib.util
import json
import math
import os
from pathlib import Path
import random
import re
import unicodedata
import urllib.parse
import urllib.request

CLDR = "https://raw.githubusercontent.com/unicode-org/cldr-json/4d06be52b51bb2f75688d0abe55c52a66afed790/cldr-json"  # 48.0.0
CLDR_FILES = {
    "languages": "cldr-localenames-full/main/{}/languages.json",
    "territories": "cldr-localenames-full/main/{}/territories.json",
    "scripts": "cldr-localenames-full/main/{}/scripts.json",
    "units": "cldr-units-full/main/{}/units.json",
    "calendar": "cldr-dates-full/main/{}/ca-gregorian.json",
    "annotations": "cldr-annotations-full/annotations/{}/annotations.json",
}
FONTS = "https://raw.githubusercontent.com/google/fonts/ba5b6e57f9ba58c967fbe54dafb5eaa12fcc77c9"

MATERIAL_ICONS = "https://raw.githubusercontent.com/google/material-design-icons/10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7/font"

# The order here is the order of the probe's outputs. "common" is digits, punctuation, icons, spaces and margins.
SCRIPTS = ["common", "latin", "greek", "cyrillic", "han", "kana", "hangul", "arabic", "hebrew", "devanagari", "thai", "other"]
CONTEXT = 4  # steps on each side
STEP = 8  # recognizer input pixels per step
HEIGHT = 48
MAX_WIDTH = 1280
LINES_PER_SHARD = 1000

LATIN_FONTS = [
    "roboto/Roboto[wdth,wght].ttf", "inter/Inter[opsz,wght].ttf", "merriweather/Merriweather[opsz,wdth,wght].ttf",
    "robotomono/RobotoMono[wght].ttf", "montserrat/Montserrat[wght].ttf", "oswald/Oswald[wght].ttf",
    "ptserif/PT_Serif-Web-Regular.ttf", "notoserif/NotoSerif[wdth,wght].ttf", "opensans/OpenSans[wdth,wght].ttf",
]
ARABIC_FONTS = [
    "notonaskharabic/NotoNaskhArabic[wght].ttf", "vazirmatn/Vazirmatn[wght].ttf", "cairo/Cairo[slnt,wght].ttf", "amiri/Amiri-Regular.ttf",
    "notokufiarabic/NotoKufiArabic[wght].ttf", "tajawal/Tajawal-Regular.ttf", "notonastaliqurdu/NotoNastaliqUrdu[wght].ttf",
]
HEBREW_FONTS = [
    "notosanshebrew/NotoSansHebrew[wdth,wght].ttf", "heebo/Heebo[wght].ttf", "rubik/Rubik[wght].ttf",
    "frankruhllibre/FrankRuhlLibre[wght].ttf", "davidlibre/DavidLibre-Regular.ttf",
]
DEVANAGARI_FONTS = [
    "notosansdevanagari/NotoSansDevanagari[wdth,wght].ttf", "hind/Hind-Regular.ttf", "poppins/Poppins-Regular.ttf",
    "tirodevanagarihindi/TiroDevanagariHindi-Regular.ttf", "mukta/Mukta-Regular.ttf",
]
THAI_FONTS = [
    "notosansthai/NotoSansThai[wdth,wght].ttf", "kanit/Kanit-Regular.ttf", "sarabun/Sarabun-Regular.ttf", "prompt/Prompt-Regular.ttf",
    "mitr/Mitr-Regular.ttf",
]
JAPANESE_FONTS = [
    "notosansjp/NotoSansJP[wght].ttf", "notoserifjp/NotoSerifJP[wght].ttf", "mplusrounded1c/MPLUSRounded1c-Regular.ttf",
    "zenoldmincho/ZenOldMincho-Regular.ttf", "bizudpgothic/BIZUDPGothic-Regular.ttf",
]
KOREAN_FONTS = [
    "notosanskr/NotoSansKR[wght].ttf", "nanumgothic/NanumGothic-Regular.ttf", "nanummyeongjo/NanumMyeongjo-Regular.ttf",
    "gowundodum/GowunDodum-Regular.ttf", "dohyeon/DoHyeon-Regular.ttf",
]
SIMPLIFIED_FONTS = ["notosanssc/NotoSansSC[wght].ttf", "notoserifsc/NotoSerifSC[wght].ttf", "zcoolxiaowei/ZCOOLXiaoWei-Regular.ttf"]
TRADITIONAL_FONTS = ["notosanstc/NotoSansTC[wght].ttf", "notoseriftc/NotoSerifTC[wght].ttf"]

ICON_FONTS = ["materialicons/MaterialIcons-Regular.ttf", "notoemoji/NotoEmoji[wght].ttf", "notosanssymbols2/NotoSansSymbols2-Regular.ttf"]


def noto(name: str) -> list[str]:
    return [f"notosans{name.lower()}/NotoSans{name}[wdth,wght].ttf"]


# Each CLDR locale with its fonts and its share of the lines. The last thirteen are scripts SnipSearch doesn't
# read: they teach the probe to say "other" instead of the nearest script it knows.
LOCALES: dict[str, tuple[list[str], float]] = {
    "ja": (JAPANESE_FONTS, 5), "ko": (KOREAN_FONTS, 4),
    "ar": (ARABIC_FONTS, 2.5), "fa": (ARABIC_FONTS, 1.8), "ur": (ARABIC_FONTS, 1),
    "he": (HEBREW_FONTS, 2.8), "yi": (HEBREW_FONTS, 0.4),
    "hi": (DEVANAGARI_FONTS, 3.2), "mr": (DEVANAGARI_FONTS, 1.2), "ne": (DEVANAGARI_FONTS, 1.2), "th": (THAI_FONTS, 4),
    "zh": (SIMPLIFIED_FONTS, 4), "zh-Hant": (TRADITIONAL_FONTS, 2.5),
    "ru": (LATIN_FONTS, 1.5), "uk": (LATIN_FONTS, 0.7), "bg": (LATIN_FONTS, 0.5), "sr": (LATIN_FONTS, 0.5),
    "kk": (LATIN_FONTS, 0.5), "be": (LATIN_FONTS, 0.4), "el": (LATIN_FONTS, 2.2), "en": (LATIN_FONTS, 4),
    "vi": (LATIN_FONTS, 2), **{code: (LATIN_FONTS, 0.55) for code in ("de", "fr", "es", "tr", "pl", "cs", "hu")},
    "bn": (noto("Bengali"), 0.5), "ta": (noto("Tamil"), 0.5), "te": (noto("Telugu"), 0.5), "gu": (noto("Gujarati"), 0.5),
    "pa": (noto("Gurmukhi"), 0.5), "kn": (noto("Kannada"), 0.5), "ml": (noto("Malayalam"), 0.5), "si": (noto("Sinhala"), 0.5),
    "km": (noto("Khmer"), 0.5), "lo": (noto("Lao"), 0.5), "ka": (noto("Georgian"), 0.5), "hy": (noto("Armenian"), 0.5),
    "am": (noto("Ethiopic"), 0.5),
}
ZERO = {"ar": 0x660, "fa": 0x6F0, "ur": 0x6F0, "hi": 0x966, "mr": 0x966, "ne": 0x966, "th": 0xE50}
RIGHT_TO_LEFT = ("ar", "fa", "ur", "he", "yi")
SYMBOLS = ["#1", "·", "—", "v2.1", "(", ")", "-", "/", "&"]
BRANDS = ["WhatsApp", "Google", "Wi-Fi", "iPhone", "PDF", "Android", "YouTube", "Bluetooth", "OK", "USB-C"]


def number(rng: random.Random) -> str:
    value = rng.randrange(10 ** rng.randint(1, 4))
    shape = rng.choice(["{}", "{}", "{}", "{}%", "€{}", "({})", "{:,}", "{}.5", "{}-{}", "{}/12", "{}:30", "+{}"])
    return shape.format(value, value + 7)


def script_of(char: str) -> int:
    if (ord(char) < 0x100 and not char.isalpha()) or not (char.isalnum() or unicodedata.category(char)[0] == "M"):
        return 0
    name = unicodedata.name(char, "")
    named = {"CJK": "han", "HIRAGANA": "kana", "KATAKANA": "kana"}
    named.update((script.upper(), script) for script in SCRIPTS[1:-1] if script not in ("han", "kana"))
    return SCRIPTS.index(next((script for key, script in named.items() if key in name), "other"))


def font_path(work: Path, font: str) -> Path:
    return work / "fonts" / font.split("/")[1]


def fetch(work: Path) -> None:
    def download(url: str, target: Path) -> None:
        if target.exists():
            return
        target.parent.mkdir(parents=True, exist_ok=True)
        with urllib.request.urlopen(url) as reply:
            target.write_bytes(reply.read())

    wanted = [
        (f"{CLDR}/{path.format(locale)}", work / "cldr" / locale / f"{name}.json")
        for locale in LOCALES for name, path in CLDR_FILES.items()
        if (locale, name) != ("yi", "annotations")  # CLDR has none
    ]
    wanted += [
        (f"{FONTS}/ofl/{urllib.parse.quote(font)}", font_path(work, font))
        for font in sorted({font for fonts, _ in LOCALES.values() for font in fonts} | set(ICON_FONTS[1:]))
    ]
    wanted.append((f"{MATERIAL_ICONS}/{ICON_FONTS[0].split('/')[1]}", font_path(work, ICON_FONTS[0])))
    with ThreadPoolExecutor(8) as pool:
        for _ in pool.map(lambda pair: download(*pair), wanted):
            pass


def cldr_words(work: Path, locale: str) -> list[str]:
    words: set[str] = set()

    def walk(value: object) -> None:
        if isinstance(value, dict):
            for key, child in value.items():
                if key != "identity" and not key.startswith("_"):
                    walk(child)
        elif isinstance(value, list):
            for child in value:
                walk(child)
        elif isinstance(value, str):
            for word in re.split(r"[\s{}|()/,;·]+", value):
                if any(script_of(char) for char in word):
                    words.add(unicodedata.normalize("NFC", word))

    for path in sorted((work / "cldr" / locale).glob("*.json")):
        walk(json.loads(path.read_text(encoding="utf-8")))
    return sorted(words)


def render(work: Path, recognizer: Path, shard: int) -> None:
    import numpy as np
    import onnxruntime
    from fontTools.ttLib import TTFont
    from PIL import Image, ImageDraw, ImageFont

    @functools.lru_cache(300)
    def sized(font: str, size: int):
        return ImageFont.truetype(str(font_path(work, font)), size, layout_engine=ImageFont.Layout.RAQM)

    @functools.lru_cache(100)
    def covered(font: str) -> set[int]:
        return set(TTFont(font_path(work, font), lazy=True).getBestCmap())

    icons = {font: sorted(code for code in covered(font) if code >= 0x2190) for font in ICON_FONTS}
    words = {locale: cldr_words(work, locale) for locale in LOCALES}
    locales = list(LOCALES)
    shares = [LOCALES[locale][1] for locale in locales]

    def line(rng: random.Random):
        """One to six words side by side, mostly of one language, with each step's script; None if a glyph is missing."""
        first = rng.choices(locales, shares)[0]
        chosen = [first] * rng.randint(1, 6)
        if rng.random() < 0.3:
            chosen = [rng.choice(locales) if rng.random() < 0.25 else locale for locale in chosen]
        tokens: list[tuple[str, str]] = []
        for locale in chosen:
            word = rng.choice(words[locale])
            tokens.append((word.upper() if rng.random() < 0.12 else word, locale))
            # The app tells Latin digits inside right-to-left text apart by this probe, so show it many.
            if rng.random() < (0.45 if locale in RIGHT_TO_LEFT else 0.12):
                tokens.append((number(rng), "en"))
            elif rng.random() < 0.04:
                tokens.append((rng.choice(SYMBOLS), "en"))
            if locale in ZERO and rng.random() < 0.12:
                native = str(rng.randrange(10 ** rng.randint(1, 4)))
                tokens.append(("".join(chr(ZERO[locale] + int(digit)) for digit in native), locale))
            if (locale in RIGHT_TO_LEFT or locale in ("ja", "ko", "th", "hi")) and rng.random() < 0.1:
                tokens.append((rng.choice(BRANDS), "en"))
        # Toolbar icons reach the recognizer as short lines of their own, or stand next to a label.
        if rng.random() < 0.15:
            tokens = [("", "icon")] * rng.choice([1, 1, 1, 2, 3])
        elif rng.random() < 0.1:
            tokens.insert(rng.choice([0, len(tokens)]), ("", "icon"))
        size = rng.randint(24, 60)
        family = {locale: rng.choice(LOCALES[locale][0]) for _, locale in tokens if locale != "icon"}
        x = 40.0
        parts = []
        for word, locale in tokens:
            if locale == "icon":
                font = rng.choice([ICON_FONTS[0], *ICON_FONTS])
                text = chr(rng.choice(icons[font]))
                width = sized(font, size).getlength(text)
                parts.append((x, x + width, text, sized(font, size), "ltr", 0))
                x += width + size * rng.uniform(0.2, 1.5)
                continue
            runs: list[list] = []
            splits = locale in ("ja", "ko", "zh", "zh-Hant")  # kana, Han and Latin alternate inside a word
            for char in word:
                script = script_of(char)
                if runs and not (splits and script != runs[-1][1]):
                    runs[-1][0] += char
                    runs[-1][1] = runs[-1][1] or script
                else:
                    runs.append([char, script])
            for text, script in runs:
                font = family[locale]
                if any(ord(char) not in covered(font) for char in text if script_of(char)):
                    if SCRIPTS[script] in ("latin", "greek", "cyrillic"):
                        font = LATIN_FONTS[0]
                    elif SCRIPTS[script] in ("han", "kana"):
                        font = JAPANESE_FONTS[0]
                    else:
                        return None
                direction = "rtl" if SCRIPTS[script] in ("arabic", "hebrew") else "ltr"
                width = sized(font, size).getlength(text, direction=direction)
                parts.append((x, x + width, text, sized(font, size), direction, script))
                x += width
            spaced = locale not in ("ja", "zh", "zh-Hant", "th") or rng.random() >= 0.6
            x += size * rng.uniform(0.2, 0.4) if spaced else 0
        image = Image.new("RGB", (int(x) + 60, size * 4), "white")
        draw = ImageDraw.Draw(image)
        for left, _, text, font, direction, _ in parts:
            draw.text((left, size * 2.4), text, font=font, fill="black", anchor="ls", direction=direction)
        ink = 255 - np.asarray(image.convert("L"))
        rows = np.where(ink.max(1) > 60)[0]
        columns = np.where(ink.max(0) > 60)[0]
        if len(rows) == 0:
            return None
        pad = max(2, int((rows[-1] - rows[0]) * rng.uniform(0.05, 0.25)))
        origin = max(0, columns[0] - pad)
        image = image.crop((origin, max(0, rows[0] - pad), columns[-1] + pad, rows[-1] + pad))
        coverage = np.asarray(image, np.float32) / 255
        dark = rng.random() < 0.4
        ink_color = np.array([rng.randint(150, 255) if dark else rng.randint(0, 110) for _ in range(3)])
        background = np.array([rng.randint(0, 50) if dark else rng.randint(215, 255) for _ in range(3)])
        image = Image.fromarray((coverage * background + (1 - coverage) * ink_color).clip(0, 255).astype(np.uint8))

        content = min(max(math.ceil(HEIGHT * image.width / image.height), 16), MAX_WIDTH)
        steps = (content + STEP - 1) // STEP
        labels = np.zeros(steps, np.int8)
        for step in range(steps):
            center = origin + (step + 0.5) * STEP * image.width / content
            labels[step] = next((script for left, right, _, _, _, script in parts if left <= center < right), 0)
        # As the app prepares a line: BGR in -1..1, zeros after the content.
        pixels = np.asarray(image.resize((content, HEIGHT), Image.BILINEAR), np.float32)[:, :, ::-1]
        tensor = np.zeros((1, 3, HEIGHT, max(16, steps * STEP)), np.float32)
        tensor[0, :, :, :content] = (pixels / 127.5 - 1).transpose(2, 0, 1)
        return tensor, labels

    options = onnxruntime.SessionOptions()
    options.intra_op_num_threads = 1
    options.log_severity_level = 3
    session = onnxruntime.InferenceSession(recognizer_with_features(recognizer, work), options)
    rng = random.Random(shard)
    features, labels, lengths = [], [], []
    while len(lengths) < LINES_PER_SHARD:
        made = line(rng)
        if made is None:
            continue
        tensor, line_labels = made
        out = session.run(["probe_features"], {session.get_inputs()[0].name: tensor})[0][0]
        features.append(out[: len(line_labels)].astype(np.float16))
        labels.append(line_labels)
        lengths.append(len(line_labels))
    np.savez(work / f"shard{shard}.npz", x=np.concatenate(features), y=np.concatenate(labels), n=np.array(lengths))
    print(f"shard {shard}: {len(lengths)} lines, {sum(lengths)} steps")


def load_quantizer():
    spec = importlib.util.spec_from_file_location("quantize_ocr_model", Path(__file__).with_name("quantize-ocr-model.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def recognizer_with_features(recognizer: Path, work: Path) -> bytes:
    """The recognizer as the app bundles it, with the classifier's input as an extra output."""
    target = work / "recognizer-features.onnx"
    if not target.exists():
        temporary = work / f"recognizer-features.{os.getpid()}.onnx"
        load_quantizer().transform_model(
            recognizer, temporary, quantize_weights=True, replace_softmax_with_argmax=True, prune_dicts=None,
            optimize_graph=True, dynamic_quant_matmul=True, features_output="probe_features",
        )
        temporary.replace(target)
    return target.read_bytes()


def fit(work: Path, output: Path, steps: int) -> None:
    import numpy as np

    shards = [np.load(path) for path in sorted(work.glob("shard*.npz"))]
    x = np.concatenate([shard["x"] for shard in shards]).astype(np.float32)
    y = np.concatenate([shard["y"] for shard in shards]).astype(np.int64)
    lengths = np.concatenate([shard["n"] for shard in shards])
    ends = np.cumsum(lengths)
    first = np.repeat(ends - lengths, lengths)
    last = np.repeat(ends - 1, lengths)
    held_out = np.repeat(np.arange(len(lengths)) % 12 == 0, lengths)
    mean, deviation = x.mean(0), x.std(0) + 1e-6
    x -= mean
    x /= deviation
    window = np.arange(-CONTEXT, CONTEXT + 1)
    channels, scripts = x.shape[1], len(SCRIPTS)

    def batch(index):
        near = np.clip(index[:, None] + window, first[index][:, None], last[index][:, None])
        return x[near].reshape(len(index), -1)

    train = np.where(~held_out)[0]
    rng = np.random.default_rng(0)
    w = np.zeros((channels * len(window), scripts), np.float32)
    b = np.zeros(scripts, np.float32)
    moments = [np.zeros_like(w), np.zeros_like(w), np.zeros_like(b), np.zeros_like(b)]
    for step in range(1, steps + 1):
        index = rng.choice(train, 1024)
        z = batch(index)
        scores = z @ w + b
        p = np.exp(scores - scores.max(1, keepdims=True))
        p /= p.sum(1, keepdims=True)
        p[np.arange(len(index)), y[index]] -= 1
        rate = 0.006 * max(0.03, 1 - step / steps)
        for value, gradient, m, v in ((w, z.T @ p / len(index) + 2e-4 * w, *moments[:2]), (b, p.mean(0), *moments[2:])):
            m += 0.1 * (gradient - m)
            v += 0.001 * (gradient * gradient - v)
            value -= rate * (m / (1 - 0.9**step)) / (np.sqrt(v / (1 - 0.999**step)) + 1e-8)
    test = np.where(held_out)[0]
    guess = np.concatenate([(batch(part) @ w + b).argmax(1) for part in np.array_split(test, 20)])
    print(f"{len(train)} training steps; held-out accuracy {np.mean(guess == y[test]):.3f}")
    print(" ".join(f"{name} {np.mean(guess[y[test] == i] == i):.2f}" for i, name in enumerate(SCRIPTS)))

    kernel = w.reshape(len(window), channels, scripts) / deviation[None, :, None]
    bias = b - (kernel * mean[None, :, None]).sum((0, 1))
    # As a 1-D convolution kernel: script, channel, position.
    rows = [[[float(f"{v:.4g}") for v in positions] for positions in script] for script in kernel.transpose(2, 1, 0)]
    lines = [json.dumps(script, separators=(",", ":")) for script in rows]
    output.write_text(
        '{"scripts":' + json.dumps(SCRIPTS) + ',\n"bias":' + json.dumps([float(f"{v:.5g}") for v in bias])
        + ',\n"weights":[\n' + ",\n".join(lines) + "\n]}\n",
        encoding="utf-8",
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("fetch").add_argument("work", type=Path)
    render_parser = commands.add_parser("render")
    render_parser.add_argument("work", type=Path)
    render_parser.add_argument("recognizer", type=Path, help="PP-OCRv6 Tiny's upstream inference.onnx")
    render_parser.add_argument("--shard", type=int, required=True)
    fit_parser = commands.add_parser("fit")
    fit_parser.add_argument("work", type=Path)
    fit_parser.add_argument("output", type=Path)
    fit_parser.add_argument("--steps", type=int, default=9000)
    args = parser.parse_args()
    if args.command == "fetch":
        fetch(args.work)
    elif args.command == "render":
        render(args.work, args.recognizer, args.shard)
    else:
        fit(args.work, args.output, args.steps)


if __name__ == "__main__":
    main()
