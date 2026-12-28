#!/usr/bin/env python3
"""Host orchestrator, comparator, and reporter for the SnipSearch Text Regression & Benchmark Suite."""
from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
from pathlib import Path

from text_suite_lib import (
    DEFAULT_POLICY,
    PROFILES,
    ReconciliationError,
    StreamProtocolError,
    aggregate_ab_pairs,
    evaluate_against_policy,
    parse_instrument_stream,
    reconcile_and_aggregate,
    render_ab_markdown_summary,
    render_html_report,
    render_markdown_summary,
    sanitize_serial,
    sha256_hex_bytes,
)

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_POLICY_PATH = ROOT / "docs/benchmarks/text-suite/policy.json"
DEFAULT_CATALOG_ORDER = [
    "light_article_reader",
    "dark_mode_feed",
    "article_with_ads",
    "two_column_layout",
    "app_ui_settings_and_files",
    "chat_messaging_dark",
    "commerce_receipt_entities",
    "code_terminal_dense",
    "social_photo_overlay",
    "multilingual_typography",
    "nontext_icons_negative",
    "landscape_two_pane",
    "occluded_cropped_scaled",
    "cyrillic_article",
    "japanese_article",
    "korean_feed",
    "arabic_article",
    "hebrew_chat",
    "hindi_news",
    "thai_settings",
    "mixed_scripts",
]
NEGATIVE_ONLY_IDS = {"nontext_icons_negative"}


def _coerce_text(val: str | bytes | bytearray | None) -> str:
    if val is None:
        return ""
    if isinstance(val, (bytes, bytearray)):
        return bytes(val).decode("utf-8", errors="replace")
    return val


def _run_cmd(args: list[str], serial: str | None = None, check: bool = True, timeout: int = 300) -> subprocess.CompletedProcess[str]:
    safe_cmd = " ".join(sanitize_serial(a, serial) for a in args)
    try:
        return subprocess.run(args, cwd=ROOT, check=check, text=True, capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired as exc:
        msg = sanitize_serial(_coerce_text(exc.stdout) + "\n" + _coerce_text(exc.stderr), serial)
        raise RuntimeError(f"Command timed out after {timeout}s: {safe_cmd}\n{msg}") from None
    except subprocess.CalledProcessError as exc:
        msg = sanitize_serial(_coerce_text(exc.stdout) + "\n" + _coerce_text(exc.stderr), serial)
        hint = ""
        if "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in msg:
            hint = (
                "\nHint: The installed debug app was signed with a different debug.keystore. "
                "Verify ANDROID_USER_HOME matches the keystore that signed the installed build "
                "(do not blindly uninstall SnipSearch if preserving assistant settings)."
            )
        raise RuntimeError(f"Command failed ({exc.returncode}): {safe_cmd}\n{msg}{hint}") from None


def _adb_path() -> str:
    android_home = os.environ.get("ANDROID_HOME")
    if not android_home:
        raise RuntimeError("ANDROID_HOME is not set; invoke through scripts/with-android-env.sh")
    return str(Path(android_home) / "platform-tools/adb")


def _select_device(adb: str, requested_serial: str | None) -> str:
    out = _run_cmd([adb, "devices"]).stdout.splitlines()
    connected = []
    for line in out[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            connected.append(parts[0])
    if requested_serial:
        if requested_serial not in connected:
            raise RuntimeError("Requested Android target is missing or not in 'device' state")
        return requested_serial
    if len(connected) == 1:
        return connected[0]
    raise RuntimeError(f"Ambiguous or missing Android target ({len(connected)} online); pass --serial explicitly")


def _resolve_apks(abi: str) -> tuple[Path, Path]:
    debug_dir = ROOT / "app/build/outputs/apk/debug"
    test_meta = ROOT / "app/build/outputs/apk/androidTest/debug/output-metadata.json"
    if not test_meta.is_file():
        raise RuntimeError("Missing debugAndroidTest APK; run ./gradlew assembleDebug assembleDebugAndroidTest")
    test_info = json.loads(test_meta.read_text())
    test_apk = test_meta.parent / test_info["elements"][0]["outputFile"]

    app_meta = debug_dir / "output-metadata.json"
    if not app_meta.is_file():
        raise RuntimeError("Missing debug APK output-metadata.json; run ./gradlew assembleDebug")
    meta_obj = json.loads(app_meta.read_text())
    elements = meta_obj.get("elements", [])
    chosen = None
    for el in elements:
        for flt in el.get("filters", []):
            if flt.get("filterType") == "ABI" and flt.get("value") == abi:
                chosen = debug_dir / el["outputFile"]
                break
        if chosen:
            break
    if chosen is None:
        for el in elements:
            if not el.get("filters"):
                chosen = debug_dir / el["outputFile"]
                break
    if chosen is None or not chosen.is_file():
        raise RuntimeError(f"No matching debug APK found for ABI {abi} in {debug_dir}")
    if not test_apk.is_file():
        raise RuntimeError(f"Missing androidTest APK at {test_apk}")
    return chosen, test_apk


def _load_policy(path: Path | None) -> dict:
    p = path or DEFAULT_POLICY_PATH
    if p.is_file():
        return json.loads(p.read_text())
    return DEFAULT_POLICY


def _install_apks(
    adb: str,
    serial: str,
    app_apk: Path,
    test_apk: Path,
    allow_downgrade: bool = False,
    include_git_dirty: bool = True,
) -> dict[str, Any]:
    if not app_apk.is_file():
        raise RuntimeError(f"Missing app APK: {app_apk}")
    if not test_apk.is_file():
        raise RuntimeError(f"Missing instrumentation APK: {test_apk}")
    flags = ["install", "-r", "-t"] + (["-d"] if allow_downgrade else [])
    _run_cmd([adb, "-s", serial, *flags, str(app_apk)], serial=serial, timeout=180)
    _run_cmd([adb, "-s", serial, *flags, str(test_apk)], serial=serial, timeout=180)
    artifacts: dict[str, Any] = {
        "appApkSha256": sha256_hex_bytes(app_apk.read_bytes()),
        "testApkSha256": sha256_hex_bytes(test_apk.read_bytes()),
    }
    if include_git_dirty:
        artifacts["gitDirty"] = bool(_run_cmd(["git", "status", "--porcelain"], serial=serial).stdout.strip())
    return artifacts


def _execute_suite_on_device(
    adb: str,
    serial: str,
    profile_name: str,
    requested_fixtures: list[str],
    strict_fixture_subset: bool,
    git_commit: str,
    build_artifacts: dict[str, Any],
    cold_runs: int | None = None,
    warmups: int | None = None,
    warm_trials: int | None = None,
    skip_geometry_oracle: bool = False,
    skip_lifecycle: bool = False,
    export_previews: bool = False,
) -> dict[str, Any]:
    prof = PROFILES[profile_name]
    eff_cold_runs = prof["cold_runs"] if cold_runs is None else cold_runs
    eff_warmups = prof["warmups"] if warmups is None else warmups
    eff_warm_trials = prof["warm_trials"] if warm_trials is None else warm_trials

    positive_fixtures = [f for f in requested_fixtures if f not in NEGATIVE_ONLY_IDS]
    cold_fixture_id: str | None = None
    cold_probe_only = False
    if eff_cold_runs > 0:
        if positive_fixtures:
            cold_fixture_id = positive_fixtures[0]
        else:
            if strict_fixture_subset:
                raise RuntimeError("Preflight error: --strict-fixture-subset forbids adding a text-bearing cold probe for negative-only fixtures")
            cold_fixture_id = "light_article_reader" if "light_article_reader" in DEFAULT_CATALOG_ORDER else requested_fixtures[0]
            cold_probe_only = True

    cold_invocations = []
    for k in range(eff_cold_runs):
        inv_id = f"cold-{k}"
        res = _run_cmd(
            [
                adb, "-s", serial, "shell", "am", "instrument", "-r", "-w",
                "-e", "invocation_id", inv_id,
                "-e", "phase", "cold",
                "-e", "fixtures", cold_fixture_id,
                "-e", "cold_probe_only", "true" if cold_probe_only else "false",
                "com.snipsearch.test/com.snipsearch.textsuite.TextSuiteInstrumentation",
            ],
            serial=serial,
            timeout=300,
        )
        cold_invocations.append(parse_instrument_stream(res.stdout, expected_invocation_id=inv_id))

    include_oracle = not skip_geometry_oracle
    include_lifecycle = prof.get("require_lifecycle", False) and not skip_lifecycle
    skipped_checks: list[str] = []
    if skip_geometry_oracle:
        skipped_checks.append("geometryOracle")
    if skip_lifecycle:
        skipped_checks.append("lifecycleCheck")

    warm_res = _run_cmd(
        [
            adb, "-s", serial, "shell", "am", "instrument", "-r", "-w",
            "-e", "invocation_id", "warm-main",
            "-e", "phase", "accuracy" if eff_warm_trials == 0 else "warm",
            "-e", "fixtures", ",".join(requested_fixtures),
            "-e", "warmups", str(eff_warmups),
            "-e", "warm_trials", str(eff_warm_trials),
            "-e", "run_geometry_oracle", "true" if include_oracle else "false",
            "-e", "run_lifecycle_check", "true" if include_lifecycle else "false",
            "-e", "emit_previews", "true" if export_previews else "false",
            "com.snipsearch.test/com.snipsearch.textsuite.TextSuiteInstrumentation",
        ],
        serial=serial,
        timeout=600,
    )
    warm_inv = parse_instrument_stream(warm_res.stdout, expected_invocation_id="warm-main")

    return reconcile_and_aggregate(
        cold_invocations=cold_invocations,
        warm_invocation=warm_inv,
        requested_fixtures=requested_fixtures,
        cold_fixture_id=cold_fixture_id,
        cold_probe_only=cold_probe_only,
        profile_name=profile_name,
        git_commit=git_commit,
        build_type="debug",
        include_geometry_oracle=include_oracle,
        include_lifecycle=include_lifecycle,
        skipped_checks=skipped_checks,
        build_artifacts=build_artifacts,
        expected_cold_runs_override=cold_runs,
        expected_warm_trials_override=warm_trials,
    )


def cmd_run(args: argparse.Namespace) -> int:
    adb = _adb_path()
    serial = _select_device(adb, args.serial)
    abi = _run_cmd([adb, "-s", serial, "shell", "getprop", "ro.product.cpu.abi"], serial=serial).stdout.strip()
    git_commit = _run_cmd(["git", "rev-parse", "HEAD"], serial=serial).stdout.strip()

    if not args.skip_build:
        _run_cmd(["./gradlew", "--dependency-verification", "strict", "assembleDebug", "assembleDebugAndroidTest"], serial=serial, timeout=600)

    app_apk, test_apk = _resolve_apks(abi)
    build_artifacts = _install_apks(adb, serial, app_apk, test_apk)
    requested_fixtures = [f.strip() for f in args.fixtures.split(",") if f.strip()] if args.fixtures else list(DEFAULT_CATALOG_ORDER)

    report = _execute_suite_on_device(
        adb=adb,
        serial=serial,
        profile_name=args.profile,
        requested_fixtures=requested_fixtures,
        strict_fixture_subset=args.strict_fixture_subset,
        git_commit=git_commit,
        build_artifacts=build_artifacts,
        skip_geometry_oracle=args.skip_geometry_oracle,
        skip_lifecycle=args.skip_lifecycle,
        export_previews=args.export_previews,
    )

    baseline = json.loads(Path(args.compare).read_text()) if args.compare else None
    policy = _load_policy(Path(args.policy) if args.policy else None)
    evaluation = evaluate_against_policy(
        report,
        baseline=baseline,
        policy=policy,
        allow_incompatible=args.allow_incompatible,
        allow_partial_subset=args.allow_partial_subset,
    )
    report["evaluation"] = evaluation

    out_dir = Path(args.output_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "results.json").write_text(json.dumps(report, indent=2) + "\n")
    summary_md = render_markdown_summary(report, evaluation, baseline=baseline)
    (out_dir / "summary.md").write_text(summary_md + "\n")
    (out_dir / "report.html").write_text(render_html_report(report, evaluation, baseline=baseline))

    print(summary_md)
    if not evaluation["passed"]:
        print("FAILURES:", file=sys.stderr)
        for item in evaluation["failures"]:
            print(f"  - {item}", file=sys.stderr)
        return 1
    return 0


def _evaluate_and_render(report_path: Path, args: argparse.Namespace) -> int:
    report = json.loads(report_path.read_text())
    baseline = json.loads(Path(args.baseline).read_text()) if args.baseline else None
    policy = _load_policy(Path(args.policy) if args.policy else None)
    evaluation = evaluate_against_policy(
        report,
        baseline=baseline,
        policy=policy,
        allow_incompatible=args.allow_incompatible,
        allow_partial_subset=args.allow_partial_subset,
    )
    md = render_markdown_summary(report, evaluation, baseline=baseline)
    if args.summary_out:
        out_md = Path(args.summary_out)
        out_md.parent.mkdir(parents=True, exist_ok=True)
        out_md.write_text(md + "\n")
    if args.html_out:
        out_html = Path(args.html_out)
        out_html.parent.mkdir(parents=True, exist_ok=True)
        out_html.write_text(render_html_report(report, evaluation, baseline=baseline))
    print(md)
    return 0 if evaluation["passed"] else 1


def cmd_compare(args: argparse.Namespace) -> int:
    return _evaluate_and_render(Path(args.candidate), args)


def cmd_report(args: argparse.Namespace) -> int:
    return _evaluate_and_render(Path(args.results), args)


def cmd_compare_ab(args: argparse.Namespace) -> int:
    if args.pairs < 1:
        raise RuntimeError("--pairs must be >= 1")
    adb = _adb_path()
    serial = _select_device(adb, args.serial)
    requested_fixtures = [f.strip() for f in args.fixtures.split(",") if f.strip()] if args.fixtures else list(DEFAULT_CATALOG_ORDER)

    base_app = Path(args.base_apk)
    base_test = Path(args.base_test_apk)
    head_app = Path(args.head_apk)
    head_test = Path(args.head_test_apk)
    commits = {
        "base": args.base_commit or "unknown",
        "head": args.head_commit or "unknown",
    }

    out_dir = Path(args.output_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    pairs: list[dict[str, Any]] = []
    provenance: dict[str, dict[str, Any]] = {}

    for pair_idx in range(args.pairs):
        order = "base_then_head" if pair_idx % 2 == 0 else "head_then_base"
        seq = (
            [("base", base_app, base_test), ("head", head_app, head_test)]
            if order == "base_then_head"
            else [("head", head_app, head_test), ("base", base_app, base_test)]
        )
        pair_reports: dict[str, dict[str, Any]] = {}
        for label, app_apk, test_apk in seq:
            artifacts = _install_apks(
                adb,
                serial,
                app_apk,
                test_apk,
                allow_downgrade=args.allow_downgrade,
                include_git_dirty=False,
            )
            provenance[label] = {
                "gitCommit": commits[label],
                "appApkPath": str(app_apk),
                "testApkPath": str(test_apk),
                **artifacts,
            }
            rep = _execute_suite_on_device(
                adb=adb,
                serial=serial,
                profile_name="standard",
                requested_fixtures=requested_fixtures,
                strict_fixture_subset=bool(args.fixtures),
                git_commit=commits[label],
                build_artifacts=artifacts,
                cold_runs=args.cold_runs,
                warmups=args.warmups,
                warm_trials=args.warm_trials,
                skip_geometry_oracle=False,
                skip_lifecycle=False,
                export_previews=False,
            )
            (out_dir / f"pair-{pair_idx}-{label}.json").write_text(json.dumps(rep, indent=2) + "\n")
            pair_reports[label] = rep
        pairs.append({
            "pairIndex": pair_idx,
            "order": order,
            "base": pair_reports["base"],
            "head": pair_reports["head"],
        })

    ab_summary = aggregate_ab_pairs(pairs)
    ab_summary["provenance"] = provenance
    (out_dir / "ab-results.json").write_text(json.dumps(ab_summary, indent=2) + "\n")
    md = render_ab_markdown_summary(ab_summary)
    (out_dir / "ab-summary.md").write_text(md + "\n")
    print(md)
    return 0


def cmd_update_baseline(args: argparse.Namespace) -> int:
    report = json.loads(Path(args.candidate).read_text())
    expected_fixtures = (
        [item.strip() for item in args.expected_fixtures.split(",") if item.strip()]
        if args.expected_fixtures
        else list(DEFAULT_CATALOG_ORDER)
    )
    if not expected_fixtures:
        raise RuntimeError("Refusing to promote baseline: expected-fixtures list is empty")

    observed_ids = [f["fixtureId"] for f in report.get("fixtures", [])]
    observed_set = set(observed_ids)
    expected_set = set(expected_fixtures)
    if observed_set != expected_set or len(observed_ids) != len(observed_set):
        missing = sorted(expected_set - observed_set)
        extra = sorted(observed_set - expected_set)
        raise RuntimeError(
            f"Refusing to promote partial or unexpected fixture set (missing={missing}, extra={extra})"
        )

    out_path = Path(args.baseline)
    existing_baseline = json.loads(out_path.read_text()) if out_path.exists() else None
    policy = _load_policy(Path(args.policy) if args.policy else None)
    evaluation = evaluate_against_policy(
        report,
        baseline=existing_baseline,
        policy=policy,
        allow_incompatible=False,
        allow_partial_subset=False,
    )
    if not evaluation.get("baselineEligible", False):
        raise RuntimeError(
            "Refusing to promote baseline: " + "; ".join(evaluation.get("baselineIneligibleReasons") or ["ineligible"])
        )

    clean_baseline = {k: v for k, v in report.items() if k != "previews"}
    out_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = out_path.with_name(f".{out_path.name}.{os.getpid()}.tmp")
    try:
        tmp_path.write_text(json.dumps(clean_baseline, indent=2) + "\n")
        tmp_path.replace(out_path)
    finally:
        if tmp_path.exists():
            tmp_path.unlink(missing_ok=True)
    print(f"Updated baseline at {out_path}")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="subcommand", required=True)

    run_p = sub.add_parser("run", help="Build/install if needed, execute suite on device, and evaluate")
    run_p.add_argument("--serial", default=None)
    run_p.add_argument("--profile", choices=sorted(PROFILES.keys()), default="standard")
    run_p.add_argument("--fixtures", default=None, help="Comma-separated subset of fixture IDs")
    run_p.add_argument("--strict-fixture-subset", action="store_true")
    run_p.add_argument("--compare", default=None, help="Baseline JSON to compare against")
    run_p.add_argument("--policy", default=None)
    run_p.add_argument("--allow-incompatible", action="store_true")
    run_p.add_argument("--allow-partial-subset", action="store_true")
    run_p.add_argument("--output-dir", default="build/text-suite-report")
    run_p.add_argument("--export-previews", action="store_true")
    run_p.add_argument("--skip-build", action="store_true")
    run_p.add_argument("--skip-geometry-oracle", action="store_true")
    run_p.add_argument("--skip-lifecycle", action="store_true")
    run_p.set_defaults(func=cmd_run)

    cmp_p = sub.add_parser("compare", help="Compare a candidate results.json against a baseline & policy")
    cmp_p.add_argument("--candidate", required=True)
    cmp_p.add_argument("--baseline", default=None)
    cmp_p.add_argument("--policy", default=None)
    cmp_p.add_argument("--allow-incompatible", action="store_true")
    cmp_p.add_argument("--allow-partial-subset", action="store_true")
    cmp_p.add_argument("--summary-out", default=None)
    cmp_p.add_argument("--html-out", default=None)
    cmp_p.set_defaults(func=cmd_compare)

    rep_p = sub.add_parser("report", help="Render Markdown and HTML reports from an existing results.json")
    rep_p.add_argument("--results", required=True)
    rep_p.add_argument("--baseline", default=None)
    rep_p.add_argument("--policy", default=None)
    rep_p.add_argument("--allow-incompatible", action="store_true")
    rep_p.add_argument("--allow-partial-subset", action="store_true")
    rep_p.add_argument("--summary-out", default=None)
    rep_p.add_argument("--html-out", default=None)
    rep_p.set_defaults(func=cmd_report)

    ab_p = sub.add_parser("compare-ab", help="Run alternating AB/BA paired benchmarks between base and head APKs")
    ab_p.add_argument("--base-apk", required=True)
    ab_p.add_argument("--base-test-apk", required=True)
    ab_p.add_argument("--head-apk", required=True)
    ab_p.add_argument("--head-test-apk", required=True)
    ab_p.add_argument("--serial", default=None)
    ab_p.add_argument("--pairs", type=int, default=3)
    ab_p.add_argument("--fixtures", default=None)
    ab_p.add_argument("--cold-runs", type=int, default=1)
    ab_p.add_argument("--warmups", type=int, default=2)
    ab_p.add_argument("--warm-trials", type=int, default=5)
    ab_p.add_argument("--allow-downgrade", action="store_true")
    ab_p.add_argument("--base-commit", default=None, help="Explicit git revision label for base APKs (defaults to unknown)")
    ab_p.add_argument("--head-commit", default=None, help="Explicit git revision label for head APKs (defaults to unknown)")
    ab_p.add_argument("--output-dir", default="build/text-suite-ab")
    ab_p.set_defaults(func=cmd_compare_ab)

    upd_p = sub.add_parser("update-baseline", help="Promote a verified non-throttled run to a committed baseline JSON")
    upd_p.add_argument("--candidate", required=True)
    upd_p.add_argument("--baseline", required=True)
    upd_p.add_argument("--policy", default=None)
    upd_p.add_argument(
        "--expected-fixtures",
        default=None,
        help="Comma-separated expected fixture IDs (defaults to the full 21-fixture catalog)",
    )
    upd_p.set_defaults(func=cmd_update_baseline)

    return parser


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    try:
        return args.func(args)
    except (StreamProtocolError, ReconciliationError, RuntimeError) as exc:
        print(f"ERROR: {sanitize_serial(str(exc), getattr(args, 'serial', None))}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
