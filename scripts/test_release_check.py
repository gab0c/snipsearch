"""Checks for scripts/release-check.py, which release.yml runs before it builds, signs or publishes.

The workflow can't run before the maintainer pushes the first tag, so these tests are the only check of
the tag and version rules, the release notes, the prerelease decision and the certificate pin.
"""
import contextlib
import hashlib
import importlib.util
import io
import os
import re
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPT = Path(__file__).resolve().parent / "release-check.py"
spec = importlib.util.spec_from_file_location("release_check", SCRIPT)
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)

ROOT = SCRIPT.parent.parent
CERT = hashlib.sha256(b"release certificate").hexdigest()
OTHER_CERT = hashlib.sha256(b"another certificate").hexdigest()


def keytool_form(digest):
    """AB:CD:..., as keytool -list -v prints a SHA-256 fingerprint."""
    return ":".join(digest[i:i + 2] for i in range(0, len(digest), 2)).upper()


def security_md(value):
    return f"""# Security Policy

## Release signing

### Signing certificate

<!-- release.yml reads the fingerprint line below. -->
- Package: `com.snipsearch`
- Certificate SHA-256 fingerprint: {value}

To check a downloaded APK, see [Verify a release](#verify-a-release).
"""


def badging(name="com.snipsearch", version_code="1", version_name="1.0.0-rc.1"):
    """The start of `aapt2 dump badging` output for a release APK."""
    package = f"package: name='{name}'"
    if version_code is not None:
        package += f" versionCode='{version_code}'"
    if version_name is not None:
        package += f" versionName='{version_name}'"
    return (
        package + " platformBuildVersionName='17' platformBuildVersionCode='37' compileSdkVersion='37'"
        " compileSdkVersionCodename='17'\n"
        "minSdkVersion:'36'\n"
        "targetSdkVersion:'37'\n"
        "uses-permission: name='android.permission.INTERNET'\n"
        "application-label:'SnipSearch'\n"
        "native-code: 'arm64-v8a'\n"
    )


def print_certs(*digests, labels=None, verbose=False):
    """`apksigner verify --print-certs` output with one certificate block per digest.

    The labels default to build tools 36's "Signer #1", "Signer #2"... Build tools 37 label a block
    after the newest scheme that verified, such as "V3.0 Signer:" for the release APKs (v2 and v3).
    """
    labels = labels or [f"Signer #{number}" for number in range(1, len(digests) + 1)]
    lines = []
    if verbose:
        lines += ["Verifies", "Verified using v2 scheme (APK Signature Scheme v2): true",
                  f"Number of signers: {len(digests)}"]
    for label, digest in zip(labels, digests, strict=True):
        lines += [
            f"{label} certificate DN: CN=SnipSearch",
            f"{label} certificate SHA-256 digest: {digest}",
            f"{label} certificate SHA-1 digest: {hashlib.sha1(digest.encode()).hexdigest()}",
            f"{label} certificate MD5 digest: {hashlib.md5(digest.encode()).hexdigest()}",
        ]
        if verbose:
            lines += [f"{label} key algorithm: RSA", f"{label} public key SHA-256 digest: {OTHER_CERT}"]
    return "\n".join(lines) + "\n"


def run(*args, github_actions=False):
    """Run the command line, returning the exit code, stdout and stderr."""
    out, err = io.StringIO(), io.StringIO()
    environment = {"GITHUB_ACTIONS": "true" if github_actions else ""}
    with mock.patch.dict(os.environ, environment), contextlib.redirect_stdout(out), \
            contextlib.redirect_stderr(err):
        code = release.main([str(arg) for arg in args])
    return code, out.getvalue(), err.getvalue()


class TagTest(unittest.TestCase):
    def test_accepts_releases_and_release_candidates(self):
        for tag, version in [
            ("v1.0.0", "1.0.0"),
            ("v1.0.0-rc.1", "1.0.0-rc.1"),
            ("v0.10.2", "0.10.2"),
            ("v2.0.0-beta.2", "2.0.0-beta.2"),
            ("v10.20.30-rc.11", "10.20.30-rc.11"),
        ]:
            with self.subTest(tag):
                self.assertEqual(version, release.version_from_tag(tag))

    def test_rejects_tags_that_are_not_v_and_a_semantic_version(self):
        # v1.0.0rc1 matters most: it has no hyphen, so it would otherwise be published as Latest.
        for tag in ["1.0.0", "v1.0", "v1", "v1.0.0.0", "v01.0.0", "v1.00.0", "v1.0.0rc1", "v1.0.0-",
                    "v1.0.0-rc..1", "v1.0.0-rc.01", "v1.0.0+build.1", "v1.0.0 ", " v1.0.0", "V1.0.0",
                    "vv1.0.0", "v1.0.0/x", "translation-models-1", "v", ""]:
            with self.subTest(tag=tag), self.assertRaises(release.ReleaseCheckError):
                release.version_from_tag(tag)

    def test_only_versions_with_a_hyphen_are_prereleases(self):
        self.assertTrue(release.is_prerelease("1.0.0-rc.1"))
        self.assertTrue(release.is_prerelease("2.1.0-beta"))
        self.assertFalse(release.is_prerelease("1.0.0"))
        self.assertFalse(release.is_prerelease("10.0.1"))

    def test_prints_github_outputs(self):
        self.assertEqual((0, "version=1.0.0-rc.1\nprerelease=true\n", ""), run("tag", "v1.0.0-rc.1"))
        self.assertEqual((0, "version=1.0.0\nprerelease=false\n", ""), run("tag", "v1.0.0"))

    def test_prints_nothing_for_github_output_when_the_tag_is_invalid(self):
        code, out, err = run("tag", "v1.0.0rc1")
        self.assertEqual(1, code)
        self.assertEqual("", out)
        self.assertTrue(err.startswith("error: Release tags are v and a version"), err)


class ApkVersionTest(unittest.TestCase):
    def test_accepts_an_apk_with_the_tags_version(self):
        package = release.check_apk_version("v1.0.0-rc.1", badging())
        self.assertEqual(("com.snipsearch", "1.0.0-rc.1", "1"),
                         (package["name"], package["versionName"], package["versionCode"]))

    def test_rejects_a_versionName_that_differs_from_the_tag(self):
        for tag, version_name in [("v1.0.0", "1.0.0-rc.1"), ("v1.0.0-rc.1", "1.0.0"),
                                  ("v1.0.0-rc.2", "1.0.0-rc.1"), ("v1.0.0", "0.1.0")]:
            with self.subTest(tag=tag, version_name=version_name):
                with self.assertRaises(release.ReleaseCheckError) as caught:
                    release.check_apk_version(tag, badging(version_name=version_name))
                self.assertIn(repr(version_name), str(caught.exception))
                self.assertIn(tag, str(caught.exception))

    def test_rejects_another_package_or_missing_fields(self):
        for output in [badging(name="com.example"), badging(version_name=None), badging(version_code=None),
                       badging(version_code="0"), "ERROR: dump failed\n", ""]:
            with self.subTest(output=output[:60]), self.assertRaises(release.ReleaseCheckError):
                release.check_apk_version("v1.0.0-rc.1", output)

    def test_rejects_an_invalid_tag_before_reading_the_apk(self):
        with self.assertRaises(release.ReleaseCheckError):
            release.check_apk_version("1.0.0-rc.1", badging())

    def test_command_reads_badging_from_a_file(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory, "badging.txt")
            path.write_text(badging(version_code="3", version_name="1.0.0"), encoding="utf-8")
            self.assertEqual((0, "com.snipsearch versionName 1.0.0 versionCode 3\n", ""),
                             run("apk-version", "v1.0.0", path))
            code, out, err = run("apk-version", "v1.0.1", path)
            self.assertEqual((1, ""), (code, out))
            self.assertIn("needs versionName '1.0.1'", err)


CHANGELOG = """# Changelog

Release notes for each version, newest first.

<!-- Each version starts with a heading such as:
## 9.9.9
-->

## 1.1.0 - 2027-03-01

### Added

- Something new.

```text
## a shell comment in a code block, not a heading
```

~~~
# nor this
~~~

More about 1.1.0.

## 1.0.0

Stable notes.

## v1.0.0-rc.2

Second candidate.

## [1.0.0-rc.1]

First candidate.
<!-- hidden from the release page -->
""" + "Last line with a hard break.  \n"


class ReleaseNotesTest(unittest.TestCase):
    def test_returns_a_section_up_to_the_next_version(self):
        self.assertEqual("Stable notes.\n", release.release_notes(CHANGELOG, "1.0.0"))
        self.assertEqual("Second candidate.\n", release.release_notes(CHANGELOG, "1.0.0-rc.2"))

    def test_keeps_subheadings_and_code_blocks_that_look_like_headings(self):
        notes = release.release_notes(CHANGELOG, "1.1.0")
        self.assertTrue(notes.startswith("### Added\n\n- Something new.\n"), notes)
        self.assertIn("## a shell comment in a code block, not a heading\n", notes)
        self.assertIn("# nor this\n", notes)
        self.assertTrue(notes.endswith("More about 1.1.0.\n"), notes)

    def test_last_section_runs_to_the_end_without_comments(self):
        self.assertEqual("First candidate.\n\nLast line with a hard break.  \n",
                         release.release_notes(CHANGELOG, "1.0.0-rc.1"))

    def test_a_release_does_not_take_its_candidates_notes_or_the_reverse(self):
        changelog = "# Changelog\n\n## 1.0.0-rc.1\n\nCandidate.\n"
        with self.assertRaises(release.ReleaseCheckError):
            release.release_notes(changelog, "1.0.0")
        changelog = "# Changelog\n\n## 1.0.0\n\nRelease.\n"
        with self.assertRaises(release.ReleaseCheckError):
            release.release_notes(changelog, "1.0.0-rc.1")

    def test_rejects_a_missing_section(self):
        for version in ["2.0.0", "9.9.9", "1.0"]:  # 9.9.9 is only inside a comment
            with self.subTest(version), self.assertRaises(release.ReleaseCheckError) as caught:
                release.release_notes(CHANGELOG, version)
            self.assertIn(f'"## {version}"', str(caught.exception))

    def test_only_level_two_headings_start_a_version(self):
        with self.assertRaises(release.ReleaseCheckError):
            release.release_notes("# Changelog\n\n### 1.0.0\n\nNotes.\n", "1.0.0")
        with self.assertRaises(release.ReleaseCheckError):
            release.release_notes("# 1.0.0\n\nNotes.\n", "1.0.0")

    def test_a_level_one_heading_ends_a_section(self):
        changelog = "## 1.0.0\n\nNotes.\n\n# Older history\n\nArchived.\n"
        self.assertEqual("Notes.\n", release.release_notes(changelog, "1.0.0"))

    def test_rejects_duplicate_sections(self):
        changelog = "## 1.0.0\n\nOne.\n\n## [1.0.0] - 2027-01-01\n\nTwo.\n"
        with self.assertRaises(release.ReleaseCheckError) as caught:
            release.release_notes(changelog, "1.0.0")
        self.assertIn("2 sections", str(caught.exception))

    def test_rejects_empty_sections(self):
        for body in ["", "\n\n   \n", "<!-- TODO -->\n", "### Added\n\n### Fixed\n", "<!--\nnotes\n-->\n#\n"]:
            changelog = f"# Changelog\n\n## 1.0.0\n{body}\n## 0.9.0\n\nOlder.\n"
            with self.subTest(body=body), self.assertRaises(release.ReleaseCheckError) as caught:
                release.release_notes(changelog, "1.0.0")
            self.assertIn("is empty", str(caught.exception))

    def test_accepts_windows_line_endings(self):
        changelog = CHANGELOG.replace("\n", "\r\n")
        self.assertEqual("Stable notes.\n", release.release_notes(changelog, "1.0.0"))

    def test_command_prints_the_notes_for_a_tag(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory, "CHANGELOG.md")
            path.write_text(CHANGELOG, encoding="utf-8")
            self.assertEqual((0, "Stable notes.\n", ""), run("notes", "v1.0.0", "--changelog", path))
            code, out, err = run("notes", "v3.0.0", "--changelog", path)
            self.assertEqual((1, ""), (code, out))
            self.assertIn("no section for 3.0.0", err)
            code, _, err = run("notes", "1.0.0", "--changelog", path)
            self.assertEqual(1, code)
            self.assertIn("Release tags are v and a version", err)


class FingerprintTest(unittest.TestCase):
    def test_reads_keytools_form(self):
        self.assertEqual(CERT, release.pinned_fingerprint(security_md(f"`{keytool_form(CERT)}`")))

    def test_accepts_lowercase_and_apksigners_form(self):
        for value in [keytool_form(CERT).lower(), CERT, CERT.upper(), f" {keytool_form(CERT)} "]:
            with self.subTest(value):
                self.assertEqual(CERT, release.pinned_fingerprint(security_md(f"`{value}`")))

    def test_the_placeholder_fails_with_instructions(self):
        with self.assertRaises(release.ReleaseCheckError) as caught:
            release.pinned_fingerprint(security_md("`PENDING`"))
        self.assertIn("pins no signing certificate yet", str(caught.exception))
        self.assertIn("Before the first release", str(caught.exception))

    def test_rejects_values_that_are_not_sha256_fingerprints(self):
        sha1 = hashlib.sha1(b"certificate").hexdigest()
        for value, detail in [
            (f"`{keytool_form(sha1)}`", "got 40 hex digits"),  # keytool's SHA1: line
            (f"`{keytool_form(CERT)[:-3]}`", "got 62 hex digits"),
            (f"`{keytool_form(CERT)}:00`", "got 66 hex digits"),
            (f"`{CERT[:2]}:{CERT[2:]}`", "got 64 hex digits"),  # colons in the wrong places
            (f"`{keytool_form(CERT).replace(':', ' ')}`", "got 64 hex digits"),
            ("`unknown`", "got 0 hex digits"),
            ("``", "got 0 hex digits"),
            (keytool_form(CERT), "backticks"),
            (f"`{keytool_form(CERT)}` (2027)", "backticks"),
            ("`", "backticks"),
        ]:
            with self.subTest(value), self.assertRaises(release.ReleaseCheckError) as caught:
                release.pinned_fingerprint(security_md(value))
            self.assertIn(detail, str(caught.exception))

    def test_needs_exactly_one_fingerprint_line(self):
        pinned = f"- Certificate SHA-256 fingerprint: `{keytool_form(CERT)}`"
        for text, count in [
            ("# Security Policy\n", 0),
            (security_md(f"`{keytool_form(CERT)}`") + pinned + "\n", 2),
            (f"<!--\n{pinned}\n-->\n", 0),  # a commented-out line doesn't count
            (f"  {pinned}\n", 0),  # neither does an indented one
            (pinned.replace("SHA-256", "SHA256") + "\n", 0),
        ]:
            with self.subTest(count=count, text=text[:40]), self.assertRaises(release.ReleaseCheckError) as caught:
                release.pinned_fingerprint(text)
            self.assertIn(f"but has {count}", str(caught.exception))

    def test_ignores_commented_examples_beside_the_real_line(self):
        text = security_md(f"`{keytool_form(CERT)}`") + (
            f"<!-- Example:\n- Certificate SHA-256 fingerprint: `{keytool_form(OTHER_CERT)}`\n-->\n")
        self.assertEqual(CERT, release.pinned_fingerprint(text))

    def test_accepts_windows_line_endings(self):
        text = security_md(f"`{keytool_form(CERT)}`").replace("\n", "\r\n")
        self.assertEqual(CERT, release.pinned_fingerprint(text))

    def test_formats_fingerprints_as_keytool_does(self):
        self.assertEqual(keytool_form(CERT), release.format_fingerprint(CERT))
        self.assertEqual(keytool_form(CERT), release.format_fingerprint(keytool_form(CERT).lower()))
        self.assertEqual(32, len(release.format_fingerprint(CERT).split(":")))

    def test_command_prints_the_pin_or_fails_on_the_placeholder(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory, "SECURITY.md")
            path.write_text(security_md(f"`{CERT}`"), encoding="utf-8")
            self.assertEqual((0, keytool_form(CERT) + "\n", ""), run("fingerprint", "--security", path))
            path.write_text(security_md("`PENDING`"), encoding="utf-8")
            code, out, err = run("fingerprint", "--security", path, github_actions=True)
            self.assertEqual((1, ""), (code, out))
            self.assertTrue(err.startswith("::error::SECURITY.md pins no signing certificate yet"), err)


class SignerTest(unittest.TestCase):
    SECURITY = security_md(f"`{keytool_form(CERT)}`")
    # Build tools 37 label a lone signer after the newest scheme that verified it.
    LABELS_37 = ["V3.0 Signer:", "V2 Signer:", "V1 Signer:", "Signer:"]

    def test_accepts_the_pinned_certificate_from_build_tools_36_and_37(self):
        for labels in [None] + [[label] for label in self.LABELS_37]:
            with self.subTest(labels=labels):
                output = print_certs(CERT, labels=labels)
                self.assertEqual([CERT], release.reported_certificates(output))
                self.assertEqual(CERT, release.check_signers([output], self.SECURITY))
        self.assertEqual(CERT, release.check_signers([print_certs(CERT.upper())], security_md(f"`{CERT}`")))

    def test_ignores_public_key_digests_in_verbose_output(self):
        for labels in [None, ["V3.0 Signer:"]]:
            with self.subTest(labels=labels):
                output = print_certs(CERT, labels=labels, verbose=True)
                self.assertEqual(CERT, release.check_signers([output], self.SECURITY))

    def test_rejects_another_certificate(self):
        for labels in [None, ["V3.0 Signer:"]]:
            with self.subTest(labels=labels), self.assertRaises(release.ReleaseCheckError) as caught:
                release.check_signers([print_certs(CERT), print_certs(OTHER_CERT, labels=labels)], self.SECURITY)
            message = str(caught.exception)
            self.assertIn(f"apksigner reports certificate {keytool_form(OTHER_CERT)}", message)
            self.assertIn(f"SECURITY.md pins {keytool_form(CERT)}", message)

    def test_rejects_any_other_certificate_beside_the_pinned_one(self):
        outputs = {
            "second signer, 36": print_certs(CERT, OTHER_CERT),
            "second signer, 37": print_certs(CERT, OTHER_CERT, labels=["V2 Signer #1:", "V2 Signer #2:"]),
            "rotation from an older key, 36": print_certs(
                CERT, OTHER_CERT, labels=["Signer (minSdkVersion=33, maxSdkVersion=2147483647)",
                                          "Signer (minSdkVersion=24, maxSdkVersion=32)"]),
            "rotation from an older key, 37": print_certs(
                CERT, OTHER_CERT, labels=["V3.1 Signer: (minSdkVersion=33, maxSdkVersion=2147483647)",
                                          "V3.0 Signer: (minSdkVersion=24, maxSdkVersion=32)"]),
            "source stamp, 36": print_certs(CERT, OTHER_CERT, labels=["Signer #1", "Source Stamp Signer"]),
            "source stamp, 37": print_certs(CERT, OTHER_CERT, labels=["V3.0 Signer:", "Source Stamp Signer:"]),
        }
        for name, output in outputs.items():
            with self.subTest(name), self.assertRaises(release.ReleaseCheckError) as caught:
                release.check_signers([output], self.SECURITY)
            self.assertIn(keytool_form(OTHER_CERT), str(caught.exception))

    def test_every_reported_certificate_counts(self):
        repeated = print_certs(CERT, CERT, labels=["V3.1 Signer: (minSdkVersion=33, maxSdkVersion=2147483647)",
                                                   "V3.0 Signer: (minSdkVersion=24, maxSdkVersion=32)"])
        self.assertEqual([CERT, CERT], release.reported_certificates(repeated))
        self.assertEqual(CERT, release.check_signers([repeated], self.SECURITY))

    def test_rejects_output_without_a_valid_certificate(self):
        for output in ["DOES NOT VERIFY\nERROR: Missing META-INF/MANIFEST.MF\n", "", "V2 Signer: certificate DN: CN=x\n",
                       print_certs(CERT[:-1]), print_certs(CERT[:-1], labels=["V3.0 Signer:"]),
                       "V3.0 Signer: certificate SHA-256 digest:\n"]:
            with self.subTest(output=output[:80]), self.assertRaises(release.ReleaseCheckError):
                release.check_signers([output], self.SECURITY)

    def test_fails_while_security_md_has_no_pin(self):
        with self.assertRaises(release.ReleaseCheckError) as caught:
            release.check_signers([print_certs(CERT)], security_md("`PENDING`"))
        self.assertIn("pins no signing certificate yet", str(caught.exception))

    def test_command_checks_every_apk_and_prints_the_fingerprint(self):
        with tempfile.TemporaryDirectory() as directory:
            security = Path(directory, "SECURITY.md")
            security.write_text(self.SECURITY, encoding="utf-8")
            certs = []
            for name, digest in [("arm64-v8a", CERT), ("universal", CERT), ("x86_64", OTHER_CERT)]:
                certs.append(Path(directory, f"{name}.certs"))
                certs[-1].write_text(print_certs(digest), encoding="utf-8")
            self.assertEqual((0, keytool_form(CERT) + "\n", ""),
                             run("signer", *certs[:2], "--security", security))
            code, out, err = run("signer", *certs, "--security", security)
            self.assertEqual((1, ""), (code, out))
            self.assertIn(keytool_form(OTHER_CERT), err)


class CommandLineTest(unittest.TestCase):
    def test_reports_missing_files_as_errors(self):
        code, out, err = run("notes", "v1.0.0", "--changelog", ROOT / "no-such-changelog.md")
        self.assertEqual((1, ""), (code, out))
        self.assertIn("no-such-changelog.md", err)

    def test_escapes_workflow_command_data(self):
        out, err = io.StringIO(), io.StringIO()
        with mock.patch.dict(os.environ, {"GITHUB_ACTIONS": "true"}), contextlib.redirect_stdout(out), \
                contextlib.redirect_stderr(err):
            release.report("100% done\nnext line")
        self.assertEqual("::error::100%25 done%0Anext line\n", err.getvalue())
        self.assertEqual("", out.getvalue())


class RepositoryTest(unittest.TestCase):
    """The files release.yml reads at the tagged commit."""

    def app_version(self):
        gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        return re.search(r'^\s*versionName = "([^"]+)"$', gradle, re.MULTILINE).group(1)

    def test_app_version_is_a_release_version(self):
        version = self.app_version()
        self.assertEqual(version, release.version_from_tag(f"v{version}"))

    def test_changelog_has_release_notes_for_the_app_version(self):
        changelog = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
        self.assertTrue(release.release_notes(changelog, self.app_version()).strip())

    def test_changelog_links_are_absolute(self):
        # The notes are published on the release page, where relative links break.
        changelog = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
        for target in re.findall(r"\]\(([^)\s]+)", without_comments(changelog)):
            with self.subTest(target):
                self.assertTrue(target.startswith("https://"), target)

    def test_security_md_pins_a_fingerprint_or_the_placeholder(self):
        security = (ROOT / "SECURITY.md").read_text(encoding="utf-8")
        try:
            self.assertEqual(64, len(release.pinned_fingerprint(security)))
        except release.ReleaseCheckError as error:
            self.assertIn("pins no signing certificate yet", str(error))

    def test_security_md_has_the_section_the_readme_and_release_notes_link_to(self):
        security = (ROOT / "SECURITY.md").read_text(encoding="utf-8")
        self.assertRegex(security, r"(?m)^## Verify a release$")


def without_comments(text):
    return release.COMMENT_RE.sub("", text)


if __name__ == "__main__":
    unittest.main()
