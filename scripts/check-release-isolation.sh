#!/usr/bin/env bash
# Verifies release and ordinary debug APKs contain no SnipSearch Text Suite test code,
# test instrumentation entries, or synthetic fixture assets. Optionally confirms a given
# androidTest APK actually packages TextSuiteInstrumentation and registers it in
# compiled binary AXML <instrumentation android:name="...">.
set -euo pipefail

if [ "$#" -eq 0 ]; then
    echo "usage: $0 [--expect-test-apk <androidTest.apk>] <apk>..." >&2
    exit 2
fi

if ! command -v python3 >/dev/null; then
    echo "error: python3 is required" >&2
    exit 2
fi

python3 - "$@" <<'PY'
from __future__ import annotations

import struct
import sys
import zipfile

ANDROID_NS = "http://schemas.android.com/apk/res/android"
EXPECTED_RUNNER_NAME = "com.snipsearch.textsuite.TextSuiteInstrumentation"
DEX_RUNNER_DESCRIPTOR = b"Lcom/snipsearch/textsuite/TextSuiteInstrumentation;"

DEX_FORBIDDEN_TOKENS = (
    b"Lcom/snipsearch/textsuite/",
    b"com/snipsearch/textsuite/",
    b"TextSuiteInstrumentation",
    b"CookiePrivacyDeviceInstrumentation",
    b"RestVisionDeviceInstrumentation",
)
MANIFEST_FORBIDDEN_TOKENS = (
    b"TextSuiteInstrumentation",
    b"CookiePrivacyDeviceInstrumentation",
    b"RestVisionDeviceInstrumentation",
    "TextSuiteInstrumentation".encode("utf-16le"),
    "CookiePrivacyDeviceInstrumentation".encode("utf-16le"),
    "RestVisionDeviceInstrumentation".encode("utf-16le"),
    b"com.snipsearch.textsuite",
    "com.snipsearch.textsuite".encode("utf-16le"),
)


def parse_axml_instrumentation_names(data: bytes) -> list[str]:
    """Extracts exact android:name attributes from <instrumentation> elements in compiled AXML."""
    if len(data) < 8:
        raise ValueError("Truncated AndroidManifest.xml")
    magic, _ = struct.unpack_from("<HI", data, 0)
    if magic != 0x0003:
        raise ValueError(f"Expected compiled AXML (magic 0x0003), got 0x{magic:04x}")

    strings: list[str] = []
    names: list[str] = []
    pos = 8
    while pos + 8 <= len(data):
        ctype, hdr_size, csize = struct.unpack_from("<HHI", data, pos)
        if csize < 8 or pos + csize > len(data):
            raise ValueError(f"Malformed AXML chunk at offset {pos}")
        if ctype == 0x0001 and hdr_size >= 28:  # RES_STRING_POOL_TYPE
            str_count, _, flags, str_start, _ = struct.unpack_from("<IIIII", data, pos + 8)
            is_utf8 = bool(flags & (1 << 8))
            offsets = struct.unpack_from(f"<{str_count}I", data, pos + hdr_size)
            pool_base = pos + str_start
            for off in offsets:
                spos = pool_base + off
                if is_utf8:
                    b0 = data[spos]
                    spos += 2 if (b0 & 0x80) else 1
                    b1 = data[spos]
                    if b1 & 0x80:
                        blen = ((b1 & 0x7F) << 8) | data[spos + 1]
                        spos += 2
                    else:
                        blen = b1
                        spos += 1
                    strings.append(data[spos:spos + blen].decode("utf-8", errors="replace"))
                else:
                    u0 = struct.unpack_from("<H", data, spos)[0]
                    if u0 & 0x8000:
                        u1 = struct.unpack_from("<H", data, spos + 2)[0]
                        clen = ((u0 & 0x7FFF) << 16) | u1
                        spos += 4
                    else:
                        clen = u0
                        spos += 2
                    strings.append(data[spos:spos + clen * 2].decode("utf-16le", errors="replace"))
        elif ctype == 0x0102 and pos + hdr_size + 20 <= len(data):  # RES_XML_START_ELEMENT_TYPE
            _, name_idx, attr_start, attr_size, attr_count = struct.unpack_from("<IIHHH", data, pos + 16)
            tag = strings[name_idx] if 0 <= name_idx < len(strings) else ""
            if tag == "instrumentation":
                attr_base = pos + 16 + attr_start
                for i in range(attr_count):
                    aoff = attr_base + i * attr_size
                    if aoff + 20 > pos + csize:
                        break
                    a_ns, a_name, a_raw, _, _, a_type, a_data = struct.unpack_from("<IIIHBBI", data, aoff)
                    attr_name = strings[a_name] if 0 <= a_name < len(strings) else ""
                    ns_ok = 0 <= a_ns < len(strings) and strings[a_ns] == ANDROID_NS
                    if ns_ok and attr_name == "name":
                        val = (
                            strings[a_raw]
                            if 0 <= a_raw < len(strings)
                            else (strings[a_data] if a_type == 0x03 and 0 <= a_data < len(strings) else "")
                        )
                        names.append(val)
        pos += csize
    return names


args = sys.argv[1:]
expect_test_apks: list[str] = []
apks: list[str] = []
i = 0
while i < len(args):
    if args[i] == "--expect-test-apk":
        if i + 1 >= len(args):
            print("error: --expect-test-apk requires a path", file=sys.stderr)
            sys.exit(2)
        expect_test_apks.append(args[i + 1])
        i += 2
    else:
        apks.append(args[i])
        i += 1

if not apks:
    print("error: at least one target APK is required", file=sys.stderr)
    sys.exit(2)

errors: list[str] = []

for test_apk in expect_test_apks:
    with zipfile.ZipFile(test_apk, "r") as zf:
        found_dex = False
        inst_names: list[str] = []
        manifest_err: str | None = None
        for name in zf.namelist():
            if name.startswith("classes") and name.endswith(".dex"):
                if DEX_RUNNER_DESCRIPTOR in zf.read(name):
                    found_dex = True
            elif name == "AndroidManifest.xml":
                try:
                    inst_names = parse_axml_instrumentation_names(zf.read(name))
                except ValueError as exc:
                    manifest_err = str(exc)
        if manifest_err:
            errors.append(f"Expected instrumentation APK {test_apk}: invalid AndroidManifest.xml ({manifest_err})")
        elif not found_dex or EXPECTED_RUNNER_NAME not in inst_names:
            errors.append(
                f"Expected instrumentation APK {test_apk} missing exact runner "
                f"(dex={found_dex}, instrumentationNames={inst_names})"
            )

for apk in apks:
    with zipfile.ZipFile(apk, "r") as zf:
        for name in zf.namelist():
            lower_name = name.lower()
            if lower_name.startswith("assets/") and ("textsuite" in lower_name or "fixture" in lower_name):
                errors.append(f"{apk}: forbidden asset entry {name!r}")
            elif name.startswith("classes") and name.endswith(".dex"):
                data = zf.read(name)
                for tok in DEX_FORBIDDEN_TOKENS:
                    if tok in data:
                        errors.append(f"{apk}: {name} contains forbidden DEX token {tok!r}")
            elif name == "AndroidManifest.xml":
                mdata = zf.read(name)
                for tok in MANIFEST_FORBIDDEN_TOKENS:
                    if tok in mdata:
                        errors.append(f"{apk}: AndroidManifest.xml contains forbidden token {tok!r}")
                if len(mdata) >= 2 and struct.unpack_from("<H", mdata, 0)[0] == 0x0003:
                    for inst_name in parse_axml_instrumentation_names(mdata):
                        if "textsuite" in inst_name.lower():
                            errors.append(f"{apk}: AndroidManifest.xml declares forbidden instrumentation {inst_name!r}")

if errors:
    for err in errors:
        print(f"FAIL {err}", file=sys.stderr)
    sys.exit(1)

print(f"OK verified isolation across {len(apks)} APK(s) (and {len(expect_test_apks)} test APK(s)).")
PY
