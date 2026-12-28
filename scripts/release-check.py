#!/usr/bin/env python3
"""Checks .github/workflows/release.yml runs before it builds, signs or publishes a release.

Each subcommand exits with status 1 and one error line when its check fails:

  tag TAG                     Validate a release tag. Prints version=... and prerelease=true|false
                              lines for $GITHUB_OUTPUT. Tags with a hyphen are prereleases.
  apk-version TAG BADGING     Check `aapt2 dump badging` output: package com.snipsearch with the
                              tag's versionName.
  notes TAG                   Print the tag's CHANGELOG.md section: the release notes.
  fingerprint                 Print the signing certificate fingerprint pinned in SECURITY.md.
  signer CERTS...             Check `apksigner verify --print-certs` outputs: every certificate they
                              report must be the one SECURITY.md pins. Prints its fingerprint.

The workflow can't run before a real tag exists, so scripts/test_release_check.py is the only check
of this logic. docs/releasing.md describes the workflow.
"""
from __future__ import annotations

import argparse
import os
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "com.snipsearch"

# SemVer 2.0.0 without build metadata: MAJOR.MINOR.PATCH, optionally -PRERELEASE (1.0.0-rc.1).
_NUMBER = r"(?:0|[1-9][0-9]*)"
_IDENTIFIER = r"(?:0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)"
VERSION_RE = re.compile(rf"{_NUMBER}\.{_NUMBER}\.{_NUMBER}(?:-{_IDENTIFIER}(?:\.{_IDENTIFIER})*)?")

COMMENT_RE = re.compile(r"<!--.*?-->", re.DOTALL)

# CHANGELOG.md: "## 1.0.0-rc.1", also "## [1.0.0]", "## v1.0.0" or "## 1.0.0 - 2027-01-15".
SECTION_BREAK_RE = re.compile(r"#{1,2}(?:[ \t]|$)")
HEADING_RE = re.compile(r" {0,3}#{1,6}(?:[ \t]|$)")
VERSION_HEADING_RE = re.compile(r"##[ \t]+\[?v?([0-9][^\s\]]*)\]?(?:[ \t].*)?")
FENCE_RE = re.compile(r" {0,3}(`{3,}|~{3,})")

# SECURITY.md: "- Certificate SHA-256 fingerprint: `AB:CD:...`", as keytool -list -v prints it.
FINGERPRINT_LABEL = "- Certificate SHA-256 fingerprint: "
FINGERPRINT_LINE_RE = re.compile(rf"^{re.escape(FINGERPRINT_LABEL)}(.*)$", re.MULTILINE)
FINGERPRINT_PLACEHOLDER = "PENDING"
COLON_HEX_RE = re.compile(r"[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){31}")
PLAIN_HEX_RE = re.compile(r"[0-9A-Fa-f]{64}")

CERTIFICATE_DIGEST_RE = re.compile(r" certificate SHA-256 digest: (\S+)\s*$")


class ReleaseCheckError(Exception):
    """A release must not go ahead. The message says why and what to fix."""


def version_from_tag(tag: str) -> str:
    """The version a release tag names: v1.0.0-rc.1 names 1.0.0-rc.1."""
    if not tag.startswith("v") or not VERSION_RE.fullmatch(tag[1:]):
        raise ReleaseCheckError(
            f"Release tags are v and a version, like v1.0.0 or v1.0.0-rc.1, not {tag!r}."
        )
    return tag[1:]


def is_prerelease(version: str) -> bool:
    """Versions with a hyphen (1.0.0-rc.1) are published as GitHub prereleases, others as Latest."""
    return "-" in version


def tag_outputs(tag: str) -> str:
    version = version_from_tag(tag)
    return f"version={version}\nprerelease={'true' if is_prerelease(version) else 'false'}\n"


def badging_package(badging: str) -> dict[str, str]:
    """The attributes of the package: line that `aapt2 dump badging` prints first."""
    match = re.search(r"^package: (.*)$", badging, re.MULTILINE)
    if not match:
        raise ReleaseCheckError("aapt2 dump badging printed no package: line.")
    return dict(re.findall(r"(\w+)='([^']*)'", match.group(1)))


def check_apk_version(tag: str, badging: str) -> dict[str, str]:
    version = version_from_tag(tag)
    package = badging_package(badging)
    if package.get("name") != PACKAGE:
        raise ReleaseCheckError(f"The APK's package is {package.get('name')!r}, not {PACKAGE}.")
    version_name = package.get("versionName")
    if version_name != version:
        raise ReleaseCheckError(
            f"Tag {tag} needs versionName {version!r}, but the APK has {version_name!r}. "
            "Tag the commit that sets versionName in app/build.gradle.kts (docs/releasing.md)."
        )
    if not re.fullmatch(r"[1-9][0-9]*", package.get("versionCode", "")):
        raise ReleaseCheckError(f"The APK has no valid versionCode: {package.get('versionCode')!r}.")
    return package


def release_notes(changelog: str, version: str) -> str:
    """The body of the CHANGELOG.md section for version, up to the next level 1 or 2 heading."""
    lines = COMMENT_RE.sub("", changelog.replace("\r\n", "\n")).split("\n")
    breaks = []
    fence = None
    for index, line in enumerate(lines):
        if fence:
            stripped = line.strip()
            if stripped and set(stripped) == {fence[0]} and len(stripped) >= len(fence):
                fence = None
        elif match := FENCE_RE.match(line):
            fence = match.group(1)
        elif SECTION_BREAK_RE.match(line):
            breaks.append(index)
    starts = [i for i in breaks if (m := VERSION_HEADING_RE.fullmatch(lines[i])) and m.group(1) == version]
    if not starts:
        raise ReleaseCheckError(
            f'CHANGELOG.md has no section for {version}. Add a "## {version}" heading '
            "with the release notes under it (docs/releasing.md)."
        )
    if len(starts) > 1:
        raise ReleaseCheckError(f"CHANGELOG.md has {len(starts)} sections for {version}. Keep one.")
    start = starts[0]
    end = next((i for i in breaks if i > start), len(lines))
    body = lines[start + 1:end]
    while body and not body[0].strip():
        body.pop(0)
    while body and not body[-1].strip():
        body.pop()
    if not any(line.strip() and not HEADING_RE.match(line) for line in body):
        raise ReleaseCheckError(f"The CHANGELOG.md section for {version} is empty. Write its release notes.")
    return "\n".join(body) + "\n"


def normalize_fingerprint(value: str) -> str:
    """64 lowercase hex digits, from keytool's AB:CD:... form or apksigner's abcd... form."""
    value = value.strip()
    if COLON_HEX_RE.fullmatch(value) or PLAIN_HEX_RE.fullmatch(value):
        return value.replace(":", "").lower()
    digits = len(re.sub(r"[^0-9A-Fa-f]", "", value))
    raise ReleaseCheckError(
        f"{value!r} is not a SHA-256 fingerprint: expected 32 colon-separated hex bytes "
        f"(AB:CD:...) or 64 hex digits, got {digits} hex digits."
    )


def format_fingerprint(fingerprint: str) -> str:
    """keytool's form, AB:CD:..., which SECURITY.md and AppVerifier show."""
    hex_digits = normalize_fingerprint(fingerprint).upper()
    return ":".join(hex_digits[i:i + 2] for i in range(0, len(hex_digits), 2))


def pinned_fingerprint(security: str) -> str:
    """The certificate fingerprint SECURITY.md pins, normalized. Fails while it is the placeholder."""
    values = FINGERPRINT_LINE_RE.findall(COMMENT_RE.sub("", security.replace("\r\n", "\n")))
    if len(values) != 1:
        raise ReleaseCheckError(
            f'SECURITY.md needs exactly one line starting with "{FINGERPRINT_LABEL.strip()}", '
            f"but has {len(values)}."
        )
    value = values[0].strip()
    if len(value) < 2 or not value.startswith("`") or not value.endswith("`"):
        raise ReleaseCheckError("SECURITY.md: put the certificate fingerprint in backticks.")
    value = value[1:-1].strip()
    if value == FINGERPRINT_PLACEHOLDER:
        raise ReleaseCheckError(
            "SECURITY.md pins no signing certificate yet. Releases fail until the maintainer "
            f"replaces {FINGERPRINT_PLACEHOLDER} with the release key's SHA-256 fingerprint "
            "(SECURITY.md, Before the first release)."
        )
    try:
        return normalize_fingerprint(value)
    except ReleaseCheckError as error:
        raise ReleaseCheckError(f"SECURITY.md: {error}") from None


def reported_certificates(print_certs: str) -> list[str]:
    """Every certificate fingerprint in `apksigner verify --print-certs` output, normalized.

    Build tools 36 label a signer "Signer #1", 37 "V3.0 Signer:" or "V2 Signer:", after the newest
    scheme that verified. Key rotation ("V3.1 Signer", "Signer (minSdkVersion=...") and source stamps
    ("Source Stamp Signer") print further certificates. Each prints a "certificate SHA-256 digest" line.
    """
    fingerprints = []
    for line in print_certs.splitlines():
        if "certificate SHA-256 digest" not in line:
            continue
        match = CERTIFICATE_DIGEST_RE.search(line)
        if not match:
            raise ReleaseCheckError(f"Unexpected certificate line in apksigner output: {line.strip()!r}.")
        fingerprints.append(normalize_fingerprint(match.group(1)))
    if not fingerprints:
        raise ReleaseCheckError("apksigner reported no signing certificate.")
    return fingerprints


def check_signers(outputs: list[str], security: str) -> str:
    """Fail unless every certificate apksigner reports for every APK is the one SECURITY.md pins."""
    expected = pinned_fingerprint(security)
    for output in outputs:
        for actual in reported_certificates(output):
            if actual != expected:
                raise ReleaseCheckError(
                    f"apksigner reports certificate {format_fingerprint(actual)}, but SECURITY.md pins "
                    f"{format_fingerprint(expected)}. Check the release environment's keystore secrets."
                )
    return expected


def report(message: str) -> None:
    if os.environ.get("GITHUB_ACTIONS") == "true":
        escaped = message.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        print(f"::error::{escaped}", file=sys.stderr)
    else:
        print(f"error: {message}", file=sys.stderr)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("tag").add_argument("tag")
    apk_version = commands.add_parser("apk-version")
    apk_version.add_argument("tag")
    apk_version.add_argument("badging", type=Path, help="file holding `aapt2 dump badging` output")
    notes = commands.add_parser("notes")
    notes.add_argument("tag")
    notes.add_argument("--changelog", type=Path, default=ROOT / "CHANGELOG.md")
    fingerprint = commands.add_parser("fingerprint")
    fingerprint.add_argument("--security", type=Path, default=ROOT / "SECURITY.md")
    signer = commands.add_parser("signer")
    signer.add_argument("certs", type=Path, nargs="+", help="files holding `apksigner verify --print-certs` output")
    signer.add_argument("--security", type=Path, default=ROOT / "SECURITY.md")
    args = parser.parse_args(argv)

    try:
        if args.command == "tag":
            output = tag_outputs(args.tag)
        elif args.command == "apk-version":
            package = check_apk_version(args.tag, args.badging.read_text(encoding="utf-8"))
            output = f"{package['name']} versionName {package['versionName']} versionCode {package['versionCode']}\n"
        elif args.command == "notes":
            output = release_notes(args.changelog.read_text(encoding="utf-8"), version_from_tag(args.tag))
        elif args.command == "fingerprint":
            output = format_fingerprint(pinned_fingerprint(args.security.read_text(encoding="utf-8"))) + "\n"
        else:
            outputs = [path.read_text(encoding="utf-8") for path in args.certs]
            output = format_fingerprint(check_signers(outputs, args.security.read_text(encoding="utf-8"))) + "\n"
    except (ReleaseCheckError, OSError) as error:
        report(str(error))
        return 1
    sys.stdout.write(output)
    return 0


if __name__ == "__main__":
    sys.exit(main())
