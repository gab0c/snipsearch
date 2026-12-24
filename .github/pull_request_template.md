## Summary

<!-- Describe what this PR changes and which single milestone or package boundary (`assistant`, `extraction`, `extraction.ocr`, `search`, `security`, `storage`, `ui`) it targets. -->

## Verification

- [ ] `./scripts/verify-local.sh` passed (strict dependency verification, `lintRelease`, `testDebugUnitTest`, `assembleRelease` + 16 KB ELF alignment, `check-release-isolation.sh`, `check-apk-policy.py`, and Python text-suite host tests)
- [ ] Dependency verification intact (no unpinned dependencies; `gradle/libs.versions.toml`, `gradle/verification-metadata.xml`, and `gradle/verification-keyring.keys` updated via `AGENTS.md` §3.2 if dependencies changed)
- [ ] Privacy and security invariants preserved (zero disk persistence for captures, no release `signingConfigs`, no device serials or personal screen data in diffs/reports)

## On-Device Text Suite (Required for OCR / Extraction / Overlay PRs)

<!-- Applies when changing `extraction`, `extraction.ocr`, overlay text selection/gesture/crop logic (`ui`), or the suite itself. See `docs/text-test-suite.md` and `docs/development.md`. Omit device serials. -->

- [ ] Ran `scripts/with-android-env.sh python3 scripts/run-text-suite.py run --profile standard --compare docs/benchmarks/text-suite/baselines/pixel-7-pro-arm64.json --policy docs/benchmarks/text-suite/policy.json` on an awake physical Pixel 7 Pro (or N/A — explain below)
- [ ] Ran `compare-ab --pairs 3` / `update-baseline` (if latency/accuracy changed or a verified baseline update is included)

- **Target (model / API / build):** <!-- e.g., Pixel 7 Pro (`arm64-v8a`, Android API 37), or N/A -->
- **Verdict & gates:** <!-- `COMPATIBLE` / `PASS`, or `NOT RUN` with reason -->
- **Accuracy & negative control:** <!-- Macro Exact Word F1, Macro Char Accuracy, Ink/Target IoU, `nontext_icons_negative` FPs -->
- **Latency medians:** <!-- Process-cold ms, warm suite sum ms -->
