#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO_ROOT"


CI_REMOTE="${CI_REMOTE:-ci}"
BASE_REF="${BASE_REF:-feat/wave-p0-base}"
MAIN_REF="${MAIN_REF:-origin/main}"
MAX_APK_BYTES=36700160 # 35 MB


resolve_git_ref() {
  local ref="$1"
  if git rev-parse --verify "$ref" >/dev/null 2>&1; then
    printf '%s\n' "$ref"
    return 0
  fi
  if git rev-parse --verify "refs/remotes/$CI_REMOTE/$ref" >/dev/null 2>&1; then
    printf '%s\n' "refs/remotes/$CI_REMOTE/$ref"
    return 0
  fi
  return 1
}


RESOLVED_BASE_REF="$(resolve_git_ref "$BASE_REF")" || {
  echo "FAIL: Could not resolve P0-0 base ref '$BASE_REF' locally or on $CI_REMOTE" >&2
  exit 1
}
RESOLVED_MAIN_REF="$(resolve_git_ref "$MAIN_REF" || resolve_git_ref "main")" || {
  echo "FAIL: Could not resolve main ref ('$MAIN_REF' or 'main')" >&2
  exit 1
}


echo "=== [1/7] Full Multi-Module Unit Tests, androidTest Compile & Lint ==="
./gradlew --no-daemon \
  :core-model:test \
  :core-evaluator:test \
  :core-platform-api:testDebugUnitTest \
  :engine-media:testDebugUnitTest \
  :engine-render:testDebugUnitTest \
  :engine-ai:testDebugUnitTest \
  :ui-studio:testDebugUnitTest \
  :app:testDebugUnitTest \
  :ui-studio:compileDebugAndroidTestKotlin \
  :core-platform-api:lintDebug \
  :engine-media:lintDebug \
  :engine-render:lintDebug \
  :app:assembleDebug \
  :app:assembleRelease


echo "=== [2/7] Cross-Track Regression Suites Explicit XML Verification ==="
python3 - << 'PY'
import xml.etree.ElementTree as ET
from pathlib import Path


required_suites = [
    Path("ui-studio/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.ui.WaveP0IntegrationInvariantsTest.xml"),
    Path("engine-render/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.render.export.ExportFrameRenderParamsTest.xml"),
    Path("engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.audio.MediaClipBlockReaderInitialSampleRateTest.xml"),
]
for xp in required_suites:
    if not xp.is_file():
        raise SystemExit(f"FAIL: Required regression JUnit XML missing after Step [1/7]: {xp}")
    root = ET.parse(xp).getroot()
    t = int(root.attrib.get("tests", 0))
    f = int(root.attrib.get("failures", 0)) + int(root.attrib.get("errors", 0))
    if t <= 0 or f != 0:
        raise SystemExit(f"FAIL: Regression suite {xp.name} invalid (tests={t}, failures_or_errors={f})")
    print(f"PASS: Verified {xp.name} (tests={t}, failures=0)")
PY


echo "=== [3/7] Release APK Size (< 35 MB), zipalign 16 KB & ELF PT_LOAD 16 KB Alignment ==="
RELEASE_APK="app/build/outputs/apk/release/app-release.apk"
if [ ! -f "$RELEASE_APK" ]; then
  RELEASE_APK="app/build/outputs/apk/release/app-release-unsigned.apk"
fi
test -f "$RELEASE_APK"
APK_BYTES="$(wc -c < "$RELEASE_APK" | tr -d '[:space:]')"
if [ "$APK_BYTES" -ge "$MAX_APK_BYTES" ]; then
  echo "FAIL: Release APK ${APK_BYTES} bytes >= 35 MB (${MAX_APK_BYTES})" >&2
  exit 1
fi
echo "OK: Release APK size = ${APK_BYTES} bytes (< ${MAX_APK_BYTES})"


ZIPALIGN_BIN="$(command -v zipalign || find "${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools" -name zipalign 2>/dev/null | sort -V | tail -n 1 || true)"
test -n "$ZIPALIGN_BIN" && test -x "$ZIPALIGN_BIN"
"$ZIPALIGN_BIN" -c -P 16 4 "$RELEASE_APK"


OUT_DIR="${OUT_DIR:-/tmp/kinetix-p0-int-burst}"
mkdir -p "$OUT_DIR/metrics"
python3 - "$RELEASE_APK" "$APK_BYTES" "$OUT_DIR/metrics/avd_metrics.json" << 'PY'
import glob, json, struct, sys, xml.etree.ElementTree as ET, zipfile


apk, apk_bytes, metrics_out = sys.argv[1], int(sys.argv[2]), sys.argv[3]
elf64_count = 0
elf64_by_abi = {}
with zipfile.ZipFile(apk, "r") as zf:
    so_entries = [n for n in zf.namelist() if n.startswith("lib/") and n.endswith(".so")]
    if not so_entries:
        raise SystemExit("FAIL: No native .so libraries found in release APK")
    for name in so_entries:
        data = zf.read(name)
        if data[:4] != b"\x7fELF":
            raise SystemExit(f"FAIL: {name} is not an ELF binary")
        ei_class = data[4]
        if ei_class != 2:
            continue
        elf64_count += 1
        abi = name.split("/")[1] if len(name.split("/")) > 2 else "unknown"
        elf64_by_abi[abi] = elf64_by_abi.get(abi, 0) + 1
        e_phoff = struct.unpack_from("<Q", data, 32)[0]
        e_phentsize = struct.unpack_from("<H", data, 54)[0]
        e_phnum = struct.unpack_from("<H", data, 56)[0]
        pt_loads = 0
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            p_type = struct.unpack_from("<I", data, off)[0]
            if p_type == 1:  # PT_LOAD
                pt_loads += 1
                p_align = struct.unpack_from("<Q", data, off + 48)[0]
                if p_align < 16384:
                    raise SystemExit(f"FAIL: {name} PT_LOAD align={p_align} < 16384")
        if pt_loads < 1:
            raise SystemExit(f"FAIL: {name} has 0 PT_LOAD segments")
if elf64_count < 10:
    raise SystemExit(f"FAIL: Expected >= 10 64-bit .so libs across arm64-v8a + x86_64, found {elf64_count} ({elf64_by_abi})")
tests_total = tests_failed = tests_skipped = 0
per_module = {}
for xp in sorted(glob.glob("**/build/test-results/**/TEST-*.xml", recursive=True)):
    mod = xp.split("/build/test-results/")[0]
    r = ET.parse(xp).getroot()
    t = int(r.attrib.get("tests", 0))
    f = int(r.attrib.get("failures", 0)) + int(r.attrib.get("errors", 0))
    s = int(r.attrib.get("skipped", 0))
    tests_total += t
    tests_failed += f
    tests_skipped += s
    entry = per_module.setdefault(mod, {"total": 0, "passed": 0, "failed": 0, "skipped": 0})
    entry["total"] += t
    entry["failed"] += f
    entry["skipped"] += s
    entry["passed"] += max(0, t - f - s)
if tests_total <= 0 or tests_failed != 0:
    raise SystemExit(f"FAIL: Invalid aggregated JVM unit test totals (total={tests_total}, failed={tests_failed})")
tests_passed = max(0, tests_total - tests_failed - tests_skipped)
with open(metrics_out, "w", encoding="utf-8") as fh:
    json.dump(
        {
            "release_apk": apk,
            "apk_bytes": apk_bytes,
            "elf64_count": elf64_count,
            "elf64_by_abi": elf64_by_abi,
            "unit_tests_total": tests_total,
            "unit_tests_passed": tests_passed,
            "unit_tests_failed": tests_failed,
            "per_module_tests": per_module,
        },
        fh,
        indent=2,
    )
print(f"PASS: {elf64_count} 64-bit .so libraries verified 16 KB ELF PT_LOAD aligned ({elf64_by_abi}; unit_tests_passed={tests_passed})")
for mod, stats in sorted(per_module.items()):
    print(f"  module={mod}: passed={stats['passed']} failed={stats['failed']} skipped={stats['skipped']} total={stats['total']}")
PY


echo "=== [4/7] Dual Debug + Release Merged Manifest Play Compliance Audit ==="
DEBUG_MANIFEST="app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml"
RELEASE_MANIFEST="app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml"
test -f "$DEBUG_MANIFEST"
test -f "$RELEASE_MANIFEST"


python3 - "$DEBUG_MANIFEST" "$RELEASE_MANIFEST" << 'PY'
import sys, xml.etree.ElementTree as ET


ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
FORBIDDEN_PREFIXES = (
    "android.permission.CAMERA",
    "android.permission.RECORD_AUDIO",
    "android.permission.READ_MEDIA_",
    "android.permission.MANAGE_EXTERNAL_STORAGE",
    "android.permission.READ_EXTERNAL_STORAGE",
)
ALLOWED_EXACT = {
    # LAN-only P2P (TASK-062B, approved 2026-12-22).
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.ACCESS_WIFI_STATE",
    "android.permission.CHANGE_WIFI_MULTICAST_STATE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.VIBRATE",
    "android.permission.WRITE_EXTERNAL_STORAGE",
    "com.kinetix3d.studio.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
}


for mpath in sys.argv[1:]:
    root = ET.parse(mpath).getroot()
    perm_nodes = root.findall("uses-permission") + root.findall("uses-permission-sdk-23")
    for e in perm_nodes:
        p = e.attrib.get(f"{ANDROID_NS}name", "")
        if any(p == f or p.startswith(f) for f in FORBIDDEN_PREFIXES):
            raise SystemExit(f"FAIL: Forbidden permission {p} found in {mpath}")
        if p not in ALLOWED_EXACT:
            raise SystemExit(f"FAIL: Unexpected permission {p} found in {mpath}")
        if p == "android.permission.WRITE_EXTERNAL_STORAGE":
            if e.attrib.get(f"{ANDROID_NS}maxSdkVersion") != "28":
                raise SystemExit(f"FAIL: WRITE_EXTERNAL_STORAGE missing maxSdkVersion=28 in {mpath}")


    gles_ok = any(
        f.attrib.get(f"{ANDROID_NS}glEsVersion") == "0x00030000"
        and f.attrib.get(f"{ANDROID_NS}required") == "true"
        for f in root.findall("uses-feature")
    )
    if not gles_ok:
        raise SystemExit(f"FAIL: Missing required GLES 3.0 <uses-feature> in {mpath}")


    app = root.find("application")
    if app is None:
        raise SystemExit(f"FAIL: Missing <application> element in {mpath}")
    if app.attrib.get(f"{ANDROID_NS}hardwareAccelerated") != "true":
        raise SystemExit(f"FAIL: <application> must set android:hardwareAccelerated=\"true\" in {mpath}")
    if app.attrib.get(f"{ANDROID_NS}largeHeap") == "true":
        raise SystemExit(f"FAIL: <application> must not set android:largeHeap=\"true\" in {mpath}")


print("PASS: Both debug and release merged manifests pass Play permissions, GLES 3.0, hardwareAccelerated, and !largeHeap checks")
PY


echo "=== [5/7] Standalone ktlint-1.8.0 & Fail-Closed Zero Dead Wires Audit ==="
KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
if [ ! -x "$KTLINT_BIN" ]; then
  KTLINT_BIN="$(command -v ktlint || true)"
fi
test -n "$KTLINT_BIN" && test -x "$KTLINT_BIN" || {
  echo "FAIL: Standalone ktlint binary not found at \$HOME/.cache/check-on-phone/ktlint-1.8.0 or PATH" >&2
  exit 1
}


mapfile -t TOUCHED_KT < <(
  {
    git diff --name-only --diff-filter=ACMRT "$(git merge-base "$RESOLVED_MAIN_REF" HEAD)"
    git ls-files --others --exclude-standard
  } | { grep -E '\.kts?$' || true; } | sort -u
)
if [ "${#TOUCHED_KT[@]}" -gt 0 ]; then
  "$KTLINT_BIN" --relative "${TOUCHED_KT[@]}"
else
  echo "WARN: No touched .kt/.kts files found relative to $RESOLVED_MAIN_REF"
fi


# Fail-closed protected-6 check relative to P0-0 base + global dead-wire audit
python3 scripts/audit_dead_wires.py --check-git-base "$RESOLVED_BASE_REF"
python3 scripts/audit_dead_wires.py


echo "=== [6/7] Post-ktlint API <= 36 AVD Connected Compose UI Tests (P0-A + P0-B 8/8 + P0-C 3x + P0-D Gate 0) ==="
# Run post-ktlint on an API <= 36 AVD (bypassing Espresso 3.5.1 / API 37 InputManager.getInstance() incompatibility)
# Set SKIP_AVD_CONNECTED=1 ONLY for offline VM static pre-checks; full P0-INT certification requires the archived log.
if [ "${SKIP_AVD_CONNECTED:-0}" != "1" ]; then
  AVD_SERIAL="${AVD_SERIAL:-$(adb devices | awk 'NR>1 && $1 ~ /^emulator-/ && $2=="device" {print $1; exit}')}"
  test -n "$AVD_SERIAL" || { echo "FAIL: No connected API <= 36 AVD found (set AVD_SERIAL or SKIP_AVD_CONNECTED=1 for static-only pre-check)" >&2; exit 1; }
  AVD_SDK="$(adb -s "$AVD_SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
  if [ "${AVD_SDK:-99}" -gt 36 ]; then
    echo "FAIL: Connected AVD $AVD_SERIAL is API $AVD_SDK (> 36); Espresso 3.5.1 requires API <= 36 AVD" >&2
    exit 1
  fi
  ANDROID_SERIAL="$AVD_SERIAL" ./gradlew --no-daemon :ui-studio:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class="com.kinetix3d.ui.TimelineGestureAndPortraitUiTest,com.kinetix3d.ui.P0BPointerGestureTest,com.kinetix3d.ui.OperatorInspectorUiTest,com.kinetix3d.ui.NodeStudioGestureUiTest,com.kinetix3d.ui.TextAuthoringUiTest,com.kinetix3d.ui.AudioMixerAndExportSheetUiTest,com.kinetix3d.ui.WaveP0IntegrationComposeSignatureTest" \
    --info 2>&1 | tee "$OUT_DIR/connected_android_test.log"
  test -s "$OUT_DIR/connected_android_test.log"
  echo "PASS: Post-ktlint connectedDebugAndroidTest passed on API $AVD_SDK AVD ($AVD_SERIAL) and archived to $OUT_DIR/connected_android_test.log"
else
  echo "INFO: SKIP_AVD_CONNECTED=1 set; skipping connectedDebugAndroidTest for static pre-check (MUST run on API <= 36 AVD before publish)."
fi


echo "=== [7/7] Bash Syntax Check on All Wave P0 Scripts ==="
for sh_file in scripts/verify_p00_base.sh \
               scripts/wave_p0_burst_p0a_fragment.sh \
               scripts/verify_p0b_avd.sh scripts/burst_p0b_sm_m366b.sh \
               scripts/verify_task_p0c_avd.sh scripts/verify_task_p0c_device_burst.sh \
               scripts/verify_p0d_avd.sh scripts/burst_p0d_sm_m366b.sh \
               scripts/verify_p0_int_avd.sh scripts/burst_p0_int_sm_m366b.sh; do
  if [ -f "$sh_file" ]; then
    bash -n "$sh_file"
  fi
done


echo "PASS: verify_p0_int_avd.sh completed all 7 gates."
