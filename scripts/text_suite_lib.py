"""Core parsing, reconciliation, statistical aggregation, comparison, and reporting for SnipSearch Text Suite."""
from __future__ import annotations

import base64
import hashlib
import html
import json
import math
import re
import statistics
import struct
import zlib
from dataclasses import dataclass
from typing import Any

PROTOCOL_VERSION = "snipsearch.textsuite.v1"
SCHEMA_VERSION = "1.0.0"
FIXTURE_CATALOG_VERSION = "1.0.0"
SCORER_VERSION = "1.0.0"
NORMALIZATION_VERSION = "1.0.0"

THERMAL_STATUS_MODERATE = 2
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")

PROFILES: dict[str, dict[str, Any]] = {
    "quick": {
        "cold_runs": 1,
        "warmups": 1,
        "warm_trials": 3,
        "enforce_latency": False,
        "require_geometry_oracle": True,
        "require_lifecycle": False,
        "promotable": False,
    },
    "standard": {
        "cold_runs": 2,
        "warmups": 2,
        "warm_trials": 7,
        "enforce_latency": True,
        "require_geometry_oracle": True,
        "require_lifecycle": True,
        "promotable": True,
    },
    "full": {
        "cold_runs": 3,
        "warmups": 3,
        "warm_trials": 15,
        "enforce_latency": True,
        "require_geometry_oracle": True,
        "require_lifecycle": True,
        "promotable": True,
    },
    "accuracy": {
        "cold_runs": 0,
        "warmups": 1,
        "warm_trials": 0,
        "enforce_latency": False,
        "require_geometry_oracle": True,
        "require_lifecycle": False,
        "promotable": False,
    },
}

DEFAULT_POLICY: dict[str, Any] = {
    "policyVersion": "1.0.0",
    "schemaVersion": SCHEMA_VERSION,
    "fixtureCatalogVersion": FIXTURE_CATALOG_VERSION,
    "scorerVersion": SCORER_VERSION,
    "normalizationVersion": NORMALIZATION_VERSION,
    "accuracy": {
        "maxMacroExactF1Drop": 0.015,
        "maxMacroNormalizedF1Drop": 0.015,
        "maxMacroNormalizedCharAccDrop": 0.010,
        "maxMacroMeanInkIoUDrop": 0.020,
        "maxCriticalFixtureF1Drop": 0.025,
        "maxAnyFixtureF1Drop": 0.050,
        "maxNegativeControlFalsePositives": 0,
        "maxOutOfBoundsWords": 0,
        "maxCrossColumnMerges": 0,
        "maxForbiddenEntityViolations": 0,
        "requireAllGatedGestures": True,
        "requiredGatedGestureIds": {
            "light_article_reader": [
                "light_headline_tap",
                "light_body_ltr",
                "light_body_rtl",
                "light_para_multiline",
            ],
            "dark_mode_feed": [
                "dark_feed_headline_tap",
                "dark_feed_body_ltr",
                "dark_feed_multiline",
            ],
            "article_with_ads": [
                "ads_editorial_ltr",
                "ads_sponsored_tap",
                "ads_artwork_lasso",
            ],
            "two_column_layout": [
                "left_col_single_line_ltr",
                "left_col_repeated_label_tap",
                "cropped_scaled_right_col_drag",
                "graphic_card_lasso",
            ],
            "app_ui_settings_and_files": [
                "appui_chip_tap",
                "appui_title_drag",
                "appui_file_tap",
            ],
            "chat_messaging_dark": [
                "chat_incoming_ltr",
                "chat_outgoing_ltr",
                "chat_short_tap",
            ],
            "commerce_receipt_entities": [
                "receipt_tracking_ltr",
                "receipt_coupon_tap",
            ],
            "code_terminal_dense": [
                "code_snippet_ltr",
                "code_table_tap",
            ],
            "social_photo_overlay": [
                "photo_subtitle_ltr",
                "photo_thumb_lasso",
            ],
            "multilingual_typography": [
                "typo_latin_ext_ltr",
                "typo_serif_tap",
            ],
            "nontext_icons_negative": [
                "neg_photo_lasso",
            ],
            "landscape_two_pane": [
                "landscape_left_tap",
                "landscape_right_ltr",
            ],
            "occluded_cropped_scaled": [
                "occluded_upper_visible_drag",
                "occluded_cropped_letterboxed_drag",
                "occluded_cropped_tap",
            ],
            "cyrillic_article": [
                "cyr_headline_tap",
                "cyr_body_ltr",
                "cyr_nav_tap",
            ],
            "japanese_article": [
                "ja_headline_tap",
                "ja_body_ltr",
                "ja_nav_tap",
            ],
            "korean_feed": [
                "ko_headline_tap",
                "ko_body_ltr",
            ],
            "arabic_article": [
                "ar_word_tap",
                "ar_body_rtl",
                "ar_number_ltr",
            ],
            "hebrew_chat": [
                "he_word_tap",
                "he_body_rtl",
                "he_number_ltr",
            ],
            "hindi_news": [
                "hi_word_tap",
                "hi_body_ltr",
            ],
            "thai_settings": [
                "th_item_tap",
                "th_sub_ltr",
            ],
            "mixed_scripts": [
                "mix_english_ltr",
                "mix_japanese_tap",
                "mix_arabic_rtl",
                "mix_hebrew_rtl",
            ],
        },
        "requireAllQrChecks": True,
        "requireAllAssistCases": True,
        "requiredAssistCaseCounts": {
            "commerce_receipt_entities": 2,
            "multilingual_typography": 1,
        },
        "requireAllCropChecks": True,
        "requiredCropCheckIds": {
            "occluded_cropped_scaled": [
                "crop_upper_visible_exact",
                "crop_empty_bottom_margin",
            ],
        },
        "requiredQrCheckIds": {
            "commerce_receipt_entities": [
                "qr_check_0",
                "barcode_check_1",
            ],
        },
        "requireGeometryOracle": True,
        "requireLifecycleCheck": True,
    },
    "performance": {
        "maxColdTotalMsRegressionPct": 20.0,
        "maxColdTotalMsRegressionAbsMs": 45.0,
        "maxWarmSuiteSumRegressionPct": 15.0,
        "maxWarmSuiteSumRegressionAbsMs": 60.0,
        "maxWarmFixtureMedianRegressionPct": 20.0,
        "maxWarmFixtureMedianRegressionAbsMs": 20.0,
    },
}


class StreamProtocolError(ValueError):
    """Raised when instrumentation output fails integrity, schema, or sequence checks."""


class ReconciliationError(ValueError):
    """Raised when the collected run inventory does not match the requested profile/fixtures."""


@dataclass
class ParsedInvocation:
    invocation_id: str
    result_code: int
    result_bundle: dict[str, str]
    meta: dict[str, Any]
    geometry_oracle: dict[str, Any] | None
    lifecycle: dict[str, Any] | None
    fixtures: dict[str, dict[str, Any]]
    previews_png_b64: dict[str, str]
    preview_overlays: dict[str, dict[str, Any]]
    complete_event: dict[str, Any]


def sanitize_serial(text: str, serial: str | None) -> str:
    if not serial:
        return text
    return text.replace(serial, "<DEVICE_SERIAL>")


def sha256_hex_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_hex_str(text: str) -> str:
    return sha256_hex_bytes(text.encode("utf-8"))


def _require_sha256(val: Any, context: str) -> str:
    if not isinstance(val, str) or not SHA256_RE.match(val):
        raise ReconciliationError(f"Missing or invalid 64-hex SHA-256 digest for {context}: {val!r}")
    return val


def _require_int(val: Any, context: str) -> int:
    if not isinstance(val, int) or isinstance(val, bool):
        raise ValueError(f"Expected integer for {context}, got {val!r}")
    return val


def sanitize_png_base64(png_b64: str) -> str:
    if not isinstance(png_b64, str) or not png_b64:
        raise ValueError("Empty PNG base64 string")
    raw = base64.b64decode(png_b64.encode("ascii"), validate=True)
    if len(raw) < 33 or not raw.startswith(PNG_MAGIC):
        raise ValueError("Invalid PNG magic header")
    pos = len(PNG_MAGIC)
    saw_ihdr = False
    saw_iend = False
    while pos < len(raw):
        if pos + 12 > len(raw):
            raise ValueError("Truncated PNG chunk header")
        length, chunk_type = struct.unpack(">I4s", raw[pos:pos + 8])
        if not chunk_type.isalpha():
            raise ValueError(f"Invalid PNG chunk type: {chunk_type!r}")
        data_start = pos + 8
        data_end = data_start + length
        crc_end = data_end + 4
        if crc_end > len(raw):
            raise ValueError("Truncated PNG chunk data")
        expected_crc = struct.unpack(">I", raw[data_end:crc_end])[0]
        actual_crc = zlib.crc32(raw[pos + 4:data_end]) & 0xFFFFFFFF
        if actual_crc != expected_crc:
            raise ValueError(f"PNG CRC mismatch in chunk {chunk_type!r}")
        if not saw_ihdr:
            if chunk_type != b"IHDR" or length != 13:
                raise ValueError("First PNG chunk must be IHDR")
            saw_ihdr = True
        if chunk_type == b"IEND":
            if length != 0 or crc_end != len(raw):
                raise ValueError("Malformed IEND PNG trailer")
            saw_iend = True
        pos = crc_end
    if not (saw_ihdr and saw_iend):
        raise ValueError("Incomplete PNG image (missing IHDR/IEND)")
    return base64.b64encode(raw).decode("ascii")


def parse_instrument_stream(raw_output: str, expected_invocation_id: str | None = None) -> ParsedInvocation:
    events: list[dict[str, str]] = []
    current_bundle: dict[str, str] = {}
    result_bundle: dict[str, str] = {}
    result_code: int | None = None

    for raw_line in raw_output.splitlines():
        line = raw_line.rstrip("\r")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            kv = line[len("INSTRUMENTATION_STATUS: "):]
            if "=" not in kv:
                raise StreamProtocolError(f"Malformed status key/value line: {kv[:80]}")
            k, v = kv.split("=", 1)
            current_bundle[k] = v
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            if current_bundle:
                if "snip_proto" in current_bundle:
                    events.append(current_bundle)
                current_bundle = {}
        elif line.startswith("INSTRUMENTATION_RESULT: "):
            kv = line[len("INSTRUMENTATION_RESULT: "):]
            if "=" in kv:
                k, v = kv.split("=", 1)
                result_bundle[k] = v
        elif line.startswith("INSTRUMENTATION_CODE: "):
            try:
                result_code = int(line[len("INSTRUMENTATION_CODE: "):].strip())
            except ValueError as exc:
                raise StreamProtocolError(f"Invalid INSTRUMENTATION_CODE: {line}") from exc

    if current_bundle:
        raise StreamProtocolError("Trailing unclosed status bundle (process died mid-event)")
    if result_code is None:
        raise StreamProtocolError("Missing INSTRUMENTATION_CODE (run terminated prematurely)")
    if result_code != -1:
        raise StreamProtocolError(f"Instrumentation failed with result_code={result_code}: {result_bundle}")
    if not events:
        raise StreamProtocolError("Empty instrumentation event stream")

    expected_seq = 0
    manifest_lines: list[str] = []
    seen_begin = False
    meta: dict[str, Any] | None = None
    geometry_oracle: dict[str, Any] | None = None
    lifecycle: dict[str, Any] | None = None
    complete_event: dict[str, Any] | None = None
    seen_inv: str | None = None

    chunk_groups: dict[tuple[str, str], dict[str, Any]] = {}
    fixtures: dict[str, dict[str, Any]] = {}
    previews_png_b64: dict[str, str] = {}
    preview_overlays: dict[str, dict[str, Any]] = {}

    for evt in events:
        proto = evt.get("snip_proto")
        if proto != PROTOCOL_VERSION:
            raise StreamProtocolError(f"Unexpected protocol version: {proto!r}")
        inv = evt.get("snip_inv", "")
        if seen_inv is None:
            seen_inv = inv
        elif inv != seen_inv:
            raise StreamProtocolError(f"Mixed invocation ids in single stream: {seen_inv} vs {inv}")
        if expected_invocation_id is not None and inv != expected_invocation_id:
            raise StreamProtocolError(f"Expected invocation {expected_invocation_id!r}, got {inv!r}")

        try:
            seq = int(evt["snip_seq"])
            part = int(evt["snip_part"])
            total_parts = int(evt["snip_total_parts"])
        except (KeyError, ValueError) as exc:
            raise StreamProtocolError("Missing or invalid integer protocol header") from exc

        if seq != expected_seq:
            raise StreamProtocolError(f"Sequence gap or duplicate: expected seq={expected_seq}, got seq={seq}")
        expected_seq += 1

        ev_type = evt.get("snip_type", "")
        ev_id = evt.get("snip_id", "")
        ev_hash = evt.get("snip_sha256", "")
        payload = evt.get("snip_payload", "")

        if sha256_hex_str(payload) != ev_hash:
            raise StreamProtocolError(f"Payload SHA-256 mismatch at seq={seq} type={ev_type} id={ev_id}")

        if ev_type == "COMPLETE":
            if complete_event is not None:
                raise StreamProtocolError("Duplicate COMPLETE event")
            try:
                complete_obj = json.loads(payload)
            except json.JSONDecodeError as exc:
                raise StreamProtocolError("Malformed COMPLETE JSON") from exc
            if complete_obj.get("expectedEvents") != len(manifest_lines):
                raise StreamProtocolError(
                    f"COMPLETE expectedEvents={complete_obj.get('expectedEvents')} != observed={len(manifest_lines)}"
                )
            if complete_obj.get("manifestSha256") != sha256_hex_str("\n".join(manifest_lines)):
                raise StreamProtocolError("COMPLETE manifestSha256 mismatch")
            if not complete_obj.get("passed", False):
                raise StreamProtocolError(f"Invocation reported passed=false: {complete_obj}")
            complete_event = complete_obj
            continue

        if complete_event is not None:
            raise StreamProtocolError(f"Unexpected event after COMPLETE: seq={seq} type={ev_type}")

        manifest_lines.append(f"{seq}:{ev_type}:{ev_id}:{part}:{total_parts}:{ev_hash}")

        if ev_type == "BEGIN":
            if seen_begin:
                raise StreamProtocolError("Duplicate BEGIN event")
            json.loads(payload)
            seen_begin = True
        elif ev_type == "META":
            if meta is not None:
                raise StreamProtocolError("Duplicate META event")
            meta = json.loads(payload)
        elif ev_type == "GEOMETRY_ORACLE":
            if geometry_oracle is not None:
                raise StreamProtocolError("Duplicate GEOMETRY_ORACLE event")
            geometry_oracle = json.loads(payload)
        elif ev_type == "LIFECYCLE":
            if lifecycle is not None:
                raise StreamProtocolError("Duplicate LIFECYCLE event")
            lifecycle = json.loads(payload)
        elif ev_type == "ERROR":
            raise StreamProtocolError(f"Fatal ERROR event in stream: {payload}")
        elif ev_type in ("FIXTURE_CHUNK", "PREVIEW_CHUNK"):
            key = (ev_type, ev_id)
            grp = chunk_groups.setdefault(key, {"total_parts": total_parts, "parts": {}})
            if grp["total_parts"] != total_parts:
                raise StreamProtocolError(f"Inconsistent totalParts for {key}")
            if part in grp["parts"]:
                raise StreamProtocolError(f"Duplicate chunk part={part} for {key}")
            if not (0 <= part < total_parts):
                raise StreamProtocolError(f"Out-of-range chunk part={part}/{total_parts} for {key}")
            grp["parts"][part] = payload
        elif ev_type in ("FIXTURE_END", "PREVIEW_END"):
            chunk_type = "FIXTURE_CHUNK" if ev_type == "FIXTURE_END" else "PREVIEW_CHUNK"
            key = (chunk_type, ev_id)
            grp = chunk_groups.pop(key, None)
            if grp is None:
                raise StreamProtocolError(f"Missing chunks before {ev_type} for {ev_id}")
            end_meta = json.loads(payload)
            expected_parts = end_meta.get("totalParts")
            if len(grp["parts"]) != expected_parts or grp["total_parts"] != expected_parts:
                raise StreamProtocolError(f"Missing chunks for {ev_id}: got {len(grp['parts'])}/{expected_parts}")
            joined_b64 = "".join(grp["parts"][idx] for idx in range(expected_parts))
            try:
                raw_bytes = base64.b64decode(joined_b64, validate=True)
            except Exception as exc:
                raise StreamProtocolError(f"Invalid base64 payload for {ev_id}") from exc
            if len(raw_bytes) != end_meta.get("totalBytes"):
                raise StreamProtocolError(f"Byte count mismatch for {ev_id}: {len(raw_bytes)} vs {end_meta.get('totalBytes')}")
            if sha256_hex_bytes(raw_bytes) != end_meta.get("sha256"):
                raise StreamProtocolError(f"Whole-blob SHA-256 mismatch for {ev_id}")

            if ev_type == "FIXTURE_END":
                if ev_id in fixtures:
                    raise StreamProtocolError(f"Duplicate fixture payload: {ev_id}")
                fixtures[ev_id] = json.loads(raw_bytes.decode("utf-8"))
            else:
                if ev_id.endswith(".png"):
                    fid = ev_id[:-4]
                    previews_png_b64[fid] = base64.b64encode(raw_bytes).decode("ascii")
                elif ev_id.endswith(".overlay.json"):
                    fid = ev_id[:-13]
                    preview_overlays[fid] = json.loads(raw_bytes.decode("utf-8"))
        else:
            raise StreamProtocolError(f"Unknown event type: {ev_type!r}")

    if chunk_groups:
        raise StreamProtocolError(f"Unterminated chunk groups: {list(chunk_groups.keys())}")
    if not seen_begin:
        raise StreamProtocolError("Missing BEGIN event")
    if meta is None:
        raise StreamProtocolError("Missing META event")
    if complete_event is None:
        raise StreamProtocolError("Missing COMPLETE event")

    return ParsedInvocation(
        invocation_id=seen_inv or "",
        result_code=result_code,
        result_bundle=result_bundle,
        meta=meta,
        geometry_oracle=geometry_oracle,
        lifecycle=lifecycle,
        fixtures=fixtures,
        previews_png_b64=previews_png_b64,
        preview_overlays=preview_overlays,
        complete_event=complete_event,
    )


def compute_stats(values: list[float]) -> dict[str, Any]:
    if not values:
        return {"n": 0, "median": None, "mean": None, "iqr": None, "min": None, "max": None, "p95": None}
    sorted_vals = sorted(values)
    n = len(sorted_vals)
    med = statistics.median(sorted_vals)
    mean = statistics.fmean(sorted_vals)
    if n >= 4:
        qs = statistics.quantiles(sorted_vals, n=4, method="inclusive")
        iqr = qs[2] - qs[0]
    else:
        iqr = sorted_vals[-1] - sorted_vals[0]
    p95 = None
    if n >= 20:
        idx = min(n - 1, max(0, math.ceil(0.95 * n) - 1))
        p95 = sorted_vals[idx]
    return {
        "n": n,
        "median": round(med, 3),
        "mean": round(mean, 3),
        "iqr": round(iqr, 3),
        "min": round(sorted_vals[0], 3),
        "max": round(sorted_vals[-1], 3),
        "p95": round(p95, 3) if p95 is not None else None,
    }


def _validate_trial_fields(trial: dict[str, Any], context: str) -> None:
    _require_sha256(trial.get("outputDigestSha256"), f"{context}.outputDigestSha256")
    for field in ("wallTotalMs", "copyMs", "engineReadyInitMs", "detectAndRegionMs", "postDetectRemainderMs"):
        val = trial.get(field)
        if val is None or isinstance(val, bool) or not isinstance(val, (int, float)) or not math.isfinite(val) or val < 0:
            raise ReconciliationError(f"Missing or invalid timing '{field}' in {context}: {val!r}")


def summarize_fixtures(aggregated_fixtures: list[dict[str, Any]]) -> dict[str, Any]:
    positive = [f for f in aggregated_fixtures if not f["accuracy"].get("isNegativeControl", False)]
    negative = [f for f in aggregated_fixtures if f["accuracy"].get("isNegativeControl", False)]

    def macro_avg(fn) -> float | None:
        vals = [fn(f["accuracy"]) for f in positive]
        vals = [v for v in vals if v is not None]
        return round(statistics.fmean(vals), 6) if vals else None

    warm_medians = [
        f["warmStats"]["wallTotalMs"]["median"]
        for f in aggregated_fixtures
        if f["warmStats"]["wallTotalMs"]["median"] is not None
    ]
    return {
        "positiveFixtureCount": len(positive),
        "negativeFixtureCount": len(negative),
        "totalGtWords": sum(f["accuracy"]["gtWords"] for f in positive),
        "totalPredWords": sum(f["accuracy"]["predWords"] for f in positive),
        "totalGtLines": sum(f["accuracy"]["gtLines"] for f in positive),
        "totalRecognizedLines": sum(f["accuracy"]["recognizedLines"] for f in positive),
        "totalRefCodePoints": sum(f["accuracy"]["refCodePoints"] for f in positive),
        "totalExactEditOps": sum(f["accuracy"]["exactEditOps"] for f in positive),
        "totalNormalizedEditOps": sum(f["accuracy"]["normalizedEditOps"] for f in positive),
        "totalExactTp": sum(f["accuracy"]["exactWordMatch"]["tp"] for f in positive),
        "totalExactFp": sum(f["accuracy"]["exactWordMatch"]["fp"] for f in positive),
        "totalExactFn": sum(f["accuracy"]["exactWordMatch"]["fn"] for f in positive),
        "macroExactWordF1": macro_avg(lambda a: a["exactWordMatch"]["f1"]),
        "macroNormalizedWordF1": macro_avg(lambda a: a["normalizedWordMatch"]["f1"]),
        "macroExactCharAccuracy": macro_avg(lambda a: a["exactCharAccuracy"]),
        "macroNormalizedCharAccuracy": macro_avg(lambda a: a["normalizedCharAccuracy"]),
        "macroLocalizationRecall": macro_avg(lambda a: a["localizationRecall"]),
        "macroMeanInkIoU": macro_avg(lambda a: a["meanInkIoU"]),
        "macroMedianInkIoU": macro_avg(lambda a: a["medianInkIoU"]),
        "macroMedianTargetIoU": macro_avg(lambda a: a.get("medianTargetIoU")),
        "macroRecognizedLineRecall": macro_avg(lambda a: a["recognizedLineRecall"]),
        "macroReadingOrderConcordance": macro_avg(lambda a: a["readingOrderConcordance"]),
        "negativeControlFalsePositiveWords": sum(f["accuracy"]["falsePositiveWordCount"] for f in negative),
        "negativeControlFalsePositiveChars": sum(f["accuracy"]["falsePositiveCharCount"] for f in negative),
        "sumWarmMedianMs": round(sum(warm_medians), 3) if warm_medians else None,
        "allWarmDeterministic": all(f["warmDeterministic"] for f in aggregated_fixtures),
    }


def reconcile_and_aggregate(
    cold_invocations: list[ParsedInvocation],
    warm_invocation: ParsedInvocation,
    requested_fixtures: list[str],
    cold_fixture_id: str | None,
    cold_probe_only: bool,
    profile_name: str,
    git_commit: str,
    build_type: str,
    include_geometry_oracle: bool,
    include_lifecycle: bool,
    skipped_checks: list[str] | None = None,
    build_artifacts: dict[str, Any] | None = None,
    expected_cold_runs_override: int | None = None,
    expected_warm_trials_override: int | None = None,
) -> dict[str, Any]:
    if profile_name not in PROFILES:
        raise ValueError(f"Unknown profile: {profile_name}")
    prof = PROFILES[profile_name]
    expected_cold_runs = prof["cold_runs"] if expected_cold_runs_override is None else expected_cold_runs_override
    expected_warm_trials = prof["warm_trials"] if expected_warm_trials_override is None else expected_warm_trials_override

    if len(cold_invocations) != expected_cold_runs:
        raise ReconciliationError(
            f"Expected {expected_cold_runs} process-cold invocations, got {len(cold_invocations)}"
        )

    cold_trials: list[dict[str, Any]] = []
    for k, inv in enumerate(cold_invocations):
        expected_inv_id = f"cold-{k}"
        if inv.invocation_id != expected_inv_id:
            raise ReconciliationError(f"Cold invocation id mismatch: expected {expected_inv_id}, got {inv.invocation_id}")
        if cold_fixture_id is None or cold_fixture_id not in inv.fixtures:
            raise ReconciliationError(f"Cold invocation {expected_inv_id} missing fixture {cold_fixture_id}")
        fx = inv.fixtures[cold_fixture_id]
        trials = fx.get("trials", [])
        if len(trials) != 1 or trials[0].get("trialIndex") != 0:
            raise ReconciliationError(f"Cold invocation {expected_inv_id} must contain single trial 0")
        trial = trials[0]
        _validate_trial_fields(trial, f"{expected_inv_id}/{cold_fixture_id}")
        if trial.get("reusedEngine") is not False:
            raise ReconciliationError(f"Cold invocation {expected_inv_id} reported reusedEngine != false")
        if k == 0 and not fx["accuracy"].get("isNegativeControl", False):
            if trial.get("outputWordCount", 0) <= 0:
                raise ReconciliationError("First text-bearing cold scan produced 0 words")
        cold_trials.append({
            "invocationId": expected_inv_id,
            "fixtureId": cold_fixture_id,
            "isColdProbeOnly": cold_probe_only,
            **trial,
        })

    if warm_invocation.invocation_id != "warm-main":
        raise ReconciliationError(f"Warm invocation id mismatch: {warm_invocation.invocation_id}")
    if include_geometry_oracle and warm_invocation.geometry_oracle is None:
        raise ReconciliationError("Missing required GEOMETRY_ORACLE check in warm-main")
    if include_lifecycle and warm_invocation.lifecycle is None:
        raise ReconciliationError("Missing required LIFECYCLE check in warm-main")

    observed_fixtures = set(warm_invocation.fixtures.keys())
    expected_fixtures_set = set(requested_fixtures)
    if observed_fixtures != expected_fixtures_set:
        missing = sorted(expected_fixtures_set - observed_fixtures)
        extra = sorted(observed_fixtures - expected_fixtures_set)
        raise ReconciliationError(f"Fixture inventory mismatch: missing={missing}, extra={extra}")

    aggregated_fixtures: list[dict[str, Any]] = []
    all_timed_trials: list[dict[str, Any]] = list(cold_trials)
    thermal_compromised = any(
        (t.get("thermalBefore", 0) >= THERMAL_STATUS_MODERATE or t.get("thermalAfter", 0) >= THERMAL_STATUS_MODERATE)
        for t in cold_trials
    )

    for fid in requested_fixtures:
        fx = warm_invocation.fixtures[fid]
        acc = fx["accuracy"]
        _require_sha256(acc.get("outputDigestSha256"), f"warm-main/{fid}/accuracy.outputDigestSha256")
        trials = fx.get("trials", [])
        if expected_warm_trials > 0:
            if len(trials) != expected_warm_trials:
                raise ReconciliationError(f"Fixture {fid}: expected {expected_warm_trials} warm trials, got {len(trials)}")
            for idx, tr in enumerate(trials):
                if tr.get("trialIndex") != idx:
                    raise ReconciliationError(f"Fixture {fid}: trial index mismatch at {idx}: {tr.get('trialIndex')}")
                _validate_trial_fields(tr, f"warm-main/{fid}#trial{idx}")
                if tr.get("reusedEngine") is not True:
                    raise ReconciliationError(f"Fixture {fid} trial {idx}: expected reusedEngine=true")
                if tr.get("thermalBefore", 0) >= THERMAL_STATUS_MODERATE or tr.get("thermalAfter", 0) >= THERMAL_STATUS_MODERATE:
                    thermal_compromised = True
                all_timed_trials.append(tr)
            digests = {tr["outputDigestSha256"] for tr in trials}
            warm_deterministic = len(digests) == 1
        else:
            if len(trials) != 0:
                raise ReconciliationError(f"Fixture {fid}: expected 0 timed warm trials in accuracy profile, got {len(trials)}")
            warm_deterministic = True

        warm_stats = {
            "wallTotalMs": compute_stats([float(t["wallTotalMs"]) for t in trials]),
            "copyMs": compute_stats([float(t["copyMs"]) for t in trials]),
            "engineReadyInitMs": compute_stats([float(t["engineReadyInitMs"]) for t in trials]),
            "detectAndRegionMs": compute_stats([float(t["detectAndRegionMs"]) for t in trials]),
            "postDetectRemainderMs": compute_stats([float(t["postDetectRemainderMs"]) for t in trials]),
        }
        aggregated_fixtures.append({
            "fixtureId": fid,
            "title": fx.get("title", fid),
            "category": fx.get("category"),
            "width": fx.get("width"),
            "height": fx.get("height"),
            "density": fx.get("density"),
            "fontScale": fx.get("fontScale"),
            "darkMode": fx.get("darkMode"),
            "inputBitmapSha256": fx.get("inputBitmapSha256"),
            "warmDeterministic": warm_deterministic,
            "accuracy": acc,
            "warmStats": warm_stats,
            "warmTrials": trials,
        })

    interactive_verified = bool(all_timed_trials) and all(
        t.get("interactiveBefore") is True and t.get("interactiveAfter") is True
        for t in all_timed_trials
    )
    cold_total_stats = compute_stats([float(t["wallTotalMs"]) for t in cold_trials])
    meta = warm_invocation.meta

    return {
        "schemaVersion": SCHEMA_VERSION,
        "protocolVersion": PROTOCOL_VERSION,
        "fixtureCatalogVersion": FIXTURE_CATALOG_VERSION,
        "scorerVersion": SCORER_VERSION,
        "normalizationVersion": NORMALIZATION_VERSION,
        "gitCommit": git_commit,
        "buildType": build_type,
        "buildArtifacts": build_artifacts or {},
        "profile": profile_name,
        "deviceModel": meta.get("deviceModel", ""),
        "androidApi": meta.get("androidApi", 0),
        "abi": meta.get("abi", ""),
        "modelAssets": meta.get("modelAssets", {}),
        "thermalCompromised": thermal_compromised,
        "interactiveVerified": interactive_verified,
        "skippedChecks": list(skipped_checks or []),
        "geometryOracle": warm_invocation.geometry_oracle,
        "lifecycleCheck": warm_invocation.lifecycle,
        "coldBenchmark": {
            "fixtureId": cold_fixture_id,
            "isColdProbeOnly": cold_probe_only,
            "stats": cold_total_stats,
            "trials": cold_trials,
        },
        "suiteSummary": summarize_fixtures(aggregated_fixtures),
        "fixtures": aggregated_fixtures,
        "previews": {
            fid: {
                "pngBase64": warm_invocation.previews_png_b64[fid],
                "overlay": warm_invocation.preview_overlays.get(fid),
            }
            for fid in warm_invocation.previews_png_b64
        },
    }


def _validate_named_check_results(
    label: str,
    fid: str,
    results: Any,
    required_ids: list[str],
    enforce: bool,
    failures: list[str],
) -> set[str]:
    if not isinstance(results, list):
        if enforce:
            failures.append(f"{fid}: {label} must be a list")
        return set()
    ids: list[str] = []
    for entry in results:
        if not isinstance(entry, dict) or not isinstance(entry.get("id"), str) or not entry["id"]:
            if enforce:
                failures.append(f"{fid}: {label} entry missing valid string id")
            continue
        ids.append(entry["id"])
    seen_ids = set(ids)
    if enforce:
        if len(ids) != len(seen_ids):
            failures.append(f"{fid}: duplicate {label} IDs detected: {ids}")
        missing_req = sorted(set(required_ids) - seen_ids)
        if missing_req:
            failures.append(f"{fid}: missing required {label} IDs {missing_req}")
        passed = sum(1 for entry in results if isinstance(entry, dict) and entry.get("passed") is True)
        if passed < len(results):
            failures.append(f"{fid}: {label} {passed}/{len(results)}")
    return seen_ids


def _validate_gesture_results(
    fid: str,
    acc: dict[str, Any],
    required_ids: list[str],
    enforce: bool,
    failures: list[str],
) -> None:
    if not enforce:
        return
    if acc.get("gatedGesturesPassed", 0) < acc.get("gatedGesturesTotal", 0):
        failures.append(f"{fid}: gated gestures {acc['gatedGesturesPassed']}/{acc['gatedGesturesTotal']}")
    g_results = acc.get("gestureResults")
    if not isinstance(g_results, list):
        failures.append(f"{fid}: gestureResults must be a list")
        return
    all_ids: list[str] = []
    gated_entries: list[dict[str, Any]] = []
    for entry in g_results:
        if not isinstance(entry, dict) or not isinstance(entry.get("id"), str) or not entry["id"]:
            failures.append(f"{fid}: gestureResults entry missing valid string id")
            continue
        all_ids.append(entry["id"])
        if entry.get("expectation") == "GATED_PASS":
            gated_entries.append(entry)
    if len(all_ids) != len(set(all_ids)):
        failures.append(f"{fid}: duplicate gestureResults IDs detected")
    gated_ids = {g["id"] for g in gated_entries}
    missing_req = sorted(set(required_ids) - gated_ids)
    if missing_req:
        failures.append(f"{fid}: missing required gated gesture IDs {missing_req}")
    gated_passed = sum(1 for g in gated_entries if g.get("passed") is True)
    if acc.get("gatedGesturesTotal") != len(gated_entries):
        failures.append(f"{fid}: gatedGesturesTotal={acc.get('gatedGesturesTotal')} != {len(gated_entries)} gated results")
    if acc.get("gatedGesturesPassed") != gated_passed:
        failures.append(f"{fid}: gatedGesturesPassed={acc.get('gatedGesturesPassed')} != {gated_passed} strict boolean passes")
    if gated_passed < len(gated_entries):
        failures.append(f"{fid}: gated gestureResults {gated_passed}/{len(gated_entries)}")


def evaluate_against_policy(
    report: dict[str, Any],
    baseline: dict[str, Any] | None = None,
    policy: dict[str, Any] | None = None,
    allow_incompatible: bool = False,
    allow_partial_subset: bool = False,
) -> dict[str, Any]:
    pol = policy or DEFAULT_POLICY
    acc_pol = pol["accuracy"]
    perf_pol = pol["performance"]
    prof_name = report.get("profile", "")
    prof_info = PROFILES.get(prof_name, {})

    failures: list[str] = []
    warnings: list[str] = []
    notes: list[str] = []

    req_geo = acc_pol.get("requireGeometryOracle", True) and prof_info.get("require_geometry_oracle", True)
    req_life = acc_pol.get("requireLifecycleCheck", True) and prof_info.get("require_lifecycle", False)

    geo = report.get("geometryOracle")
    if req_geo:
        if geo is None:
            failures.append(f"Required geometryOracle check is missing for profile '{prof_name}'")
        elif not geo.get("passed", False):
            failures.append(f"Geometry oracle failed: {geo.get('failureReason')}")

    life = report.get("lifecycleCheck")
    if req_life:
        if life is None:
            failures.append(f"Required lifecycleCheck is missing for profile '{prof_name}'")
        elif not life.get("passed", False):
            failures.append(f"Lifecycle check failed: {life}")

    if not report["suiteSummary"].get("allWarmDeterministic", False):
        failures.append("Warm OCR output digest was not deterministic across trials")

    for fx in report["fixtures"]:
        fid = fx["fixtureId"]
        acc = fx["accuracy"]
        if not SHA256_RE.match(str(acc.get("outputDigestSha256") or "")):
            failures.append(f"{fid}: missing or invalid accuracy.outputDigestSha256")
        if acc["outOfBoundsWordCount"] > acc_pol.get("maxOutOfBoundsWords", 0):
            failures.append(f"{fid}: outOfBoundsWordCount={acc['outOfBoundsWordCount']}")
        if acc["crossColumnMergeCount"] > acc_pol.get("maxCrossColumnMerges", 0):
            failures.append(f"{fid}: crossColumnMergeCount={acc['crossColumnMergeCount']}")
        if acc["forbiddenEntityViolations"] > acc_pol.get("maxForbiddenEntityViolations", 0):
            failures.append(f"{fid}: forbiddenEntityViolations={acc['forbiddenEntityViolations']}")
        if acc.get("hasNegativeControl") and acc["falsePositiveWordCount"] > acc_pol.get("maxNegativeControlFalsePositives", 0):
            failures.append(f"{fid}: negative control falsePositiveWordCount={acc['falsePositiveWordCount']}")
        req_gesture_ids = (acc_pol.get("requiredGatedGestureIds") or {}).get(fid, [])
        _validate_gesture_results(
            fid,
            acc,
            req_gesture_ids,
            acc_pol.get("requireAllGatedGestures", True),
            failures,
        )
        req_qr_ids = (acc_pol.get("requiredQrCheckIds") or {}).get(fid, [])
        if acc_pol.get("requireAllQrChecks", True):
            qr_list = acc.get("qrCheckResults", [])
            if isinstance(qr_list, list):
                qr_passed_cnt = sum(1 for q in qr_list if isinstance(q, dict) and q.get("passed") is True)
                if acc.get("qrChecksTotal") != len(qr_list) or acc.get("qrChecksPassed") != qr_passed_cnt:
                    failures.append(f"{fid}: QR count mismatch summary=({acc.get('qrChecksPassed')}/{acc.get('qrChecksTotal')}) vs results=({qr_passed_cnt}/{len(qr_list)})")
            if acc["qrChecksPassed"] < acc["qrChecksTotal"]:
                failures.append(f"{fid}: QR/barcode checks {acc['qrChecksPassed']}/{acc['qrChecksTotal']}")
        _validate_named_check_results(
            "qrCheckResults",
            fid,
            acc.get("qrCheckResults", []),
            req_qr_ids,
            acc_pol.get("requireAllQrChecks", True),
            failures,
        )
        if acc_pol.get("requireAllAssistCases", True):
            req_assist = (acc_pol.get("requiredAssistCaseCounts") or {}).get(fid, 0)
            if acc.get("assistCorrectionCasesTotal", 0) < req_assist:
                failures.append(f"{fid}: assistCorrectionCasesTotal={acc.get('assistCorrectionCasesTotal')} < required {req_assist}")
            if acc["assistCorrectionCasesPassed"] < acc["assistCorrectionCasesTotal"]:
                failures.append(f"{fid}: assist correction checks {acc['assistCorrectionCasesPassed']}/{acc['assistCorrectionCasesTotal']}")
        req_crop_ids = (acc_pol.get("requiredCropCheckIds") or {}).get(fid, [])
        _validate_named_check_results(
            "cropCheckResults",
            fid,
            acc.get("cropCheckResults", []),
            req_crop_ids,
            acc_pol.get("requireAllCropChecks", True),
            failures,
        )

    compatibility = "NO_BASELINE"
    perf_gated = False
    is_partial_subset = False
    same_hw = True
    if baseline is not None:
        same_hw = (
            report.get("deviceModel") == baseline.get("deviceModel")
            and report.get("abi") == baseline.get("abi")
            and report.get("androidApi") == baseline.get("androidApi")
        )
        incompat_reasons = []
        for field in ("schemaVersion", "fixtureCatalogVersion", "scorerVersion", "normalizationVersion"):
            if report.get(field) != baseline.get(field):
                incompat_reasons.append(f"{field}: {report.get(field)} != {baseline.get(field)}")
        cur_ids = [f["fixtureId"] for f in report["fixtures"]]
        base_ids = [f["fixtureId"] for f in baseline["fixtures"]]
        cur_set, base_set = set(cur_ids), set(base_ids)

        if incompat_reasons:
            compatibility = "INCOMPATIBLE"
            msg = "Incompatible baseline: " + "; ".join(incompat_reasons)
            if allow_incompatible:
                warnings.append(msg)
            else:
                failures.append(msg)
        elif cur_set != base_set:
            if allow_partial_subset and cur_set and cur_set.issubset(base_set):
                is_partial_subset = True
                compatibility = "PARTIAL_SUBSET"
                warnings.append(
                    f"Partial subset comparison ({len(cur_ids)}/{len(base_ids)} fixtures); "
                    "summaries recomputed over matching fixture subset"
                )
            else:
                compatibility = "WORKLOAD_MISMATCH"
                missing = sorted(base_set - cur_set)
                extra = sorted(cur_set - base_set)
                failures.append(
                    f"Workload mismatch against baseline (missing={missing}, extra={extra}); "
                    "pass --allow-partial-subset for diagnostic subset comparison"
                )
        else:
            cur_cold_id = report.get("coldBenchmark", {}).get("fixtureId")
            base_cold_id = baseline.get("coldBenchmark", {}).get("fixtureId")
            if cur_cold_id and base_cold_id and cur_cold_id != base_cold_id:
                compatibility = "COLD_PROBE_MISMATCH"
                failures.append(f"Cold probe mismatch: candidate={cur_cold_id!r} != baseline={base_cold_id!r}")
            elif report.get("modelAssets") != baseline.get("modelAssets"):
                compatibility = "INTENTIONAL_MODEL_CHANGE"
                notes.append("Model/dictionary asset SHA-256 differs from baseline (intentional model comparison)")
            else:
                compatibility = "COMPATIBLE"

        if compatibility in ("COMPATIBLE", "INTENTIONAL_MODEL_CHANGE", "PARTIAL_SUBSET"):
            base_matched = [f for f in baseline["fixtures"] if f["fixtureId"] in cur_set]
            base_by_id = {f["fixtureId"]: f for f in base_matched}
            base_sum = summarize_fixtures(base_matched) if is_partial_subset else baseline["suiteSummary"]
            cur_sum = report["suiteSummary"]

            for fx in report["fixtures"]:
                fid = fx["fixtureId"]
                base_fx = base_by_id.get(fid)
                if base_fx and fx.get("inputBitmapSha256") and base_fx.get("inputBitmapSha256"):
                    if fx["inputBitmapSha256"] != base_fx["inputBitmapSha256"]:
                        warnings.append(f"{fid}: inputBitmapSha256 changed (renderer/font workload change)")

            def check_drop(label: str, cur_val: float | None, base_val: float | None, max_drop: float):
                if cur_val is not None and base_val is not None:
                    drop = base_val - cur_val
                    if drop > max_drop:
                        failures.append(f"{label} dropped by {drop:.4f} (cur={cur_val:.4f}, base={base_val:.4f}, maxDrop={max_drop:.4f})")

            check_drop("macroExactWordF1", cur_sum["macroExactWordF1"], base_sum["macroExactWordF1"], acc_pol["maxMacroExactF1Drop"])
            check_drop("macroNormalizedWordF1", cur_sum["macroNormalizedWordF1"], base_sum["macroNormalizedWordF1"], acc_pol["maxMacroNormalizedF1Drop"])
            check_drop("macroNormalizedCharAccuracy", cur_sum["macroNormalizedCharAccuracy"], base_sum["macroNormalizedCharAccuracy"], acc_pol["maxMacroNormalizedCharAccDrop"])
            check_drop("macroMeanInkIoU", cur_sum["macroMeanInkIoU"], base_sum["macroMeanInkIoU"], acc_pol["maxMacroMeanInkIoUDrop"])

            for fx in report["fixtures"]:
                fid = fx["fixtureId"]
                base_fx = base_by_id.get(fid)
                if base_fx:
                    if acc_pol.get("requireAllCropChecks", True):
                        base_crops = {c["id"] for c in (base_fx["accuracy"].get("cropCheckResults") or []) if isinstance(c, dict) and isinstance(c.get("id"), str)}
                        cur_crops = {c["id"] for c in (fx["accuracy"].get("cropCheckResults") or []) if isinstance(c, dict) and isinstance(c.get("id"), str)}
                        missing_crops = sorted(base_crops - cur_crops)
                        if missing_crops:
                            failures.append(f"{fid}: missing baseline cropCheckResults IDs {missing_crops}")
                    if acc_pol.get("requireAllQrChecks", True):
                        base_qrs = {q["id"] for q in (base_fx["accuracy"].get("qrCheckResults") or []) if isinstance(q, dict) and isinstance(q.get("id"), str)}
                        cur_qrs = {q["id"] for q in (fx["accuracy"].get("qrCheckResults") or []) if isinstance(q, dict) and isinstance(q.get("id"), str)}
                        missing_qrs = sorted(base_qrs - cur_qrs)
                        if missing_qrs:
                            failures.append(f"{fid}: missing baseline qrCheckResults IDs {missing_qrs}")
                    if acc_pol.get("requireAllGatedGestures", True):
                        base_g = {g["id"] for g in (base_fx["accuracy"].get("gestureResults") or []) if isinstance(g, dict) and g.get("expectation") == "GATED_PASS" and isinstance(g.get("id"), str)}
                        cur_g = {g["id"] for g in (fx["accuracy"].get("gestureResults") or []) if isinstance(g, dict) and g.get("expectation") == "GATED_PASS" and isinstance(g.get("id"), str)}
                        missing_g = sorted(base_g - cur_g)
                        if missing_g:
                            failures.append(f"{fid}: missing baseline gated gesture IDs {missing_g}")
                if not base_fx or fx["accuracy"].get("isNegativeControl"):
                    continue
                max_drop = acc_pol["maxCriticalFixtureF1Drop"] if fx["accuracy"].get("isCritical") else acc_pol["maxAnyFixtureF1Drop"]
                check_drop(
                    f"{fid} exactWordF1",
                    fx["accuracy"]["exactWordMatch"]["f1"],
                    base_fx["accuracy"]["exactWordMatch"]["f1"],
                    max_drop,
                )

            if not same_hw:
                warnings.append(
                    f"CROSS_DEVICE_INFO: latency is informational ({report.get('deviceModel')}/{report.get('abi')}/API {report.get('androidApi')} vs "
                    f"{baseline.get('deviceModel')}/{baseline.get('abi')}/API {baseline.get('androidApi')})"
                )
            elif not prof_info.get("enforce_latency", False):
                notes.append(f"Profile '{prof_name}' treats latency as informational")
            elif report.get("thermalCompromised"):
                warnings.append("Thermal throttling detected (>= MODERATE); latency gate downgraded to warning")
            elif not report.get("interactiveVerified", False):
                warnings.append("Non-interactive or unknown display state detected during timed trials; latency gate downgraded to warning")
            else:
                perf_gated = True
                if not is_partial_subset:
                    cur_cold = report["coldBenchmark"]["stats"].get("median")
                    base_cold = baseline["coldBenchmark"]["stats"].get("median")
                    if cur_cold is not None and base_cold is not None and base_cold > 0:
                        allowed_cold = base_cold + max(
                            perf_pol["maxColdTotalMsRegressionAbsMs"],
                            base_cold * perf_pol["maxColdTotalMsRegressionPct"] / 100.0,
                        )
                        if cur_cold > allowed_cold:
                            failures.append(f"Process-cold median regressed: {cur_cold:.2f}ms > {allowed_cold:.2f}ms (base={base_cold:.2f}ms)")
                cur_warm_sum = cur_sum.get("sumWarmMedianMs")
                base_warm_sum = base_sum.get("sumWarmMedianMs")
                if cur_warm_sum is not None and base_warm_sum is not None and base_warm_sum > 0:
                    allowed_sum = base_warm_sum + max(
                        perf_pol["maxWarmSuiteSumRegressionAbsMs"],
                        base_warm_sum * perf_pol["maxWarmSuiteSumRegressionPct"] / 100.0,
                    )
                    if cur_warm_sum > allowed_sum:
                        failures.append(f"Summed warm median regressed: {cur_warm_sum:.2f}ms > {allowed_sum:.2f}ms (base={base_warm_sum:.2f}ms)")
                for fx in report["fixtures"]:
                    fid = fx["fixtureId"]
                    base_fx = base_by_id.get(fid)
                    if not base_fx:
                        continue
                    cur_med = fx["warmStats"]["wallTotalMs"].get("median")
                    base_med = base_fx["warmStats"]["wallTotalMs"].get("median")
                    if cur_med is not None and base_med is not None and base_med > 0:
                        allowed_fx = base_med + max(
                            perf_pol["maxWarmFixtureMedianRegressionAbsMs"],
                            base_med * perf_pol["maxWarmFixtureMedianRegressionPct"] / 100.0,
                        )
                        if cur_med > allowed_fx:
                            failures.append(f"{fid} warm median regressed: {cur_med:.2f}ms > {allowed_fx:.2f}ms (base={base_med:.2f}ms)")

    ineligible_reasons: list[str] = []
    if failures:
        ineligible_reasons.append("Evaluation failed")
    if not prof_info.get("promotable", False):
        ineligible_reasons.append(f"Profile '{prof_name}' is not promotable (use 'standard' or 'full')")
    if report.get("thermalCompromised"):
        ineligible_reasons.append("Thermal throttling detected during run")
    if not report.get("interactiveVerified", False):
        ineligible_reasons.append("Display was non-interactive or unknown during timed trials")
    if report.get("skippedChecks"):
        ineligible_reasons.append(f"Required checks were skipped: {report.get('skippedChecks')}")
    if compatibility in ("INCOMPATIBLE", "PARTIAL_SUBSET", "WORKLOAD_MISMATCH", "COLD_PROBE_MISMATCH"):
        ineligible_reasons.append(f"Compatibility state '{compatibility}' is ineligible for baseline promotion")
    if baseline is not None and not same_hw:
        ineligible_reasons.append(
            f"Hardware mismatch against existing baseline ({report.get('deviceModel')}/{report.get('abi')}/API {report.get('androidApi')} vs "
            f"{baseline.get('deviceModel')}/{baseline.get('abi')}/API {baseline.get('androidApi')})"
        )

    return {
        "passed": len(failures) == 0,
        "compatibility": compatibility,
        "partialSubset": is_partial_subset,
        "performanceGated": perf_gated,
        "baselineEligible": len(ineligible_reasons) == 0,
        "baselineIneligibleReasons": ineligible_reasons,
        "failures": failures,
        "warnings": warnings,
        "notes": notes,
    }


def render_markdown_summary(
    report: dict[str, Any],
    evaluation: dict[str, Any],
    baseline: dict[str, Any] | None = None,
    host_only: bool = False,
) -> str:
    if host_only:
        return (
            "## SnipSearch Text Test Suite — Host CI Summary\n\n"
            "- **Status:** Host unit, geometry oracle, scorer, protocol, and APK isolation checks passed.\n"
            "- **Real-Engine On-Device Checks:** `NOT RUN (host CI)` — run `./scripts/run-text-suite.py run --profile standard` against a physical Pixel or local emulator to verify PP-OCRv6 Tiny accuracy and latency.\n"
        )

    s = report["suiteSummary"]
    cold_med = report["coldBenchmark"]["stats"].get("median")
    verdict = "PASS" if evaluation["passed"] else "FAIL"
    subset_tag = " (PARTIAL SUBSET)" if evaluation.get("partialSubset") else ""
    lines = [
        f"## SnipSearch Text Test & Benchmark Report — **{verdict}{subset_tag}**",
        "",
        f"- **Device:** {report.get('deviceModel')} (`{report.get('abi')}`, API {report.get('androidApi')}) | **Profile:** `{report.get('profile')}` | **Compatibility:** `{evaluation['compatibility']}`",
        f"- **Macro Exact Word F1:** `{_fmt_pct(s['macroExactWordF1'])}` | **Macro Char Acc:** `{_fmt_pct(s['macroNormalizedCharAccuracy'])}` | **Median Ink IoU:** `{_fmt_num(s['macroMedianInkIoU'])}` | **Target IoU:** `{_fmt_num(s.get('macroMedianTargetIoU'))}` | **Neg-Control FPs:** `{s['negativeControlFalsePositiveWords']}`",
        f"- **Process-Cold Median:** `{_fmt_ms(cold_med)}` | **Summed Warm Median:** `{_fmt_ms(s['sumWarmMedianMs'])}` | **Interactive:** `{report.get('interactiveVerified')}` | **Thermal Throttled:** `{report.get('thermalCompromised')}` | **Baseline Eligible:** `{evaluation.get('baselineEligible')}`",
        "",
    ]

    if evaluation["failures"]:
        lines.append("### Failures")
        for f in evaluation["failures"]:
            lines.append(f"- {f}")
        lines.append("")
    if evaluation["warnings"]:
        lines.append("### Warnings")
        for w in evaluation["warnings"]:
            lines.append(f"- {w}")
        lines.append("")

    base_by_id = {f["fixtureId"]: f for f in baseline["fixtures"]} if baseline else {}
    lines.extend([
        "| Fixture | Lines (Pred/GT) | Words (Pred/GT) | Exact F1 | Char Acc | Ink IoU | Warm Median | Delta |",
        "| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |",
    ])
    for fx in report["fixtures"]:
        fid = fx["fixtureId"]
        acc = fx["accuracy"]
        base_fx = base_by_id.get(fid)
        w_med = fx["warmStats"]["wallTotalMs"].get("median")
        if acc.get("hasNegativeControl"):
            f1_str = f"FP={acc['falsePositiveWordCount']}"
            char_str = "-"
            iou_str = "-"
        else:
            f1_str = _fmt_pct(acc["exactWordMatch"]["f1"])
            char_str = _fmt_pct(acc["normalizedCharAccuracy"])
            iou_str = _fmt_num(acc["medianInkIoU"])
        delta_str = "-"
        if base_fx and w_med is not None and base_fx["warmStats"]["wallTotalMs"].get("median") is not None:
            diff_ms = w_med - base_fx["warmStats"]["wallTotalMs"]["median"]
            delta_str = f"{diff_ms:+.1f}ms"
        lines.append(
            f"| `{fid}` | {acc['predLines']}/{acc['gtLines']} | {acc['predWords']}/{acc['gtWords']} | "
            f"{f1_str} | {char_str} | {iou_str} | {_fmt_ms(w_med)} | {delta_str} |"
        )
    lines.append("")
    return "\n".join(lines)


def render_html_report(report: dict[str, Any], evaluation: dict[str, Any], baseline: dict[str, Any] | None = None) -> str:
    """Self-contained interactive HTML + inline SVG report with strict boundary validation."""
    previews = report.get("previews", {})
    cards_html = []
    for fx in report["fixtures"]:
        fid = fx["fixtureId"]
        acc = fx["accuracy"]
        prev = previews.get(fid)
        svg_overlay = ""
        if prev and prev.get("pngBase64"):
            safe_b64 = sanitize_png_base64(prev["pngBase64"])
            ov = prev.get("overlay") or {}
            w = _require_int(ov.get("width", fx.get("width", 1080)), f"{fid}.width")
            h = _require_int(ov.get("height", fx.get("height", 2340)), f"{fid}.height")
            if w <= 0 or h <= 0:
                raise ValueError(f"Non-positive preview dimensions for {fid}: {w}x{h}")
            rects = []
            for g in ov.get("gtWords", []):
                l, t, r, b = (_require_int(x, f"{fid}.gtWord") for x in g["inkBounds"])
                rects.append(f'<rect x="{l}" y="{t}" width="{r - l}" height="{b - t}" fill="none" stroke="#22c55e" stroke-width="2" />')
            for p in ov.get("predWords", []):
                l, t, r, b = (_require_int(x, f"{fid}.predWord") for x in p["bounds"])
                rects.append(f'<rect x="{l}" y="{t}" width="{r - l}" height="{b - t}" fill="rgba(59,130,246,0.14)" stroke="#3b82f6" stroke-width="2" />')
            for z in ov.get("nonTextZones", []):
                l, t, r, b = (_require_int(x, f"{fid}.nonTextZone") for x in z["bounds"])
                rects.append(f'<rect x="{l}" y="{t}" width="{r - l}" height="{b - t}" fill="none" stroke="#f59e0b" stroke-width="2" stroke-dasharray="6,4" />')
            svg_overlay = (
                f'<div class="preview-wrap">'
                f'<img src="data:image/png;base64,{safe_b64}" alt="{html.escape(fid)}" />'
                f'<svg viewBox="0 0 {w} {h}" preserveAspectRatio="none">{"".join(rects)}</svg>'
                f"</div>"
            )
        w_med = fx["warmStats"]["wallTotalMs"].get("median")
        f1_disp = f"FP: {acc['falsePositiveWordCount']}" if acc.get("hasNegativeControl") else _fmt_pct(acc["exactWordMatch"]["f1"])
        cards_html.append(
            f'<div class="card"><h3>{html.escape(fid)}</h3>'
            f'<div class="meta">Lines {acc["predLines"]}/{acc["gtLines"]} · Words {acc["predWords"]}/{acc["gtWords"]} · '
            f'Exact F1: {html.escape(f1_disp)} · Warm Median: {html.escape(_fmt_ms(w_med))}</div>'
            f"{svg_overlay}</div>"
        )

    verdict = "PASS" if evaluation["passed"] else "FAIL"
    summary_md = html.escape(render_markdown_summary(report, evaluation, baseline))
    return f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<title>SnipSearch Text Test Suite Report</title>
<style>
  body {{ font-family: system-ui, sans-serif; margin: 24px; background: #0f172a; color: #e2e8f0; }}
  h1, h2, h3 {{ margin: 0 0 8px 0; }}
  .badge {{ display: inline-block; padding: 4px 10px; border-radius: 999px; font-weight: 600; background: {"#166534" if evaluation["passed"] else "#991b1b"}; }}
  .grid {{ display: grid; grid-template-columns: repeat(auto-fill, minmax(320px, 1fr)); gap: 16px; margin-top: 20px; }}
  .card {{ background: #1e293b; border: 1px solid #334155; border-radius: 12px; padding: 14px; }}
  .meta {{ font-size: 13px; color: #94a3b8; margin-bottom: 10px; }}
  .preview-wrap {{ position: relative; width: 100%; }}
  .preview-wrap img {{ display: block; width: 100%; height: auto; border-radius: 8px; }}
  .preview-wrap svg {{ position: absolute; inset: 0; width: 100%; height: 100%; pointer-events: none; }}
  pre {{ background: #1e293b; padding: 14px; border-radius: 10px; overflow-x: auto; font-size: 12px; }}
</style>
</head>
<body>
  <h1>SnipSearch Text Test Suite <span class="badge">{verdict}</span></h1>
  <pre>{summary_md}</pre>
  <div class="grid">{"".join(cards_html)}</div>
</body>
</html>
"""


def _fmt_pct(val: float | None) -> str:
    return "-" if val is None else f"{val * 100:.2f}%"


def _fmt_num(val: float | None) -> str:
    return "-" if val is None else f"{val:.3f}"


def _fmt_ms(val: float | None) -> str:
    return "-" if val is None else f"{val:.1f}ms"


def aggregate_ab_pairs(pairs: list[dict[str, Any]]) -> dict[str, Any]:
    """Computes paired (head - base) latency and accuracy deltas across alternating A/B pairs."""
    if not pairs:
        raise ValueError("At least one A/B pair is required")

    suite_deltas: list[float] = []
    cold_deltas: list[float] = []
    acc_keys = ("macroExactWordF1", "macroNormalizedWordF1", "macroNormalizedCharAccuracy", "macroMeanInkIoU")
    acc_deltas: dict[str, list[float]] = {k: [] for k in acc_keys}
    fixture_order: list[str] = [f["fixtureId"] for f in pairs[0]["base"].get("fixtures", [])]
    fixture_lat_deltas: dict[str, list[float]] = {fid: [] for fid in fixture_order}
    fixture_f1_deltas: dict[str, list[float]] = {fid: [] for fid in fixture_order}
    per_pair_records: list[dict[str, Any]] = []

    for idx, pair in enumerate(pairs):
        base = pair["base"]
        head = pair["head"]
        base_sum = base.get("suiteSummary", {})
        head_sum = head.get("suiteSummary", {})

        b_warm_sum = base_sum.get("sumWarmMedianMs")
        h_warm_sum = head_sum.get("sumWarmMedianMs")
        suite_delta = (h_warm_sum - b_warm_sum) if (b_warm_sum is not None and h_warm_sum is not None) else None
        if suite_delta is not None:
            suite_deltas.append(float(suite_delta))

        b_cold = base.get("coldBenchmark", {}).get("stats", {}).get("median")
        h_cold = head.get("coldBenchmark", {}).get("stats", {}).get("median")
        cold_delta = (h_cold - b_cold) if (b_cold is not None and h_cold is not None) else None
        if cold_delta is not None:
            cold_deltas.append(float(cold_delta))

        for k in acc_keys:
            bv = base_sum.get(k)
            hv = head_sum.get(k)
            if bv is not None and hv is not None:
                acc_deltas[k].append(float(hv - bv))

        base_by_id = {f["fixtureId"]: f for f in base.get("fixtures", [])}
        head_by_id = {f["fixtureId"]: f for f in head.get("fixtures", [])}
        for fid in fixture_order:
            bf = base_by_id.get(fid)
            hf = head_by_id.get(fid)
            if not bf or not hf:
                continue
            bw = bf.get("warmStats", {}).get("wallTotalMs", {}).get("median")
            hw = hf.get("warmStats", {}).get("wallTotalMs", {}).get("median")
            if bw is not None and hw is not None:
                fixture_lat_deltas[fid].append(float(hw - bw))
            bf1 = bf.get("accuracy", {}).get("exactWordMatch", {}).get("f1")
            hf1 = hf.get("accuracy", {}).get("exactWordMatch", {}).get("f1")
            if bf1 is not None and hf1 is not None:
                fixture_f1_deltas[fid].append(float(hf1 - bf1))

        per_pair_records.append({
            "pairIndex": pair.get("pairIndex", idx),
            "order": pair.get("order", "base_then_head" if idx % 2 == 0 else "head_then_base"),
            "suiteSumDeltaMs": round(suite_delta, 3) if suite_delta is not None else None,
            "coldMedianDeltaMs": round(cold_delta, 3) if cold_delta is not None else None,
            "baseInteractive": base.get("interactiveVerified"),
            "headInteractive": head.get("interactiveVerified"),
            "baseThermalCompromised": base.get("thermalCompromised"),
            "headThermalCompromised": head.get("thermalCompromised"),
        })

    def _signs(deltas: list[float]) -> dict[str, int]:
        return {
            "fasterHeadPairs": sum(1 for d in deltas if d < 0),
            "slowerHeadPairs": sum(1 for d in deltas if d > 0),
            "tiedPairs": sum(1 for d in deltas if d == 0),
        }

    per_fixture = {}
    for fid in fixture_order:
        lats = fixture_lat_deltas[fid]
        per_fixture[fid] = {
            "warmMedianDeltaMs": compute_stats(lats),
            "exactF1Delta": compute_stats(fixture_f1_deltas[fid]),
            **_signs(lats),
        }

    return {
        "pairCount": len(pairs),
        "perPair": per_pair_records,
        "suiteLatencyDeltaMs": compute_stats(suite_deltas),
        "suiteSigns": _signs(suite_deltas),
        "coldLatencyDeltaMs": compute_stats(cold_deltas),
        "accuracyDeltas": {k: compute_stats(acc_deltas[k]) for k in acc_keys},
        "perFixture": per_fixture,
    }


def render_ab_markdown_summary(ab_report: dict[str, Any]) -> str:
    s_lat = ab_report["suiteLatencyDeltaMs"]
    c_lat = ab_report["coldLatencyDeltaMs"]
    signs = ab_report["suiteSigns"]
    lines = [
        "## SnipSearch Text Suite — Paired A/B Comparison",
        "",
        f"- **Pairs:** `{ab_report['pairCount']}` (alternating AB/BA order)",
        f"- **Suite Warm Sum Delta (head - base):** median `{_fmt_ms(s_lat.get('median'))}`, IQR `{_fmt_ms(s_lat.get('iqr'))}` (faster/slower/tied: {signs['fasterHeadPairs']}/{signs['slowerHeadPairs']}/{signs['tiedPairs']})",
        f"- **Process-Cold Delta (head - base):** median `{_fmt_ms(c_lat.get('median'))}`, IQR `{_fmt_ms(c_lat.get('iqr'))}`",
        "",
        "| Fixture | Warm Delta Median | IQR | Faster/Slower/Tied | Exact F1 Delta Median |",
        "| :--- | :---: | :---: | :---: | :---: |",
    ]
    for fid, info in ab_report["perFixture"].items():
        w = info["warmMedianDeltaMs"]
        f1 = info["exactF1Delta"]
        f1_str = "-" if f1.get("median") is None else f"{f1['median'] * 100:+.2f}%"
        lines.append(
            f"| `{fid}` | {_fmt_ms(w.get('median'))} | {_fmt_ms(w.get('iqr'))} | "
            f"{info['fasterHeadPairs']}/{info['slowerHeadPairs']}/{info['tiedPairs']} | {f1_str} |"
        )
    lines.append("")
    return "\n".join(lines)
