"""Offline checks for scripts/check-apk-policy.py, using text in the format aapt2 prints."""
import importlib.util
import io
import sys
import unittest
import zipfile
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "check-apk-policy.py"
spec = importlib.util.spec_from_file_location("check_apk_policy", SCRIPT)
policy = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = policy  # dataclasses looks its module up here
spec.loader.exec_module(policy)

NS = "http://schemas.android.com/apk/res/android"


def attribute(name, value):
    printed = value if value in ("true", "false") or value.startswith(("0x", "@")) or value.isdigit() else f'"{value}" (Raw: "{value}")'
    return f"A: {NS}:{name}(0x01010003)={printed}"


def element(tag, /, *children, **attributes):
    return tag, attributes, children


def render(node, indent=2):
    name, attributes, children = node
    lines = [f"{' ' * indent}E: {name} (line=1)"]
    lines += [f"{' ' * (indent + 2)}{attribute(key, value)}" for key, value in attributes.items()]
    for child in children:
        lines += render(child, indent + 4)
    return lines


def tree(node):
    return policy.parse_xmltree("\n".join([f"N: android={NS} (line=2)", *render(node)]))


def manifest(*components, permissions=policy.PERMISSIONS, exported=policy.EXPORTED, outside=(), **overrides):
    """A manifest that follows the policy, apart from what the test changes."""
    application = {
        "allowBackup": "false", "fullBackupContent": "false", "usesCleartextTraffic": "false",
        "networkSecurityConfig": "@0x7f0d0002", "dataExtractionRules": "@0x7f0d0000", "memtagMode": "2",
    } | overrides
    allowed = [
        element("service", name=name, exported="true", **({"permission": permission} if permission else {}))
        for name, permission in exported.items()
    ]
    return tree(element(
        "manifest",
        *[element("uses-permission", name=name) for name in sorted(permissions)],
        element("permission", name=policy.PRIVATE_RECEIVER_PERMISSION, protectionLevel="0x00000002"),
        *outside,
        element("application", *allowed, *components, **{k: v for k, v in application.items() if v is not None}),
    ))


class ManifestTest(unittest.TestCase):
    def assertFails(self, message, built, debug=False):
        errors = policy.check_manifest(built, debug)
        self.assertEqual(1, len(errors), errors)
        self.assertIn(message, errors[0])

    def test_accepts_the_expected_manifests(self):
        self.assertEqual([], policy.check_manifest(manifest(), debug=False))
        debug = manifest(exported=policy.DEBUG_EXPORTED, debuggable="true")
        self.assertEqual([], policy.check_manifest(debug, debug=True))

    def test_rejects_permissions_a_library_merged_in(self):
        self.assertFails("unexpected permission android.permission.CAMERA",
                         manifest(permissions=policy.PERMISSIONS | {"android.permission.CAMERA"}))
        self.assertFails("unexpected permission android.permission.CAMERA",
                         manifest(outside=[element("uses-permission-sdk-23", name="android.permission.CAMERA")]))
        self.assertFails("no longer requests android.permission.INTERNET",
                         manifest(permissions=policy.PERMISSIONS - {"android.permission.INTERNET"}))

    def test_rejects_other_declared_permissions(self):
        self.assertFails("declares unexpected permission x.Y",
                         manifest(outside=[element("permission", name="x.Y", protectionLevel="0x00000002")]))
        self.assertFails("declares unexpected permission", manifest(outside=[
            element("permission", name=policy.PRIVATE_RECEIVER_PERMISSION, protectionLevel="0x00000000")]))

    def test_rejects_unexpected_exported_components(self):
        for kind in sorted(policy.COMPONENTS):
            with self.subTest(kind):
                self.assertFails("exports unexpected component x.Y", manifest(element(kind, name="x.Y", exported="true")))
        self.assertFails("x.Y", manifest(element("activity", name="x.Y", exported="@0x7f020000")))
        self.assertFails("x.Y", manifest(element("activity", element("intent-filter"), name="x.Y")))

    def test_accepts_private_components(self):
        self.assertEqual([], policy.check_manifest(manifest(
            element("activity", element("intent-filter"), name="x.Y", exported="false"),
            element("provider", name="x.Z")), debug=False))

    def test_rejects_an_exported_component_that_changed_or_lost_its_permission(self):
        tile = f"{policy.APP}.assistant.SnipQuickSettingsTileService"
        self.assertFails("with permission None", manifest(exported=policy.EXPORTED | {tile: None}))
        without = {name: value for name, value in policy.EXPORTED.items() if name != tile}
        self.assertFails(f"no longer exports {tile}", manifest(exported=without))

    def test_debug_probes_and_debuggable_are_rejected_in_release(self):
        errors = policy.check_manifest(manifest(exported=policy.DEBUG_EXPORTED), debug=False)
        self.assertEqual(2, len(errors), errors)
        self.assertFails("is debuggable", manifest(debuggable="true"))

    def test_rejects_weaker_application_settings(self):
        for name, value in [("allowBackup", "true"), ("fullBackupContent", None), ("usesCleartextTraffic", "true"),
                            ("dataExtractionRules", None), ("networkSecurityConfig", None),
                            ("memtagMode", None), ("memtagMode", "1")]:
            with self.subTest(name=name, value=value):
                self.assertFails(name, manifest(**{name: value}))
        self.assertFails("<activity> overrides memtagMode",
                         manifest(element("activity", name="x.Y", exported="false", memtagMode="0")))

    def test_refuses_output_it_cannot_read(self):
        with self.assertRaises(ValueError):
            policy.parse_xmltree("error: something changed")


class NetworkConfigTest(unittest.TestCase):
    def check(self, *lines):
        return policy.check_network_config(policy.parse_xmltree("\n".join(["E: network-security-config (line=2)", *lines])))

    def test_accepts_system_trust_without_cleartext(self):
        self.assertEqual([], self.check(
            "    E: base-config (line=3)", "      A: cleartextTrafficPermitted=false",
            "        E: trust-anchors (line=4)", "            E: certificates (line=5)",
            '              A: src="system" (Raw: "system")'))

    def test_rejects_cleartext_and_user_certificates(self):
        self.assertEqual(1, len(self.check("    E: base-config (line=3)")))
        self.assertEqual(1, len(self.check("    E: base-config (line=3)", "      A: cleartextTrafficPermitted=true")))
        base = ["    E: base-config (line=3)", "      A: cleartextTrafficPermitted=false"]
        self.assertIn("<domain-config>", self.check(
            *base, "    E: domain-config (line=4)", "      A: cleartextTrafficPermitted=true")[0])
        self.assertIn("trusts user", self.check(
            *base, "    E: debug-overrides (line=4)", "        E: certificates (line=5)",
            '          A: src="user" (Raw: "user")')[0])

    def test_finds_files_with_shortened_names(self):
        resources = "\n".join([
            "    resource 0x7f0d0001 xml/interaction_service", "      () (file) res/a.xml type=XML",
            "    resource 0x7f0d0002 xml/network_security_config", "      () (file) res/8G.xml type=XML",
            "      (v37) (file) res/9H.xml type=XML",
            "    resource 0x7f0d0003 xml/recognition_service", "      () (file) res/b.xml type=XML"])
        self.assertEqual(["res/8G.xml", "res/9H.xml"], policy.resource_files(resources, "0x7f0d0002"))


class ContentsTest(unittest.TestCase):
    def check(self, **entries):
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as apk:
            for name, data in entries.items():
                apk.writestr(name, data)
        with zipfile.ZipFile(buffer) as apk:
            return policy.check_contents(apk)

    def test_accepts_allowed_libraries_and_plain_strings(self):
        self.assertEqual([], self.check(**{
            "lib/arm64-v8a/libonnxruntime.so": b"", "classes2.dex": b"com.google.android.gms.provider.extra.PICK_IMAGES_MAX"}))

    def test_rejects_forbidden_code(self):
        for package in policy.FORBIDDEN_PACKAGES:
            with self.subTest(package):
                self.assertEqual(1, len(self.check(**{"classes2.dex": f"\0L{package}/Client;".encode()})))
        for name in ("lib/arm64-v8a/libother.so", "assets/libother.so", "play-services-basement.properties",
                     "assets/plugin.dex", "assets/plugin.jar"):
            with self.subTest(name):
                self.assertEqual(1, len(self.check(**{name: b""})))


if __name__ == "__main__":
    unittest.main()
