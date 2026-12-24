#!/usr/bin/env python3
"""Fails if a built APK breaks the platform rules in AGENTS.md.

The unit tests read app/src/main/AndroidManifest.xml, but the APK's manifest also contains whatever
the libraries merged into it. This reads the APKs themselves: permissions, exported components,
memory tagging, backups, cleartext traffic, native libraries and bundled code.

The lists below are exact. When a change is intended, update them in the same pull request, so the
new permission or component shows up in review.
"""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

ANDROID = "http://schemas.android.com/apk/res/android:"
APP = "com.snipsearch"

# androidx.core declares and uses this one to keep runtime-registered receivers private to the app.
PRIVATE_RECEIVER_PERMISSION = f"{APP}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.READ_ASSIST_STRUCTURE_SCREEN_CONTENT",
    PRIVATE_RECEIVER_PERMISSION,
}

# Exported component -> the permission a caller must hold. None means any app can open it.
EXPORTED = {
    f"{APP}.assistant.SnipVoiceInteractionService": "android.permission.BIND_VOICE_INTERACTION",
    f"{APP}.assistant.SnipRecognitionServiceStub": "android.permission.BIND_REMOTEVIEWS",
    f"{APP}.assistant.SnipQuickSettingsTileService": "android.permission.BIND_QUICK_SETTINGS_TILE",
    f"{APP}.ui.settings.SettingsActivity": None,
    # Only the shell and the system hold DUMP.
    "androidx.profileinstaller.ProfileInstallReceiver": "android.permission.DUMP",
}
DEBUG_EXPORTED = EXPORTED | {
    f"{APP}.debug.SecureWindowProbeActivity": None,
    f"{APP}.debug.OcrTextProbeActivity": None,
}

NATIVE_LIBRARIES = {"libonnxruntime.so", "libonnxruntime4j_jni.so", "libandroidx.graphics.path.so"}

# Matched as class descriptors, so a string such as "com.google.android.gms.provider.extra…" in
# androidx.activity does not count. R8 renames classes in release APKs, so the debug APKs, which are
# not minified, are what makes this check reliable.
FORBIDDEN_PACKAGES = (
    "com/google/android/gms",
    "com/google/android/play",
    "com/google/android/datatransport",
    "com/google/firebase",
    "com/google/mlkit",
    "okhttp3",
    "retrofit2",
    "io/ktor",
    "io/sentry",
    "com/bugsnag",
    "com/amplitude",
    "androidx/security/crypto",
)
FORBIDDEN_FILE_PREFIXES = ("play-services-", "firebase-")

COMPONENTS = {"activity", "activity-alias", "service", "receiver", "provider"}
MEMTAG_SYNC = "2"


@dataclass
class Element:
    name: str
    attributes: dict[str, str] = field(default_factory=dict)
    children: list[Element] = field(default_factory=list)

    def get(self, name: str) -> str | None:
        """Reads an attribute in the android namespace."""
        return self.attributes.get(ANDROID + name)

    def walk(self):
        yield self
        for child in self.children:
            yield from child.walk()


ELEMENT = re.compile(r"^( *)E: (\S+)")
ATTRIBUTE = re.compile(r"^ *A: (.+?)(?:\(0x[0-9a-f]+\))?=(.*)$")
RAW_STRING = re.compile(r'^"(.*)" \(Raw: ".*"\)$')


def parse_xmltree(text: str) -> Element:
    """Parses `aapt2 dump xmltree`, which nests elements by indentation."""
    root = Element("")
    stack = [(-1, root)]
    for line in text.splitlines():
        if match := ELEMENT.match(line):
            indent = len(match[1])
            while stack[-1][0] >= indent:
                stack.pop()
            element = Element(match[2])
            stack[-1][1].children.append(element)
            stack.append((indent, element))
        elif match := ATTRIBUTE.match(line):
            raw = RAW_STRING.match(match[2])
            stack[-1][1].attributes[match[1]] = raw[1] if raw else match[2]
    if not root.children:
        raise ValueError("aapt2 printed no XML elements")
    return root.children[0]


def is_exported(component: Element) -> bool:
    exported = component.get("exported")
    if exported is None:
        return any(child.name == "intent-filter" for child in component.children)
    # Anything but a literal false, such as a reference to a resource, counts as exported.
    return exported != "false"


def check_manifest(manifest: Element, debug: bool) -> list[str]:
    errors = []
    elements = list(manifest.walk())

    used = {e.get("name") for e in elements if e.name.startswith("uses-permission")}
    errors += [f"requests unexpected permission {name}" for name in sorted(map(str, used - PERMISSIONS))]
    errors += [f"no longer requests {name}" for name in sorted(PERMISSIONS - used)]
    for permission in (e for e in elements if e.name == "permission"):
        # 0x2 is protectionLevel="signature".
        if permission.get("name") != PRIVATE_RECEIVER_PERMISSION or permission.get("protectionLevel") != "0x00000002":
            errors.append(f"declares unexpected permission {permission.get('name')}")

    allowed = DEBUG_EXPORTED if debug else EXPORTED
    exported = {e.get("name"): e.get("permission") for e in elements if e.name in COMPONENTS and is_exported(e)}
    for name, permission in exported.items():
        if name not in allowed:
            errors.append(f"exports unexpected component {name} (permission: {permission})")
        elif permission != allowed[name]:
            errors.append(f"exports {name} with permission {permission}, expected {allowed[name]}")
    errors += [f"no longer exports {name}" for name in allowed if name not in exported]

    application = next((e for e in elements if e.name == "application"), None)
    if application is None:
        return errors + ["has no <application>"]
    expected = {"allowBackup": "false", "fullBackupContent": "false", "usesCleartextTraffic": "false"}
    for name, value in expected.items():
        if application.get(name) != value:
            errors.append(f"has {name}={application.get(name)}, expected {value}")
    for name in ("dataExtractionRules", "networkSecurityConfig"):
        if application.get(name) is None:
            errors.append(f"has no {name}")
    if application.get("memtagMode") != MEMTAG_SYNC:
        errors.append(f"has memtagMode={application.get('memtagMode')}, expected {MEMTAG_SYNC} (sync)")
    for element in elements:
        if element is not application and element.get("memtagMode") not in (None, MEMTAG_SYNC):
            errors.append(f"<{element.name}> overrides memtagMode with {element.get('memtagMode')}")
    if not debug and application.get("debuggable") not in (None, "false"):
        errors.append("is debuggable")
    return errors


def check_network_config(config: Element) -> list[str]:
    """Android ignores usesCleartextTraffic when this file exists, so the file has to say no itself."""
    errors = []
    base = next((e for e in config.children if e.name == "base-config"), None)
    if base is None or base.attributes.get("cleartextTrafficPermitted") != "false":
        errors.append("network security config does not turn off cleartext traffic in <base-config>")
    for element in config.walk():
        if element is not base and element.attributes.get("cleartextTrafficPermitted", "false") != "false":
            errors.append(f"network security config permits cleartext traffic in <{element.name}>")
        if element.name == "certificates" and element.attributes.get("src") != "system":
            errors.append(f"network security config trusts {element.attributes.get('src')} certificates")
    return errors


def resource_files(resources: str, resource_id: str) -> list[str]:
    """Finds a resource's files in `aapt2 dump resources`. Release builds shorten their names."""
    files: list[str] = []
    current = False
    for line in resources.splitlines():
        words = line.split()
        if words[:1] == ["resource"]:
            current = words[1] == resource_id
        elif current and (match := re.search(r"\(file\) (\S+)", line)):
            files.append(match[1])
    return files


def check_contents(apk: zipfile.ZipFile) -> list[str]:
    errors = []
    for name in apk.namelist():
        base = name.rsplit("/", 1)[-1]
        if name.endswith(".so") and base not in NATIVE_LIBRARIES:
            errors.append(f"packages unexpected native library {name}")
        elif base.startswith(FORBIDDEN_FILE_PREFIXES):
            errors.append(f"packages {name} from a forbidden dependency")
        elif re.fullmatch(r"classes\d*\.dex", name):
            code = apk.read(name)
            errors += [f"{name} contains {package}" for package in FORBIDDEN_PACKAGES if f"L{package}/".encode() in code]
        elif name.endswith((".dex", ".jar", ".apk")):
            errors.append(f"packages loadable code outside its own DEX files: {name}")
    return errors


def find_aapt2() -> Path:
    home = os.environ.get("ANDROID_HOME")
    if not home:
        sys.exit("error: ANDROID_HOME is not set (run this through scripts/with-android-env.sh)")
    found = [p for p in Path(home, "build-tools").glob("*/aapt2") if re.fullmatch(r"[\d.]+", p.parent.name)]
    if not found:
        sys.exit(f"error: no aapt2 in {home}/build-tools")
    return max(found, key=lambda p: [int(n) for n in p.parent.name.split(".")])


def check_apk(path: Path, debug: bool, aapt2: Path) -> list[str]:
    def dump(*args: str) -> str:
        return subprocess.run([aapt2, "dump", *args], check=True, stdout=subprocess.PIPE, text=True).stdout

    manifest = parse_xmltree(dump("xmltree", "--file", "AndroidManifest.xml", str(path)))
    errors = check_manifest(manifest, debug)
    application = next((e for e in manifest.children if e.name == "application"), Element(""))
    if config_id := application.get("networkSecurityConfig"):
        files = resource_files(dump("resources", str(path)), config_id.removeprefix("@"))
        if not files:
            errors.append(f"network security config {config_id} has no file")
        for file in files:
            errors += check_network_config(parse_xmltree(dump("xmltree", "--file", file, str(path))))
    with zipfile.ZipFile(path) as apk:
        errors += check_contents(apk)
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--release", nargs="+", type=Path, required=True, metavar="APK")
    parser.add_argument("--debug", nargs="+", type=Path, required=True, metavar="APK")
    args = parser.parse_args()

    aapt2 = find_aapt2()
    failed = False
    for path, debug in [(p, False) for p in args.release] + [(p, True) for p in args.debug]:
        errors = check_apk(path, debug, aapt2)
        failed |= bool(errors)
        for error in errors:
            print(f"FAIL {path.name}: {error}", file=sys.stderr)
        if not errors:
            print(f"ok   {path.name}")
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
