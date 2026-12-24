#!/usr/bin/env python3
"""Prints a Markdown report of the pinned Gradle dependencies that have a newer stable release.

Dependabot can't update gradle/verification-metadata.xml, so it opens no Gradle pull requests here.
.github/workflows/dependency-report.yml turns this report into an issue every week. The script prints
nothing when everything is current, and exits with an error if any version can't be looked up, so a
failed lookup never reads as "up to date".
"""
from __future__ import annotations

import json
import re
import sys
import time
import tomllib
import urllib.error
import urllib.request
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GOOGLE = "https://dl.google.com/dl/android/maven2"
CENTRAL = "https://repo1.maven.org/maven2"
GRADLE_CURRENT = "https://services.gradle.org/versions/current"
GOOGLE_GROUPS = ("androidx.", "com.android.", "com.google.")

# Pins that follow another dependency, so a newer version is not an update to make.
FOLLOWS = {"org.robolectric:android-all-instrumented": "Robolectric"}

STABLE = re.compile(r"\d+(\.\d+)+")


def key(version: str) -> tuple[int, ...]:
    if not STABLE.fullmatch(version):
        raise ValueError(f"{version!r} is not a plain numeric version")
    return tuple(int(part) for part in version.split("."))


def newest_stable(metadata: str) -> str:
    """Reads maven-metadata.xml. Its <release> can be a preview, so this compares the version list."""
    versions = [v for v in re.findall(r"<version>([^<]+)</version>", metadata) if STABLE.fullmatch(v)]
    if not versions:
        raise ValueError("no stable version listed")
    return max(versions, key=key)


def pinned(catalog: dict) -> dict[str, str]:
    """Maps group:artifact to its pinned version. Libraries versioned by a BOM have no pin."""
    versions = catalog["versions"]
    pins = {}
    for library in catalog["libraries"].values():
        if "version" in library:
            pins[f"{library['group']}:{library['name']}"] = versions[library["version"]["ref"]]
    for plugin in catalog["plugins"].values():
        # Gradle resolves a plugin through this marker artifact.
        pins[f"{plugin['id']}:{plugin['id']}.gradle.plugin"] = versions[plugin["version"]["ref"]]
    return pins


def wrapper_version(properties: str) -> str:
    match = re.search(r"/gradle-([^/]+)-(?:bin|all)\.zip", properties)
    if not match:
        raise ValueError("no Gradle version in gradle-wrapper.properties")
    return match[1]


def fetch(url: str) -> str | None:
    """Returns the body, or None if it doesn't exist. Maven Central rate-limits CI runners, so retry."""
    for attempt in range(4):
        try:
            with urllib.request.urlopen(url, timeout=20) as response:
                return response.read().decode()
        except urllib.error.HTTPError as error:
            if error.code == 404:
                return None
            failure: Exception = error
        except OSError as error:
            failure = error
        if attempt < 3:
            time.sleep(5 * 2**attempt)
    raise RuntimeError(f"could not fetch {url}: {failure}")


def latest(coordinate: str, get: Callable[[str], str | None] = fetch) -> str:
    group, name = coordinate.split(":")
    repositories = (GOOGLE, CENTRAL) if group.startswith(GOOGLE_GROUPS) else (CENTRAL,)
    for repository in repositories:
        metadata = get(f"{repository}/{group.replace('.', '/')}/{name}/maven-metadata.xml")
        if metadata is not None:
            return newest_stable(metadata)
    raise RuntimeError(f"{coordinate} is in neither repository")


def report(rows: list[tuple[str, str, str]]) -> str:
    """Takes (name, pinned, newest) rows and lists the ones that are behind."""
    behind = [row for row in sorted(rows) if key(row[2]) > key(row[1])]
    if not behind:
        return ""
    lines = [
        "These pinned versions have a newer stable release:",
        "",
        "| Dependency | Pinned | Newest stable |",
        "| :--- | :--- | :--- |",
        *(f"| `{name}` | {old} | {new} |" for name, old, new in behind),
        "",
        "Read the release notes before updating. An update also has to regenerate the verification "
        "metadata, as AGENTS.md §3.2 describes.",
        "",
        *(f"`{name}` is not checked: it follows {other}." for name, other in FOLLOWS.items()),
    ]
    return "\n".join(lines)


def main() -> None:
    catalog = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text())
    pins = {name: version for name, version in pinned(catalog).items() if name not in FOLLOWS}
    with ThreadPoolExecutor(4) as pool:
        newest = list(pool.map(latest, pins))
    rows = [(name, version, new) for (name, version), new in zip(pins.items(), newest)]

    gradle = fetch(GRADLE_CURRENT)
    if gradle is None:
        raise RuntimeError(f"{GRADLE_CURRENT} does not exist")
    wrapper = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text()
    rows.append(("Gradle wrapper", wrapper_version(wrapper), json.loads(gradle)["version"]))

    if text := report(rows):
        print(text)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError) as error:
        sys.exit(f"error: {error}")
