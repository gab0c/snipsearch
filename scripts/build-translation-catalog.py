#!/usr/bin/env python3
"""Generate the catalog of downloadable on-device translation packs (PackCatalogData.kt).

For each language the app offers, picks the Firefox Translations model Firefox for Android gets in
release, in both directions with English, from Mozilla's Remote Settings collection
`translations-models-v2`. It keeps only models the app's engine can run: one shared vocabulary file and
an architecture with bundled graphs, checked against the settings embedded in each model (read with
HTTP range requests, so nothing large is downloaded). Each file's URL is its uncompressed copy in the
older `translations-models` collection, which serves the same bytes without zstd compression, matched
by SHA-256. A GitHub release on this repository mirrors the files (see --mirror).

The app downloads only what this catalog lists, and installs a file only when its size and SHA-256
match. Run it when Mozilla ships new models, then review the diff.

usage: build-translation-catalog.py [--check]
       build-translation-catalog.py --mirror DIR   download every file into DIR, verified, for the mirror
  --check   exit non-zero if the committed catalog differs from what Mozilla serves now
"""
import argparse
import hashlib
import json
import re
import struct
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "app/src/main/kotlin/com/snipsearch/translation/packs/PackCatalogData.kt"
LANGUAGES_SOURCE = ROOT / "app/src/main/kotlin/com/snipsearch/search/Translation.kt"
SETTINGS = "https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/{}/records"
CDN = "https://firefox-settings-attachments.cdn.mozilla.net/"
USER_AGENT = "snipsearch-catalog"
# Mozilla's language code for each app language whose code differs.
MOZILLA_CODES = {"zh-CN": "zh-Hans", "zh-TW": "zh-Hant"}
# The pack code the app uses for each Mozilla code: no hyphen, so a direction reads `from-to`.
PACK_CODES = {"zh-Hans": "zh"}
# Settings the bundled graphs assume (MarianTranslator.architectureOf), and the shapes they cover.
EXPECTED = {
    "type": "transformer", "transformer-decoder-autoreg": "rnn", "dec-cell": "ssru",
    "transformer-postprocess": "dan", "transformer-postprocess-emb": "d", "transformer-preprocess": "",
    "tied-embeddings-all": "true", "transformer-ffn-activation": "relu", "transformer-ffn-depth": "2",
    "transformer-decoder-ffn-depth": "0", "transformer-train-position-embeddings": "false",
    "transformer-no-projection": "false", "transformer-tied-layers": "[]",
}
ARCHITECTURES = {
    ("384", "8", "6", "4", "1536"): "base-memory",
    ("256", "8", "6", "2", "1536"): "tiny",
}
APP_FILES = {"model": "model.bin", "vocab": "vocab.spm", "lex": "lex.bin"}


def get(url, byte_range=None):
    headers = {"User-Agent": USER_AGENT}
    if byte_range:
        headers["Range"] = "bytes=%d-%d" % byte_range
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=60) as response:
        data = response.read()
    if byte_range and len(data) != byte_range[1] - byte_range[0] + 1:
        raise SystemExit(f"range request to {url} returned {len(data)} bytes")
    return data


def records(collection):
    return json.loads(get(SETTINGS.format(collection)))["data"]


def app_languages():
    text = LANGUAGES_SOURCE.read_text()
    block = re.search(r"TRANSLATION_LANGUAGES = listOf\((.*?)\)", text, re.S).group(1)
    return re.findall(r'"([^"]+)"', block)


def version_key(version):
    return tuple(int(part) for part in version.split("."))


def model_settings(url):
    """The top-level settings of the model.yml embedded in a Marian model file, read with range requests."""
    version, count = struct.unpack("<qq", get(url, (0, 15)))
    if version != 1 or not 0 < count < 100_000:
        raise SystemExit(f"{url}: not a Marian model")
    headers = [struct.unpack("<qqqq", h) for h in chunks(get(url, (16, 16 + 32 * count - 1)), 32)]
    names_length = sum(h[0] for h in headers)
    shapes_length = sum(h[2] for h in headers) * 4
    start = 16 + 32 * count
    tail = get(url, (start, start + names_length + shapes_length + 7))
    names, offset = [], 0
    for h in headers:
        names.append(tail[offset:offset + h[0]].split(b"\0")[0].decode())
        offset += h[0]
    padding = struct.unpack("<q", tail[-8:])[0]
    data_start = start + names_length + shapes_length + 8 + padding
    index = names.index("special:model.yml")
    position = data_start + sum(h[3] for h in headers[:index])
    yml = get(url, (position, position + headers[index][3] - 1)).split(b"\0")[0].decode()
    settings = {}
    for line in yml.splitlines():
        if line and not line.startswith(" ") and ":" in line:
            key, value = line.split(":", 1)
            settings[key.strip()] = value.strip().strip('"')
    return settings


def chunks(data, size):
    return [data[i:i + size] for i in range(0, len(data), size)]


def architecture(settings):
    for key, value in EXPECTED.items():
        if settings.get(key) != value:
            return None, f"{key} is {settings.get(key)!r}"
    shape = tuple(settings.get(k) for k in ("dim-emb", "transformer-heads", "enc-depth", "dec-depth", "transformer-dim-ffn"))
    return ARCHITECTURES.get(shape), f"shape {shape}"


def build():
    current = records("translations-models-v2")
    uncompressed = {}
    for record in records("translations-models"):
        attachment = record["attachment"]
        if attachment.get("mimetype") != "application/zstd":
            uncompressed.setdefault(attachment["hash"], attachment)
    groups = {}
    for record in current:
        # Release builds for Android: no filter, or the Android one. Nightly-only and desktop-only records are skipped.
        if record.get("filter_expression", "") not in ("", "env.appinfo.OS == 'Android'"):
            continue
        if not re.fullmatch(r"\d+(\.\d+)*", record["version"]):
            continue
        key = (record["sourceLanguage"], record["targetLanguage"])
        group = groups.setdefault(key, {}).setdefault((record["version"], record["architecture"]), {})
        group[record["fileType"]] = record
    directions, skipped = [], []
    for language in app_languages():
        if language == "en":
            continue
        mozilla = MOZILLA_CODES.get(language, language)
        for source, target in ((mozilla, "en"), ("en", mozilla)):
            candidates = groups.get((source, target))
            label = f"{source}-{target}"
            if not candidates:
                skipped.append(f"{label}: Mozilla has no model")
                continue
            version, _ = key = max(candidates, key=lambda k: version_key(k[0]))
            files = candidates[key]
            if set(files) != set(APP_FILES):
                skipped.append(f"{label}: {version} has {', '.join(sorted(files))} (separate vocabularies aren't supported)")
                continue
            entries = []
            for file_type, app_name in APP_FILES.items():
                record = files[file_type]
                plain = uncompressed.get(record["decompressedHash"])
                if plain is None or plain["size"] != record["decompressedSize"]:
                    raise SystemExit(f"{label}/{app_name}: no uncompressed copy of {record['decompressedHash']}")
                entries.append((app_name, record["decompressedSize"], record["decompressedHash"], plain["location"], record["name"]))
            arch, reason = architecture(model_settings(CDN + entries[0][3]))
            if arch is None:
                skipped.append(f"{label}: {version} unsupported ({reason})")
                continue
            if source not in PACK_CODES and "-" in source or target not in PACK_CODES and "-" in target:
                skipped.append(f"{label}: no pack code")
                continue
            directions.append((PACK_CODES.get(source, source), PACK_CODES.get(target, target), arch, version, entries))
    return directions, skipped


def kotlin(directions, skipped):
    lines = ["// Generated by scripts/build-translation-catalog.py from Mozilla's Firefox Translations models. Don't edit."]
    if skipped:
        lines.append("// Not offered:")
        lines.extend(f"//   {line}" for line in skipped)
    lines += ["package com.snipsearch.translation.packs", "", "internal val CATALOG: List<CatalogDirection> = listOf("]
    for source, target, arch, version, entries in directions:
        lines.append(f'    CatalogDirection("{source}", "{target}", "{arch}", "{version}", listOf(')
        for name, size, digest, location, upstream in entries:
            lines.append(f'        CatalogFile("{name}", {size}, "{digest}", "{location}", "{upstream}"),')
        lines.append("    )),")
    lines.append(")")
    return "\n".join(lines) + "\n"


def mirror(directory):
    """Downloads every catalogued file, verified, named as Mozilla names it, for the GitHub release."""
    target = Path(directory)
    target.mkdir(parents=True, exist_ok=True)
    text = OUT.read_text()
    for name, size, digest, location, upstream in re.findall(r'CatalogFile\("([^"]+)", (\d+), "([0-9a-f]+)", "([^"]+)", "([^"]+)"\)', text):
        path = target / upstream
        if path.exists() and path.stat().st_size == int(size) and sha256(path) == digest:
            continue
        request = urllib.request.Request(CDN + location, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(request, timeout=120) as response, open(path.with_suffix(".part"), "wb") as out:
            while block := response.read(1 << 20):
                out.write(block)
        if path.with_suffix(".part").stat().st_size != int(size) or sha256(path.with_suffix(".part")) != digest:
            raise SystemExit(f"{upstream}: size or SHA-256 mismatch")
        path.with_suffix(".part").replace(path)
        print(f"{upstream}: verified")


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        while block := f.read(1 << 20):
            digest.update(block)
    return digest.hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--mirror", metavar="DIR")
    args = parser.parse_args()
    if args.mirror:
        mirror(args.mirror)
        return
    directions, skipped = build()
    text = kotlin(directions, skipped)
    if args.check:
        if OUT.read_text() != text:
            sys.exit("the catalog differs from Mozilla's current models; run scripts/build-translation-catalog.py")
        print("catalog matches Mozilla's current models")
        return
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(text)
    print(f"{len(directions)} directions, {sum(e[1] for d in directions for e in d[4]) / 1e9:.2f} GB in all; skipped:")
    for line in skipped:
        print("  " + line)


if __name__ == "__main__":
    main()
