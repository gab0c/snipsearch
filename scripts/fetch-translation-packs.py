#!/usr/bin/env python3
"""Fetch Firefox Translations language packs for on-device translation in debug and dogfood builds.

Each pack is Mozilla's unmodified model, vocabulary and lexical shortlist for one direction, downloaded from
the Remote Settings CDN that Firefox uses and checked against the SHA-256 pinned below. Packs go to the
git-ignored app/translation-packs/, which only debug and dogfood builds package; release builds never
include them. Nothing here runs during a Gradle build.

usage: fetch-translation-packs.py [--from DIR] PAIR [PAIR ...]
       fetch-translation-packs.py --list
  --from DIR  copy files from DIR (files named as Mozilla names them, in DIR or DIR/PAIR) instead of downloading
"""
import argparse
import hashlib
import shutil
import sys
import tempfile
import urllib.request
from pathlib import Path

CDN = "https://firefox-settings-attachments.cdn.mozilla.net/"
OUT = Path(__file__).resolve().parents[1] / "app/translation-packs/translation"
# App file name -> (Mozilla file name, Remote Settings attachment location, SHA-256, size). These are the
# releases benchmarked in the research (Firefox Translations, December 2026). Mozilla's files are MPL-2.0.
CATALOG = {
    "de-en": {  # base-memory, version 2.0
        "model.bin": ("model.deen.intgemm.alphas.bin", "main-workspace/translations-models/f44b1b1b-9df6-4ece-971e-0e5ce96fae54.bin",
                      "3e6f7c2c2425d10824797270b382bee718ff34af2cab9308841c82ca46dc6f20", 31561787),
        "vocab.spm": ("vocab.deen.spm", "main-workspace/translations-models/8ad4d93e-21e6-4862-81d5-c1c3a7d0767b.spm",
                      "69f730becafa48e3bb2c244eab66456877c08959a02f2bd5519b5a3088b62f9c", 810073),
        "lex.bin": ("lex.50.50.deen.s2t.bin", "main-workspace/translations-models/d0e4efcb-6145-43db-a69e-568904cc2925.bin",
                    "113b98460468360cca68c042e1cddf49c4e1931cbb975ed04349c9a3bd607010", 4945796),
    },
    "en-de": {  # base-memory, version 2.1
        "model.bin": ("model.ende.intgemm.alphas.bin", "main-workspace/translations-models/23db71e7-b6d9-45eb-a47d-0290d7d8ef63.bin",
                      "8df29d9494d19f47fd5d97c6a73474c6f657e9f81c1a607c431d02befdf3810f", 31561787),
        "vocab.spm": ("vocab.ende.spm", "main-workspace/translations-models/261225ea-5a52-455b-981c-7d09c6e6da3c.spm",
                      "69f730becafa48e3bb2c244eab66456877c08959a02f2bd5519b5a3088b62f9c", 810073),
        "lex.bin": ("lex.50.50.ende.s2t.bin", "main-workspace/translations-models/bc072b1a-7749-43f7-9fe0-34a6dff10c4a.bin",
                    "7ed39f1cffbd68a27ddf05bbfe068de2060f1d7e69f1a20e27ae923551dd7393", 4347672),
    },
    "ja-en": {  # base-memory with a 64k vocabulary, version 2.1 (the one Firefox for Android gets)
        "model.bin": ("model.jaen.intgemm.alphas.bin", "main-workspace/translations-models/2b066368-11b5-4cee-92e8-e6156b334f80.bin",
                      "3a603e20bfe1be86071913f9e23ab5129075bc0a8490151020ac4821e4f17302", 43977787),
        "vocab.spm": ("vocab.jaen.spm", "main-workspace/translations-models/6f4898e3-ebaa-4a79-a1af-93a4f65b96fa.spm",
                      "5cb217758bae05877bb3f0c2f612e4e7c1e4cb03c10db11f4a47098d7ae62919", 1443222),
        "lex.bin": ("lex.50.50.jaen.s2t.bin", "main-workspace/translations-models/4e6b3270-8a2f-491d-b717-f99749328622.bin",
                    "525f412f0d210536c2933c78ae395fa0bf2b5ee6cc5dda61ebc2e79410ebaee4", 9348172),
    },
    "ru-en": {  # tiny, version 1.1
        "model.bin": ("model.ruen.intgemm.alphas.bin", "main-workspace/translations-models/466ccac8-f8c7-4fee-81ee-477a1f817f1c.bin",
                      "b1d85c13cfbb05e1d326dd6f0fb5ef270a2011b547450260f96567a93f446c94", 17141051),
        "vocab.spm": ("vocab.ruen.spm", "main-workspace/translations-models/40916383-0537-4869-992a-6606ee0cfb97.spm",
                      "93bdc941b16e523695c319f74778bca9fd8b75a25ad75020cdc98aef74cdc0fc", 905257),
        "lex.bin": ("lex.50.50.ruen.s2t.bin", "main-workspace/translations-models/fe5156a8-ab98-4597-84c5-f1248eda4770.bin",
                    "f654693577505fd38b1f3d220cdd4ffffbb45afb900a60cf751f0724eadc74e0", 4483844),
    },
}


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch(pair, source):
    target = OUT / pair
    target.mkdir(parents=True, exist_ok=True)
    for app_name, (moz_name, location, digest, size) in CATALOG[pair].items():
        dst = target / app_name
        if dst.exists() and dst.stat().st_size == size and sha256(dst) == digest:
            print(f"{pair}/{app_name}: up to date")
            continue
        with tempfile.NamedTemporaryFile(dir=target, delete=False) as tmp:
            tmp_path = Path(tmp.name)
            if source:
                candidates = [Path(source) / pair / moz_name, Path(source) / moz_name]
                found = next((c for c in candidates if c.exists()), None)
                if not found:
                    tmp_path.unlink()
                    sys.exit(f"{moz_name} not found in {source}")
                with open(found, "rb") as f:
                    shutil.copyfileobj(f, tmp)
            else:
                request = urllib.request.Request(CDN + location, headers={"User-Agent": "snipsearch-dev-fetch"})
                with urllib.request.urlopen(request, timeout=60) as response:
                    shutil.copyfileobj(response, tmp)
        if tmp_path.stat().st_size != size or sha256(tmp_path) != digest:
            tmp_path.unlink()
            sys.exit(f"{pair}/{app_name}: size or SHA-256 mismatch, not installed")
        tmp_path.replace(dst)
        print(f"{pair}/{app_name}: {size} bytes, SHA-256 verified")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("pairs", nargs="*")
    parser.add_argument("--from", dest="source")
    parser.add_argument("--list", action="store_true")
    args = parser.parse_args()
    if args.list or not args.pairs:
        for pair, files in CATALOG.items():
            print(pair, f"{sum(f[3] for f in files.values()) / 1e6:.1f} MB")
        return
    unknown = [p for p in args.pairs if p not in CATALOG]
    if unknown:
        sys.exit(f"unknown pair(s): {', '.join(unknown)}; known: {', '.join(CATALOG)}")
    for pair in args.pairs:
        fetch(pair, args.source)


if __name__ == "__main__":
    main()
