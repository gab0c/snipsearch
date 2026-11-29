"""Unit tests for text_suite_lib stream verification, inventory reconciliation, and regression gates."""
from __future__ import annotations

import base64
import contextlib
import copy
import importlib.util
import io
import json
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import zipfile
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from text_suite_lib import (
    DEFAULT_POLICY,
    PROTOCOL_VERSION,
    ReconciliationError,
    StreamProtocolError,
    aggregate_ab_pairs,
    evaluate_against_policy,
    parse_instrument_stream,
    reconcile_and_aggregate,
    render_html_report,
    render_markdown_summary,
    sanitize_png_base64,
    sha256_hex_bytes,
    sha256_hex_str,
)


def _minimal_valid_png_b64() -> str:
    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", 1, 1, 8, 6, 0, 0, 0)
    idat = zlib.compress(b"\x00\x00\x00\x00\x00")
    raw = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", idat) + chunk(b"IEND", b"")
    return base64.b64encode(raw).decode("ascii")


def _encode_stream(inv_id: str, events: list[tuple[str, str, int, int, str]], passed: bool = True, include_complete: bool = True, result_code: int = -1) -> str:
    lines: list[str] = []
    manifest: list[str] = []
    for seq, (ev_type, ev_id, part, total_parts, payload) in enumerate(events):
        h = sha256_hex_str(payload)
        manifest.append(f"{seq}:{ev_type}:{ev_id}:{part}:{total_parts}:{h}")
        lines.extend(_bundle_lines(inv_id, seq, ev_type, ev_id, part, total_parts, h, payload))
    if include_complete:
        comp_payload = json.dumps({
            "passed": passed,
            "expectedEvents": len(manifest),
            "completedFixtures": [ev_id for ev_type, ev_id, *_ in events if ev_type == "FIXTURE_END"],
            "manifestSha256": sha256_hex_str("\n".join(manifest)),
        }, separators=(",", ":"))
        lines.extend(_bundle_lines(inv_id, len(events), "COMPLETE", "complete", 0, 1, sha256_hex_str(comp_payload), comp_payload))
    lines.append(f"INSTRUMENTATION_RESULT: passed={'true' if passed else 'false'}")
    lines.append(f"INSTRUMENTATION_CODE: {result_code}")
    return "\n".join(lines) + "\n"


def _bundle_lines(inv: str, seq: int, ev_type: str, ev_id: str, part: int, total_parts: int, h: str, payload: str) -> list[str]:
    return [
        f"INSTRUMENTATION_STATUS: snip_proto={PROTOCOL_VERSION}",
        f"INSTRUMENTATION_STATUS: snip_inv={inv}",
        f"INSTRUMENTATION_STATUS: snip_seq={seq}",
        f"INSTRUMENTATION_STATUS: snip_type={ev_type}",
        f"INSTRUMENTATION_STATUS: snip_id={ev_id}",
        f"INSTRUMENTATION_STATUS: snip_part={part}",
        f"INSTRUMENTATION_STATUS: snip_total_parts={total_parts}",
        f"INSTRUMENTATION_STATUS: snip_sha256={h}",
        f"INSTRUMENTATION_STATUS: snip_payload={payload}",
        "INSTRUMENTATION_STATUS_CODE: 0",
    ]


def _sample_fixture_payload(
    fixture_id: str,
    phase: str,
    trial_indices: list[int],
    reused: bool,
    word_f1: float = 1.0,
    gesture_passed: int = 1,
    missed_word: bool = False,
    interactive_before: bool | None = True,
    interactive_after: bool | None = True,
    digest: str | None = "a" * 64,
    copy_ms: int | None = 5,
) -> dict:
    gt_words = 10
    pred_words = 9 if missed_word else 10
    tp = 9 if missed_word else 10
    trials = [
        {
            "trialIndex": idx,
            "phase": phase,
            "wallTotalMs": 220.0 + idx,
            "copyMs": copy_ms,
            "engineReadyInitMs": 0 if reused else 40,
            "detectAndRegionMs": 95,
            "postDetectRemainderMs": 120.0 + idx,
            "detectedRegionCount": 4,
            "outputLineCount": 4,
            "outputWordCount": pred_words,
            "reusedEngine": reused,
            "outputDigestSha256": digest,
            "thermalBefore": 0,
            "thermalAfter": 0,
            "interactiveBefore": interactive_before,
            "interactiveAfter": interactive_after,
            "nativeHeapDeltaBytes": 0,
        }
        for idx in trial_indices
    ]
    acc_pol = DEFAULT_POLICY["accuracy"]
    req_g = (acc_pol.get("requiredGatedGestureIds") or {}).get(fixture_id) or [f"{fixture_id}_g0"]
    gesture_results = [
        {
            "id": gid,
            "kind": "DRAG_LTR",
            "expectation": "GATED_PASS",
            "passed": False if (gesture_passed == 0 and idx == 0) else True,
            "expectedText": "ok",
            "actualSelectedText": "wrong" if (gesture_passed == 0 and idx == 0) else "ok",
            "actualIsImageCrop": False,
            "leakedTerms": [],
        }
        for idx, gid in enumerate(req_g)
    ]
    req_crops = (acc_pol.get("requiredCropCheckIds") or {}).get(fixture_id) or []
    crop_results = [{"id": cid, "passed": True, "actualWords": []} for cid in req_crops]
    req_qrs = (acc_pol.get("requiredQrCheckIds") or {}).get(fixture_id) or []
    qr_results = [{"id": qid, "passed": True, "actualKind": "QR_CODE", "actualValue": "ok"} for qid in req_qrs]
    assist_total = max(1, (acc_pol.get("requiredAssistCaseCounts") or {}).get(fixture_id, 0))
    return {
        "fixtureId": fixture_id,
        "title": fixture_id,
        "category": "MULTI_COLUMN",
        "width": 1080,
        "height": 2340,
        "density": 2.625,
        "fontScale": 1.0,
        "darkMode": False,
        "phase": phase,
        "isColdProbeOnly": False,
        "inputBitmapSha256": "b" * 64,
        "warmupCount": 1,
        "accuracy": {
            "isNegativeControl": False,
            "isCritical": True,
            "gtWords": gt_words,
            "gtLines": 4,
            "predWords": pred_words,
            "predLines": 4,
            "outputDigestSha256": digest,
            "localizationCount": tp,
            "localizationRecall": tp / gt_words,
            "meanInkIoU": 0.90,
            "medianInkIoU": 0.91,
            "medianTargetIoU": 0.94,
            "inkIou50Rate": 1.0,
            "medianCenterOffsetPx": 1.0,
            "maxCenterOffsetPx": 2.0,
            "targetBoxHitRate": 1.0,
            "exactWordMatch": {"tp": tp, "fp": 0, "fn": gt_words - tp, "gtWords": gt_words, "predWords": pred_words, "precision": 1.0, "recall": tp / gt_words, "f1": word_f1},
            "normalizedWordMatch": {"tp": tp, "fp": 0, "fn": gt_words - tp, "gtWords": gt_words, "predWords": pred_words, "precision": 1.0, "recall": tp / gt_words, "f1": word_f1},
            "exactCer": 0.0 if not missed_word else 0.1,
            "exactCharAccuracy": 1.0 if not missed_word else 0.9,
            "exactEditOps": 0 if not missed_word else 5,
            "normalizedCer": 0.0 if not missed_word else 0.1,
            "normalizedCharAccuracy": 1.0 if not missed_word else 0.9,
            "normalizedEditOps": 0 if not missed_word else 5,
            "refCodePoints": 50,
            "recognizedLines": 4,
            "recognizedLineRecall": 1.0,
            "concordantOrderPairs": 6,
            "totalOrderPairs": 6,
            "readingOrderConcordance": 1.0,
            "outOfBoundsWordCount": 0,
            "nonTextZoneFalsePositives": 0,
            "falsePositiveWordCount": 0,
            "falsePositiveCharCount": 0,
            "negativeControlPassed": False,
            "hasNegativeControl": False,
            "crossColumnMergeCount": 0,
            "assistCorrectedWordF1": word_f1,
            "assistCorrectedCer": 0.0,
            "assistCorrectionCasesPassed": assist_total,
            "assistCorrectionCasesTotal": assist_total,
            "entityPrecision": 1.0,
            "entityRecall": 1.0,
            "entityF1": 1.0,
            "forbiddenEntityViolations": 0,
            "qrChecksPassed": len(qr_results),
            "qrChecksTotal": len(qr_results),
            "gatedGesturesPassed": sum(1 for g in gesture_results if g["passed"]),
            "gatedGesturesTotal": len(gesture_results),
            "gestureResults": gesture_results,
            "cropCheckResults": crop_results,
            "qrCheckResults": qr_results,
        },
        "trials": trials,
    }


def _fixture_events(fixture_obj: dict) -> list[tuple[str, str, int, int, str]]:
    raw = json.dumps(fixture_obj, separators=(",", ":")).encode("utf-8")
    b64 = base64.b64encode(raw).decode("ascii")
    mid = max(1, len(b64) // 2)
    parts = [b64[:mid], b64[mid:]] if mid < len(b64) else [b64]
    evts = [("FIXTURE_CHUNK", fixture_obj["fixtureId"], i, len(parts), p) for i, p in enumerate(parts)]
    evts.append((
        "FIXTURE_END",
        fixture_obj["fixtureId"],
        0,
        1,
        json.dumps({"totalBytes": len(raw), "totalParts": len(parts), "sha256": sha256_hex_bytes(raw)}, separators=(",", ":")),
    ))
    return evts


def _meta_json(inv_id: str, phase: str) -> str:
    return json.dumps({
        "schemaVersion": "1.0.0",
        "protocolVersion": PROTOCOL_VERSION,
        "fixtureCatalogVersion": "1.0.0",
        "scorerVersion": "1.0.0",
        "normalizationVersion": "1.0.0",
        "invocationId": inv_id,
        "phase": phase,
        "deviceModel": "Pixel 7 Pro",
        "androidApi": 37,
        "abi": "arm64-v8a",
        "modelAssets": {"detSha256": "d1", "recSha256": "r1", "keysSha256": "k1"},
        "requestedFixtures": ["two_column_layout"],
    }, separators=(",", ":"))


def _build_standard_report(
    fixture_ids: list[str] | None = None,
    interactive_before: bool | None = True,
    interactive_after: bool | None = True,
    include_oracle: bool = True,
    include_lifecycle: bool = True,
) -> dict:
    fids = fixture_ids or ["two_column_layout"]
    cold_invs = [
        parse_instrument_stream(_encode_stream(f"cold-{k}", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json(f"cold-{k}", "cold")),
            *_fixture_events(_sample_fixture_payload(fids[0], "cold", [0], reused=False, interactive_before=interactive_before, interactive_after=interactive_after)),
        ]), f"cold-{k}")
        for k in range(2)
    ]
    warm_events = [
        ("BEGIN", "begin", 0, 1, "{}"),
        ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
    ]
    if include_oracle:
        warm_events.append(("GEOMETRY_ORACLE", "geometry_oracle", 0, 1, '{"passed":true}'))
    for fid in fids:
        warm_events.extend(_fixture_events(_sample_fixture_payload(fid, "warm", list(range(7)), reused=True, interactive_before=interactive_before, interactive_after=interactive_after)))
    if include_lifecycle:
        warm_events.append(("LIFECYCLE", "lifecycle", 0, 1, '{"passed":true}'))
    warm_inv = parse_instrument_stream(_encode_stream("warm-main", warm_events), "warm-main")
    return reconcile_and_aggregate(
        cold_invs,
        warm_inv,
        fids,
        fids[0],
        False,
        "standard",
        "abc",
        "debug",
        include_geometry_oracle=include_oracle,
        include_lifecycle=include_lifecycle,
    )


class TextSuiteLibTest(unittest.TestCase):
    def test_parses_and_reconciles_valid_standard_report_as_baseline_eligible(self):
        report = _build_standard_report()
        ev = evaluate_against_policy(report, baseline=None, policy=DEFAULT_POLICY)
        self.assertTrue(ev["passed"])
        self.assertTrue(ev["baselineEligible"])
        md = render_markdown_summary(report, ev)
        self.assertIn("two_column_layout", md)
        html_out = render_html_report(report, ev)
        self.assertIn("SnipSearch Text Test Suite", html_out)

    def test_missing_required_oracle_or_lifecycle_fails_standard_evaluation_and_promotion(self):
        no_oracle = _build_standard_report(include_oracle=False)
        ev1 = evaluate_against_policy(no_oracle, baseline=None, policy=DEFAULT_POLICY)
        self.assertFalse(ev1["passed"])
        self.assertFalse(ev1["baselineEligible"])
        self.assertTrue(any("geometryOracle check is missing" in f for f in ev1["failures"]))

        no_life = _build_standard_report(include_lifecycle=False)
        ev2 = evaluate_against_policy(no_life, baseline=None, policy=DEFAULT_POLICY)
        self.assertFalse(ev2["passed"])
        self.assertFalse(ev2["baselineEligible"])
        self.assertTrue(any("lifecycleCheck is missing" in f for f in ev2["failures"]))

    def test_noninteractive_or_unknown_display_blocks_promotion_and_skips_perf_gate(self):
        base = _build_standard_report()
        for ib, ia in [(False, True), (True, False), (None, True)]:
            cand = _build_standard_report(interactive_before=ib, interactive_after=ia)
            cand["coldBenchmark"]["trials"][0]["wallTotalMs"] = 9999.0
            cand["coldBenchmark"]["stats"]["median"] = 9999.0
            ev = evaluate_against_policy(cand, baseline=base, policy=DEFAULT_POLICY)
            self.assertTrue(ev["passed"])  # perf downgraded to warning
            self.assertFalse(ev["performanceGated"])
            self.assertFalse(ev["baselineEligible"])
            self.assertTrue(any("Non-interactive or unknown display state" in w for w in ev["warnings"]))

    def test_subset_comparison_fails_by_default_and_recomputes_when_allowed(self):
        full_base = _build_standard_report(fixture_ids=["light_article_reader", "two_column_layout"])
        subset_cand = _build_standard_report(fixture_ids=["two_column_layout"])

        ev_strict = evaluate_against_policy(subset_cand, baseline=full_base, policy=DEFAULT_POLICY)
        self.assertFalse(ev_strict["passed"])
        self.assertEqual("WORKLOAD_MISMATCH", ev_strict["compatibility"])
        self.assertFalse(ev_strict["baselineEligible"])

        ev_partial = evaluate_against_policy(subset_cand, baseline=full_base, policy=DEFAULT_POLICY, allow_partial_subset=True)
        self.assertTrue(ev_partial["passed"])
        self.assertEqual("PARTIAL_SUBSET", ev_partial["compatibility"])
        self.assertTrue(ev_partial["partialSubset"])
        self.assertFalse(ev_partial["baselineEligible"])

        # Same fixtures, different cold probe -> COLD_PROBE_MISMATCH
        diff_cold = copy.deepcopy(full_base)
        diff_cold["coldBenchmark"]["fixtureId"] = "two_column_layout"
        ev_cold = evaluate_against_policy(diff_cold, baseline=full_base, policy=DEFAULT_POLICY)
        self.assertFalse(ev_cold["passed"])
        self.assertEqual("COLD_PROBE_MISMATCH", ev_cold["compatibility"])

    def test_catches_missing_seq_dup_meta_fatal_error_corrupt_sha_and_missing_digest_or_timing(self):
        fx = _sample_fixture_payload("two_column_layout", "warm", [0, 1, 2], reused=True)
        base_events = [
            ("BEGIN", "begin", 0, 1, '{"invocationId":"warm-main"}'),
            ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
            *_fixture_events(fx),
        ]
        # Truncated (no COMPLETE)
        with self.assertRaises(StreamProtocolError):
            parse_instrument_stream(_encode_stream("warm-main", base_events, include_complete=False))

        # Corrupted SHA-256
        valid = _encode_stream("warm-main", base_events)
        with self.assertRaises(StreamProtocolError):
            parse_instrument_stream(valid.replace("snip_payload=", "snip_payload=X", 1))

        # Duplicate META
        dup_meta = [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
            ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
            *_fixture_events(fx),
        ]
        with self.assertRaises(StreamProtocolError):
            parse_instrument_stream(_encode_stream("warm-main", dup_meta))

        # Fatal ERROR event even when COMPLETE says passed=true
        with_err = base_events + [("ERROR", "error", 0, 1, '{"errorType":"RuntimeException"}')]
        with self.assertRaises(StreamProtocolError):
            parse_instrument_stream(_encode_stream("warm-main", with_err, passed=True))

        # Missing outputDigestSha256 and missing copyMs fail reconciliation
        cold_inv = parse_instrument_stream(_encode_stream("cold-0", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("cold-0", "cold")),
            *_fixture_events(_sample_fixture_payload("two_column_layout", "cold", [0], reused=False)),
        ]), "cold-0")

        no_digest_fx = _sample_fixture_payload("two_column_layout", "warm", [0, 1, 2], reused=True, digest=None)
        no_digest_inv = parse_instrument_stream(_encode_stream("warm-main", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
            ("GEOMETRY_ORACLE", "geometry_oracle", 0, 1, '{"passed":true}'),
            *_fixture_events(no_digest_fx),
        ]), "warm-main")
        with self.assertRaises(ReconciliationError):
            reconcile_and_aggregate([cold_inv], no_digest_inv, ["two_column_layout"], "two_column_layout", False, "quick", "abc", "debug", True, False)

        no_timing_fx = _sample_fixture_payload("two_column_layout", "warm", [0, 1, 2], reused=True, copy_ms=None)
        no_timing_inv = parse_instrument_stream(_encode_stream("warm-main", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
            ("GEOMETRY_ORACLE", "geometry_oracle", 0, 1, '{"passed":true}'),
            *_fixture_events(no_timing_fx),
        ]), "warm-main")
        with self.assertRaises(ReconciliationError):
            reconcile_and_aggregate([cold_inv], no_timing_inv, ["two_column_layout"], "two_column_layout", False, "quick", "abc", "debug", True, False)

    def test_reconciler_catches_omitted_warm_trial_even_when_complete_and_hashes_valid(self):
        cold_fx = _sample_fixture_payload("two_column_layout", "cold", [0], reused=False)
        cold_inv = parse_instrument_stream(_encode_stream("cold-0", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("cold-0", "cold")),
            *_fixture_events(cold_fx),
        ]), "cold-0")
        warm_fx_incomplete = _sample_fixture_payload("two_column_layout", "warm", [0, 1], reused=True)
        warm_inv = parse_instrument_stream(_encode_stream("warm-main", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
            *_fixture_events(warm_fx_incomplete),
        ]), "warm-main")
        with self.assertRaises(ReconciliationError):
            reconcile_and_aggregate([cold_inv], warm_inv, ["two_column_layout"], "two_column_layout", False, "quick", "abc", "debug", False, False)

    def test_comparator_catches_missed_word_and_wrong_column_selection(self):
        cold_fx = _sample_fixture_payload("two_column_layout", "cold", [0], reused=False)
        cold_inv = parse_instrument_stream(_encode_stream("cold-0", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("cold-0", "cold")),
            *_fixture_events(cold_fx),
        ]), "cold-0")

        base_warm = _sample_fixture_payload("two_column_layout", "warm", [0, 1, 2], reused=True, word_f1=1.0, gesture_passed=1)
        base_inv = parse_instrument_stream(_encode_stream("warm-main", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
            ("GEOMETRY_ORACLE", "geometry_oracle", 0, 1, '{"passed":true}'),
            *_fixture_events(base_warm),
        ]), "warm-main")
        baseline = reconcile_and_aggregate([cold_inv], base_inv, ["two_column_layout"], "two_column_layout", False, "quick", "abc", "debug", True, False)

        missed_warm = _sample_fixture_payload("two_column_layout", "warm", [0, 1, 2], reused=True, word_f1=0.947, gesture_passed=1, missed_word=True)
        missed_inv = parse_instrument_stream(_encode_stream("warm-main", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
            ("GEOMETRY_ORACLE", "geometry_oracle", 0, 1, '{"passed":true}'),
            *_fixture_events(missed_warm),
        ]), "warm-main")
        missed_report = reconcile_and_aggregate([cold_inv], missed_inv, ["two_column_layout"], "two_column_layout", False, "quick", "def", "debug", True, False)
        ev_missed = evaluate_against_policy(missed_report, baseline=baseline, policy=DEFAULT_POLICY)
        self.assertFalse(ev_missed["passed"])
        self.assertTrue(any("exactWordF1 dropped" in f for f in ev_missed["failures"]))

        wrong_col_warm = _sample_fixture_payload("two_column_layout", "warm", [0, 1, 2], reused=True, word_f1=1.0, gesture_passed=0)
        wrong_col_inv = parse_instrument_stream(_encode_stream("warm-main", [
            ("BEGIN", "begin", 0, 1, "{}"),
            ("META", "meta", 0, 1, _meta_json("warm-main", "warm")),
            ("GEOMETRY_ORACLE", "geometry_oracle", 0, 1, '{"passed":true}'),
            *_fixture_events(wrong_col_warm),
        ]), "warm-main")
        wrong_col_report = reconcile_and_aggregate([cold_inv], wrong_col_inv, ["two_column_layout"], "two_column_layout", False, "quick", "ghi", "debug", True, False)
        ev_wrong = evaluate_against_policy(wrong_col_report, baseline=baseline, policy=DEFAULT_POLICY)
        self.assertFalse(ev_wrong["passed"])
        self.assertTrue(any("gated gestures" in f for f in ev_wrong["failures"]))

    def test_html_boundary_sanitizes_png_and_rejects_injected_svg_or_payloads(self):
        valid_b64 = _minimal_valid_png_b64()
        self.assertEqual(valid_b64, sanitize_png_base64(valid_b64))
        with self.assertRaises(ValueError):
            sanitize_png_base64(base64.b64encode(b'"><script>alert(1)</script>').decode("ascii"))
        with self.assertRaises(ValueError):
            sanitize_png_base64('"><script>alert(1)</script>')

        report = _build_standard_report()
        ev = evaluate_against_policy(report, baseline=None, policy=DEFAULT_POLICY)
        bad_png_report = copy.deepcopy(report)
        bad_png_report["previews"] = {"two_column_layout": {"pngBase64": '"><img src=x onerror=alert(1)>', "overlay": {"width": 100, "height": 100}}}
        with self.assertRaises(ValueError):
            render_html_report(bad_png_report, ev)

        bad_svg_report = copy.deepcopy(report)
        bad_svg_report["previews"] = {
            "two_column_layout": {
                "pngBase64": valid_b64,
                "overlay": {"width": "100\"><script>", "height": 100, "gtWords": []},
            }
        }
        with self.assertRaises(ValueError):
            render_html_report(bad_svg_report, ev)

    def test_host_ci_summary_marks_device_checks_not_run(self):
        md = render_markdown_summary({}, {"passed": True}, host_only=True)
        self.assertIn("NOT RUN (host CI)", md)

    def test_cli_update_baseline_rejects_partial_candidate_against_existing_or_expected_inventory(self):
        script = Path(__file__).resolve().parent / "run-text-suite.py"
        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp = Path(tmp_dir)
            base_path = tmp / "baseline.json"
            full_base = _build_standard_report(fixture_ids=["light_article_reader", "two_column_layout"])
            original_bytes = json.dumps(full_base, indent=2) + "\n"
            base_path.write_text(original_bytes)

            # (a) 1-fixture candidate vs existing 2-fixture baseline fails and leaves destination untouched
            cand_partial_path = tmp / "cand-partial.json"
            cand_partial = _build_standard_report(fixture_ids=["two_column_layout"])
            cand_partial_path.write_text(json.dumps(cand_partial))

            proc_partial = subprocess.run(
                [
                    sys.executable,
                    str(script),
                    "update-baseline",
                    "--candidate",
                    str(cand_partial_path),
                    "--baseline",
                    str(base_path),
                    "--expected-fixtures",
                    "light_article_reader,two_column_layout",
                ],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(0, proc_partial.returncode)
            self.assertEqual(original_bytes, base_path.read_text())

            # (b) Even without --expected-fixtures mismatch, 1-fixture vs existing 2-fixture fails against destination
            proc_existing_mismatch = subprocess.run(
                [
                    sys.executable,
                    str(script),
                    "update-baseline",
                    "--candidate",
                    str(cand_partial_path),
                    "--baseline",
                    str(base_path),
                    "--expected-fixtures",
                    "two_column_layout",
                ],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(0, proc_existing_mismatch.returncode)
            self.assertEqual(original_bytes, base_path.read_text())

            # (c) First-time partial candidate missing full catalog fails when destination does not exist
            fresh_path = tmp / "fresh-baseline.json"
            proc_fresh_partial = subprocess.run(
                [
                    sys.executable,
                    str(script),
                    "update-baseline",
                    "--candidate",
                    str(cand_partial_path),
                    "--baseline",
                    str(fresh_path),
                ],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(0, proc_fresh_partial.returncode)
            self.assertFalse(fresh_path.exists())

            # (d) Valid matching full standard candidate succeeds and strips previews
            full_cand = _build_standard_report(fixture_ids=["light_article_reader", "two_column_layout"])
            full_cand["previews"] = {"two_column_layout": {"pngBase64": _minimal_valid_png_b64()}}
            full_cand_path = tmp / "cand-full.json"
            full_cand_path.write_text(json.dumps(full_cand))
            proc_ok = subprocess.run(
                [
                    sys.executable,
                    str(script),
                    "update-baseline",
                    "--candidate",
                    str(full_cand_path),
                    "--baseline",
                    str(fresh_path),
                    "--expected-fixtures",
                    "light_article_reader,two_column_layout",
                ],
                capture_output=True,
                text=True,
            )
            self.assertEqual(0, proc_ok.returncode, msg=proc_ok.stderr)
            written = json.loads(fresh_path.read_text())
            self.assertNotIn("previews", written)
            self.assertEqual(
                ["light_article_reader", "two_column_layout"],
                [f["fixtureId"] for f in written["fixtures"]],
            )

    def test_crop_check_failure_fails_standard_evaluation(self):
        rep = _build_standard_report(fixture_ids=["light_article_reader", "occluded_cropped_scaled"])
        rep["fixtures"][1]["accuracy"]["cropCheckResults"] = [
            {"id": "crop_upper_visible_exact", "passed": True, "actualWords": ["Visible"]},
            {"id": "crop_empty_bottom_margin", "passed": False, "actualWords": ["leak"]},
        ]
        ev = evaluate_against_policy(rep, baseline=None, policy=DEFAULT_POLICY)
        self.assertFalse(ev["passed"])
        self.assertFalse(ev["baselineEligible"])
        self.assertTrue(any("cropCheckResults 1/2" in f for f in ev["failures"]))

    def test_aggregate_ab_pairs_computes_paired_deltas_iqr_and_signs(self):
        def make_run(warm_deltas: list[float], cold_ms: float, f1_delta: float = 0.0):
            r = _build_standard_report(fixture_ids=["light_article_reader", "two_column_layout"])
            r["coldBenchmark"]["stats"]["median"] = cold_ms
            for fx, wm in zip(r["fixtures"], warm_deltas):
                fx["warmStats"]["wallTotalMs"]["median"] = wm
                fx["accuracy"]["exactWordMatch"]["f1"] = 0.90 + f1_delta
            r["suiteSummary"]["sumWarmMedianMs"] = sum(warm_deltas)
            r["suiteSummary"]["macroExactWordF1"] = 0.90 + f1_delta
            return r

        pairs = [
            {"pairIndex": 0, "order": "base_then_head", "base": make_run([100.0, 200.0], 500.0), "head": make_run([90.0, 180.0], 460.0, 0.01)},
            {"pairIndex": 1, "order": "head_then_base", "base": make_run([102.0, 204.0], 505.0), "head": make_run([88.0, 174.0], 455.0, 0.02)},
            {"pairIndex": 2, "order": "base_then_head", "base": make_run([101.0, 201.0], 502.0), "head": make_run([95.0, 190.0], 472.0, 0.01)},
        ]
        ab = aggregate_ab_pairs(pairs)
        self.assertEqual(3, ab["pairCount"])
        # Deltas: -30, -44, -17 -> median -30.0, IQR 27.0
        self.assertEqual(-30.0, ab["suiteLatencyDeltaMs"]["median"])
        self.assertEqual(27.0, ab["suiteLatencyDeltaMs"]["iqr"])
        self.assertEqual(3, ab["suiteSigns"]["fasterHeadPairs"])
        self.assertEqual(0, ab["suiteSigns"]["slowerHeadPairs"])
        self.assertAlmostEqual(0.01, ab["accuracyDeltas"]["macroExactWordF1"]["median"], places=5)
        self.assertEqual(3, ab["perFixture"]["two_column_layout"]["fasterHeadPairs"])

    def test_golden_testdata_streams_end_to_end_cli_compare_and_report(self):
        scripts_dir = Path(__file__).resolve().parent
        testdata = scripts_dir / "testdata"
        script = scripts_dir / "run-text-suite.py"
        fixtures = ["light_article_reader", "two_column_layout"]

        cold_inv = parse_instrument_stream((testdata / "golden_pass_cold.txt").read_text(), "cold-0")
        warm_pass_inv = parse_instrument_stream((testdata / "golden_pass_warm.txt").read_text(), "warm-main")
        warm_reg_inv = parse_instrument_stream((testdata / "golden_regressed_warm.txt").read_text(), "warm-main")
        warm_omit_inv = parse_instrument_stream((testdata / "golden_omitted_trial_warm.txt").read_text(), "warm-main")

        base_rep = reconcile_and_aggregate(
            [cold_inv], warm_pass_inv, fixtures, "light_article_reader", False,
            "standard", "abc123", "debug", True, True, expected_cold_runs_override=1,
        )
        reg_rep = reconcile_and_aggregate(
            [cold_inv], warm_reg_inv, fixtures, "light_article_reader", False,
            "standard", "def456", "debug", True, True, expected_cold_runs_override=1,
        )
        with self.assertRaises(ReconciliationError):
            reconcile_and_aggregate(
                [cold_inv], warm_omit_inv, fixtures, "light_article_reader", False,
                "standard", "ghi789", "debug", True, True, expected_cold_runs_override=1,
            )

        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp = Path(tmp_dir)
            base_p = tmp / "base.json"
            reg_p = tmp / "regressed.json"
            base_p.write_text(json.dumps(base_rep))
            reg_p.write_text(json.dumps(reg_rep))

            sum_out = tmp / "summary.md"
            html_out = tmp / "report.html"
            ok_proc = subprocess.run(
                [
                    sys.executable, str(script), "report",
                    "--results", str(base_p), "--baseline", str(base_p),
                    "--summary-out", str(sum_out), "--html-out", str(html_out),
                ],
                capture_output=True, text=True,
            )
            self.assertEqual(0, ok_proc.returncode, msg=ok_proc.stderr)
            self.assertIn("**PASS**", sum_out.read_text())
            self.assertIn("SnipSearch Text Test Suite", html_out.read_text())

            fail_proc = subprocess.run(
                [sys.executable, str(script), "compare", "--candidate", str(reg_p), "--baseline", str(base_p)],
                capture_output=True, text=True,
            )
            self.assertEqual(1, fail_proc.returncode)
            self.assertIn("**FAIL**", fail_proc.stdout)
            self.assertIn("crossColumnMergeCount", fail_proc.stdout)

    def test_check_release_isolation_script_catches_dex_manifest_and_asset_leaks(self):
        script = Path(__file__).resolve().parent / "check-release-isolation.sh"

        def build_minimal_axml(tag: str, attr_name_val: str, ns_idx: int = 0, raw_idx: int = 3) -> bytes:
            strings = ["http://schemas.android.com/apk/res/android", "name", tag, attr_name_val]
            enc_strs = []
            offsets = []
            cur = 0
            for s in strings:
                offsets.append(cur)
                raw = s.encode("utf-16le")
                blob = struct.pack("<H", len(s)) + raw + b"\x00\x00"
                enc_strs.append(blob)
                cur += len(blob)
            pool_data = b"".join(enc_strs)
            while len(pool_data) % 4 != 0:
                pool_data += b"\x00"
            str_hdr_size = 28
            str_start = str_hdr_size + 4 * len(strings)
            str_chunk_size = str_start + len(pool_data)
            str_pool = (
                struct.pack("<HHIIIIII", 0x0001, str_hdr_size, str_chunk_size, len(strings), 0, 0, str_start, 0)
                + struct.pack(f"<{len(strings)}I", *offsets)
                + pool_data
            )
            # Start element chunk (type 0x0102): hdr(16) + ext(20) + 1 attr(20) = 56 bytes
            elem_body = struct.pack("<IIHHHHHH", 0xFFFFFFFF, 2, 20, 20, 1, 0, 0, 0)
            attr = struct.pack("<IIIHBBI", ns_idx, 1, raw_idx, 8, 0, 0x03, 3)
            elem_chunk = struct.pack("<HHIII", 0x0102, 16, 16 + len(elem_body) + len(attr), 1, 0xFFFFFFFF) + elem_body + attr
            body = str_pool + elem_chunk
            return struct.pack("<HHI", 0x0003, 8, 8 + len(body)) + body

        def make_apk(path: Path, dex: bytes = b"dex\n039\x00clean", manifest: bytes = b"<manifest/>", extra_assets: dict[str, bytes] | None = None):
            with zipfile.ZipFile(path, "w") as zf:
                zf.writestr("classes.dex", dex)
                zf.writestr("AndroidManifest.xml", manifest)
                for k, v in (extra_assets or {}).items():
                    zf.writestr(k, v)

        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp = Path(tmp_dir)
            clean_apk = tmp / "clean-release.apk"
            test_apk = tmp / "valid-test.apk"
            make_apk(clean_apk, manifest=build_minimal_axml("application", "com.snipsearch.App"))
            make_apk(
                test_apk,
                dex=b"dex\n039\x00Lcom/snipsearch/textsuite/TextSuiteInstrumentation;\x00",
                manifest=build_minimal_axml("instrumentation", "com.snipsearch.textsuite.TextSuiteInstrumentation"),
            )

            self.assertEqual(0, subprocess.run([str(script), "--expect-test-apk", str(test_apk), str(clean_apk)], capture_output=True).returncode)

            leak_dex = tmp / "leak-dex.apk"
            make_apk(leak_dex, dex=b"Lcom/snipsearch/textsuite/FixtureCatalog;")
            self.assertNotEqual(0, subprocess.run([str(script), str(leak_dex)], capture_output=True).returncode)

            leak_manifest = tmp / "leak-manifest.apk"
            make_apk(leak_manifest, manifest="TextSuiteInstrumentation".encode("utf-16le"))
            self.assertNotEqual(0, subprocess.run([str(script), str(leak_manifest)], capture_output=True).returncode)

            leak_asset = tmp / "leak-asset.apk"
            make_apk(leak_asset, extra_assets={"assets/textsuite/sample.png": b"123"})
            self.assertNotEqual(0, subprocess.run([str(script), str(leak_asset)], capture_output=True).returncode)

            bad_test = tmp / "empty-test.apk"
            make_apk(bad_test)
            self.assertNotEqual(0, subprocess.run([str(script), "--expect-test-apk", str(bad_test), str(clean_apk)], capture_output=True).returncode)

            # Suffixed runner name in compiled AXML + runner DEX descriptor must FAIL
            suffixed_runner = tmp / "suffixed-runner.apk"
            make_apk(
                suffixed_runner,
                dex=b"dex\n039\x00Lcom/snipsearch/textsuite/TextSuiteInstrumentation;\x00",
                manifest=build_minimal_axml("instrumentation", "com.snipsearch.textsuite.TextSuiteInstrumentationLegacy"),
            )
            self.assertNotEqual(0, subprocess.run([str(script), "--expect-test-apk", str(suffixed_runner), str(clean_apk)], capture_output=True).returncode)

            # Wrong element tag (<application> instead of <instrumentation>) must FAIL
            wrong_tag = tmp / "wrong-tag.apk"
            make_apk(
                wrong_tag,
                dex=b"dex\n039\x00Lcom/snipsearch/textsuite/TextSuiteInstrumentation;\x00",
                manifest=build_minimal_axml("application", "com.snipsearch.textsuite.TextSuiteInstrumentation"),
            )
            self.assertNotEqual(0, subprocess.run([str(script), "--expect-test-apk", str(wrong_tag), str(clean_apk)], capture_output=True).returncode)

            # Stale manifest naming runner + DEX containing only FixtureCatalog must FAIL
            stale_manifest = tmp / "stale-manifest.apk"
            make_apk(
                stale_manifest,
                dex=b"dex\n039\x00Lcom/snipsearch/textsuite/FixtureCatalog;\x00",
                manifest=build_minimal_axml("instrumentation", "com.snipsearch.textsuite.TextSuiteInstrumentation"),
            )
            self.assertNotEqual(0, subprocess.run([str(script), "--expect-test-apk", str(stale_manifest), str(clean_apk)], capture_output=True).returncode)

            # DEX with runner descriptor + partial manifest naming only package must FAIL
            partial_manifest = tmp / "partial-manifest.apk"
            make_apk(
                partial_manifest,
                dex=b"dex\n039\x00Lcom/snipsearch/textsuite/TextSuiteInstrumentation;\x00",
                manifest=build_minimal_axml("instrumentation", "com.snipsearch.textsuite"),
            )
            self.assertNotEqual(0, subprocess.run([str(script), "--expect-test-apk", str(partial_manifest), str(clean_apk)], capture_output=True).returncode)

            # Valid typed TYPE_STRING (rawValue=0xFFFFFFFF) with Android namespace must PASS
            typed_only = tmp / "typed-only-test.apk"
            make_apk(
                typed_only,
                dex=b"dex\n039\x00Lcom/snipsearch/textsuite/TextSuiteInstrumentation;\x00",
                manifest=build_minimal_axml(
                    "instrumentation",
                    "com.snipsearch.textsuite.TextSuiteInstrumentation",
                    ns_idx=0,
                    raw_idx=0xFFFFFFFF,
                ),
            )
            self.assertEqual(0, subprocess.run([str(script), "--expect-test-apk", str(typed_only), str(clean_apk)], capture_output=True).returncode)

            # Unqualified name (ns_idx=0xFFFFFFFF, missing Android namespace) must FAIL
            unqualified_ns = tmp / "unqualified-ns-test.apk"
            make_apk(
                unqualified_ns,
                dex=b"dex\n039\x00Lcom/snipsearch/textsuite/TextSuiteInstrumentation;\x00",
                manifest=build_minimal_axml(
                    "instrumentation",
                    "com.snipsearch.textsuite.TextSuiteInstrumentation",
                    ns_idx=0xFFFFFFFF,
                    raw_idx=3,
                ),
            )
            self.assertNotEqual(0, subprocess.run([str(script), "--expect-test-apk", str(unqualified_ns), str(clean_apk)], capture_output=True).returncode)

    def test_missing_or_nonbool_gated_gestures_and_assist_counts_block_promotion(self):
        root = Path(__file__).resolve().parents[1]
        script = root / "scripts/run-text-suite.py"
        baseline_path = root / "docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json"
        policy_path = root / "docs/benchmarks/text-suite/policy.json"
        base = json.loads(baseline_path.read_text())
        policy = json.loads(policy_path.read_text())

        # Omitted gated gesture results + 0/0 counts on light_article_reader must fail & block CLI promotion
        cand_no_gestures = copy.deepcopy(base)
        lar = next(f for f in cand_no_gestures["fixtures"] if f["fixtureId"] == "light_article_reader")
        lar["accuracy"]["gestureResults"] = []
        lar["accuracy"]["gatedGesturesPassed"] = 0
        lar["accuracy"]["gatedGesturesTotal"] = 0
        for b_arg in (None, base):
            ev = evaluate_against_policy(cand_no_gestures, baseline=b_arg, policy=policy)
            self.assertFalse(ev["passed"])
            self.assertFalse(ev["baselineEligible"])
            self.assertTrue(any("required gated gesture" in f for f in ev["failures"]), msg=ev["failures"])

        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp = Path(tmp_dir)
            cand_p = tmp / "cand-no-gestures.json"
            out_p = tmp / "promoted.json"
            cand_p.write_text(json.dumps(cand_no_gestures))
            proc = subprocess.run(
                [sys.executable, str(script), "update-baseline", "--candidate", str(cand_p), "--baseline", str(out_p), "--policy", str(policy_path)],
                capture_output=True, text=True,
            )
            self.assertNotEqual(0, proc.returncode)
            self.assertFalse(out_p.exists())

        # Non-boolean truthy integer (1 instead of True) in gated gesture result must fail
        cand_nonbool = copy.deepcopy(base)
        lar2 = next(f for f in cand_nonbool["fixtures"] if f["fixtureId"] == "light_article_reader")
        lar2["accuracy"]["gestureResults"][0]["passed"] = 1
        ev_nonbool = evaluate_against_policy(cand_nonbool, baseline=None, policy=policy)
        self.assertFalse(ev_nonbool["passed"])
        self.assertFalse(ev_nonbool["baselineEligible"])
        self.assertTrue(any("strict boolean passes" in f for f in ev_nonbool["failures"]), msg=ev_nonbool["failures"])

        # Missing required assist case count on commerce_receipt_entities must fail
        cand_no_assist = copy.deepcopy(base)
        com = next(f for f in cand_no_assist["fixtures"] if f["fixtureId"] == "commerce_receipt_entities")
        com["accuracy"]["assistCorrectionCasesTotal"] = 0
        com["accuracy"]["assistCorrectionCasesPassed"] = 0
        ev_assist = evaluate_against_policy(cand_no_assist, baseline=None, policy=policy)
        self.assertFalse(ev_assist["passed"])
        self.assertFalse(ev_assist["baselineEligible"])
        self.assertTrue(any("assistCorrectionCasesTotal=0 < required 2" in f for f in ev_assist["failures"]), msg=ev_assist["failures"])

    def test_missing_or_duplicate_crop_checks_fail_evaluation_and_promotion(self):
        root = Path(__file__).resolve().parents[1]
        baseline_path = root / "docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json"
        policy_path = root / "docs/benchmarks/text-suite/policy.json"
        base = json.loads(baseline_path.read_text())
        policy = json.loads(policy_path.read_text())

        # Remove just ONE crop check entry from occluded_cropped_scaled
        cand_one_removed = copy.deepcopy(base)
        occ = next(f for f in cand_one_removed["fixtures"] if f["fixtureId"] == "occluded_cropped_scaled")
        occ["accuracy"]["cropCheckResults"] = [occ["accuracy"]["cropCheckResults"][0]]
        for b_arg in (None, base):
            ev = evaluate_against_policy(cand_one_removed, baseline=b_arg, policy=policy)
            self.assertFalse(ev["passed"])
            self.assertFalse(ev["baselineEligible"])
            self.assertTrue(any("crop_empty_bottom_margin" in f for f in ev["failures"]), msg=ev["failures"])

        # Remove BOTH crop check entries
        cand_both_removed = copy.deepcopy(base)
        occ2 = next(f for f in cand_both_removed["fixtures"] if f["fixtureId"] == "occluded_cropped_scaled")
        occ2["accuracy"]["cropCheckResults"] = []
        for b_arg in (None, base):
            ev = evaluate_against_policy(cand_both_removed, baseline=b_arg, policy=policy)
            self.assertFalse(ev["passed"])
            self.assertFalse(ev["baselineEligible"])
            self.assertTrue(any("crop_upper_visible_exact" in f and "crop_empty_bottom_margin" in f for f in ev["failures"]), msg=ev["failures"])

        # Duplicate one crop check twice (even with passed=True)
        cand_dup = copy.deepcopy(base)
        occ3 = next(f for f in cand_dup["fixtures"] if f["fixtureId"] == "occluded_cropped_scaled")
        first_crop = copy.deepcopy(occ3["accuracy"]["cropCheckResults"][0])
        occ3["accuracy"]["cropCheckResults"] = [first_crop, copy.deepcopy(first_crop)]
        ev_dup = evaluate_against_policy(cand_dup, baseline=base, policy=policy)
        self.assertFalse(ev_dup["passed"])
        self.assertFalse(ev_dup["baselineEligible"])
        self.assertTrue(any("duplicate cropCheckResults" in f for f in ev_dup["failures"]), msg=ev_dup["failures"])

    def test_compare_ab_records_explicit_or_unknown_commit_without_reading_checkout_head(self):
        script_path = Path(__file__).resolve().parent / "run-text-suite.py"
        spec = importlib.util.spec_from_file_location("run_text_suite", script_path)
        mod = importlib.util.module_from_spec(spec)
        assert spec and spec.loader
        spec.loader.exec_module(mod)

        def run_case(base_commit, head_commit):
            recorded_commits: list[str] = []
            include_dirty_flags: list[bool] = []
            run_calls: list[str] = []

            def fake_run_cmd(args, serial=None, check=True, timeout=300):
                run_calls.append(" ".join(args))
                raise AssertionError(f"_run_cmd should not be invoked in compare-ab checkout probe: {args}")

            def fake_install_apks(adb, serial, app_apk, test_apk, allow_downgrade=False, include_git_dirty=True):
                include_dirty_flags.append(include_git_dirty)
                return {"appApkSha256": f"app-{app_apk.name}", "testApkSha256": f"test-{test_apk.name}"}

            def fake_execute(adb, serial, profile_name, requested_fixtures, strict_fixture_subset, git_commit, build_artifacts, **kwargs):
                recorded_commits.append(git_commit)
                rep = _build_standard_report(fixture_ids=requested_fixtures)
                rep["gitCommit"] = git_commit
                rep["buildArtifacts"] = build_artifacts
                return rep

            with tempfile.TemporaryDirectory() as tmp_dir:
                tmp = Path(tmp_dir)
                ns = mock.MagicMock(
                    base_apk=str(tmp / "base.apk"),
                    base_test_apk=str(tmp / "base-test.apk"),
                    head_apk=str(tmp / "head.apk"),
                    head_test_apk=str(tmp / "head-test.apk"),
                    serial="FAKE",
                    pairs=1,
                    fixtures="two_column_layout",
                    cold_runs=2,
                    warmups=1,
                    warm_trials=7,
                    allow_downgrade=False,
                    base_commit=base_commit,
                    head_commit=head_commit,
                    output_dir=str(tmp / "out"),
                )
                with (
                    contextlib.redirect_stdout(io.StringIO()),
                    mock.patch.object(mod, "_adb_path", return_value="adb"),
                    mock.patch.object(mod, "_select_device", return_value="FAKE"),
                    mock.patch.object(mod, "_run_cmd", side_effect=fake_run_cmd),
                    mock.patch.object(mod, "_install_apks", side_effect=fake_install_apks),
                    mock.patch.object(mod, "_execute_suite_on_device", side_effect=fake_execute),
                ):
                    rc = mod.cmd_compare_ab(ns)
                self.assertEqual(0, rc)
                self.assertEqual([], run_calls)
                self.assertEqual([False, False], include_dirty_flags)
                ab_res = json.loads((tmp / "out" / "ab-results.json").read_text())
                return recorded_commits, ab_res

        commits_default, ab_default = run_case(None, None)
        self.assertEqual(["unknown", "unknown"], commits_default)
        self.assertEqual("unknown", ab_default["provenance"]["base"]["gitCommit"])
        self.assertEqual("unknown", ab_default["provenance"]["head"]["gitCommit"])

        commits_explicit, ab_explicit = run_case("aaa111", "bbb222")
        self.assertEqual(["aaa111", "bbb222"], commits_explicit)
        self.assertEqual("aaa111", ab_explicit["provenance"]["base"]["gitCommit"])
        self.assertEqual("bbb222", ab_explicit["provenance"]["head"]["gitCommit"])

    def test_run_cmd_timeout_redacts_auto_selected_device_serial(self):
        script_path = Path(__file__).resolve().parent / "run-text-suite.py"
        spec = importlib.util.spec_from_file_location("run_text_suite_timeout", script_path)
        mod = importlib.util.module_from_spec(spec)
        assert spec and spec.loader
        spec.loader.exec_module(mod)

        auto_serial = "AUTO_SECRET_SERIAL_999"
        calls: list[list[str]] = []

        def fake_subprocess_run(args, **kwargs):
            calls.append(list(args))
            if len(args) >= 2 and args[1] == "devices":
                return subprocess.CompletedProcess(
                    args=args,
                    returncode=0,
                    stdout=f"List of devices attached\n{auto_serial}\tdevice\n",
                    stderr="",
                )
            raise subprocess.TimeoutExpired(
                cmd=args,
                timeout=kwargs.get("timeout", 300),
                output=f"timed out talking to {auto_serial}".encode("utf-8"),
                stderr=f"adb error for {auto_serial}".encode("utf-8"),
            )

        err_buf = io.StringIO()
        with (
            mock.patch.dict(mod.os.environ, {"ANDROID_HOME": "/tmp/android-sdk"}),
            mock.patch.object(sys, "argv", ["run-text-suite.py", "run", "--profile", "quick"]),
            mock.patch.object(mod.subprocess, "run", side_effect=fake_subprocess_run),
            contextlib.redirect_stderr(err_buf),
        ):
            rc = mod.main()

        err_text = err_buf.getvalue()
        self.assertEqual(2, rc)
        self.assertIn("Command timed out", err_text)
        self.assertIn("<DEVICE_SERIAL>", err_text)
        self.assertNotIn(auto_serial, err_text)
        self.assertEqual(2, len(calls))

    def test_cross_device_report_allows_accuracy_compare_but_blocks_baseline_replacement(self):
        root = Path(__file__).resolve().parents[1]
        script = root / "scripts/run-text-suite.py"
        baseline_path = root / "docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json"
        policy_path = root / "docs/benchmarks/text-suite/policy.json"
        base = json.loads(baseline_path.read_text())
        policy = json.loads(policy_path.read_text())
        original_bytes = baseline_path.read_text()

        for field, val in [("deviceModel", "Pixel 9 Pro"), ("abi", "x86_64"), ("androidApi", 36)]:
            cand = copy.deepcopy(base)
            cand[field] = val
            ev = evaluate_against_policy(cand, baseline=base, policy=policy)
            self.assertTrue(ev["passed"], msg=(field, ev))
            self.assertFalse(ev["performanceGated"])
            self.assertFalse(ev["baselineEligible"])
            self.assertTrue(any("CROSS_DEVICE_INFO" in w for w in ev["warnings"]), msg=ev["warnings"])
            self.assertTrue(any("Hardware mismatch" in r for r in ev["baselineIneligibleReasons"]), msg=ev["baselineIneligibleReasons"])

            with tempfile.TemporaryDirectory() as tmp_dir:
                tmp = Path(tmp_dir)
                dest_base = tmp / "baseline.json"
                cand_p = tmp / "cand.json"
                dest_base.write_text(original_bytes)
                cand_p.write_text(json.dumps(cand))
                proc = subprocess.run(
                    [sys.executable, str(script), "update-baseline", "--candidate", str(cand_p), "--baseline", str(dest_base), "--policy", str(policy_path)],
                    capture_output=True, text=True,
                )
                self.assertNotEqual(0, proc.returncode)
                self.assertIn("Hardware mismatch", proc.stderr)
                self.assertEqual(original_bytes, dest_base.read_text())


if __name__ == "__main__":
    unittest.main()
