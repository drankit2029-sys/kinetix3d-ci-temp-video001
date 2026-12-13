#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
SERIAL="${ADB_SERIAL:-emulator-5554}"
PKG="${APP_PKG:-com.kinetix3d.studio}"
ALLOW_SKIP_AVD="${ALLOW_SKIP_AVD:-0}"
ANIM_SCALE_DIRTY=0
FONT_SCALE_DIRTY=0
LEASE_ID=""


if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource avd --need exclusive --ttl 1800 2>/dev/null || true)"
fi


cleanup_gate_e() {
  if [ "${ANIM_SCALE_DIRTY:-0}" -eq 1 ]; then
    adb -s "$SERIAL" shell settings put global animator_duration_scale 1 >/dev/null 2>&1 || true
    ANIM_SCALE_DIRTY=0
  fi
  if [ "${FONT_SCALE_DIRTY:-0}" -eq 1 ]; then
    adb -s "$SERIAL" shell settings put system font_scale 1.0 >/dev/null 2>&1 || true
    FONT_SCALE_DIRTY=0
  fi
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release --lease "$LEASE_ID" >/dev/null 2>&1 || true
  fi
}
trap cleanup_gate_e EXIT INT TERM


cd "$REPO_ROOT"
echo "=== TASK-012D Tier-2: Static, Dead-Wire, Shaders, Rust, 8-Module JVM (>= 1,460), Lint, Release & AVD E2E ==="


bash "$REPO_ROOT/scripts/verify_task_012d_jvm_screenshots.sh"
python3 "$REPO_ROOT/scripts/audit_dead_wires.py"


# Protected-6 verification: 5 untouched files SHA-256 + git diff zero-diff, plus fail-closed gradle/libs.versions.toml test-only diff guard
python3 - "$REPO_ROOT" << 'EOF'
import hashlib, os, re, subprocess, sys


repo_root = sys.argv[1]
protected_5 = {
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
}
for rel, expected_sha in protected_5.items():
    actual_sha = hashlib.sha256(open(os.path.join(repo_root, rel), "rb").read()).hexdigest()
    assert actual_sha == expected_sha, f"Protected-6 SHA-256 mismatch on {rel}: {actual_sha} != {expected_sha}"


base_ref = "main" if subprocess.run(["git", "-C", repo_root, "rev-parse", "--verify", "main"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0 else "origin/main"
changed_p5 = subprocess.check_output(
    ["git", "-C", repo_root, "diff", "--name-only", base_ref, "--", *protected_5.keys()],
    text=True,
).strip()
assert not changed_p5, f"Protected-6 untouched files modified vs main: {changed_p5}"


toml_diff = subprocess.check_output(
    ["git", "-C", repo_root, "diff", "-U0", base_ref, "--", "gradle/libs.versions.toml"],
    text=True,
)
allowed_keys = {
    "roborazzi",
    "robolectric",
    "roborazzi-core",
    "roborazzi-compose",
    "roborazzi-junit-rule",
    "androidx-compose-ui-test-junit4",
    "androidx-compose-ui-test-manifest",
}
for ln in toml_diff.splitlines():
    if ln.startswith(("--- ", "+++ ", "@@ ", "diff --git ", "index ")):
        continue
    if ln.startswith("-"):
        raise AssertionError(f"gradle/libs.versions.toml must not delete or modify existing lines: {ln}")
    if ln.startswith("+"):
        body = ln[1:].strip()
        if not body or body.startswith("#"):
            continue
        m = re.match(r"^([A-Za-z0-9_-]+)\s*=\s*(.+)$", body)
        assert m and m.group(1) in allowed_keys, f"Unapproved gradle/libs.versions.toml addition: {body}"
        val = m.group(2).strip()
        approved_groups = {"io.github.takahirom.roborazzi", "org.robolectric", "androidx.compose.ui"}
        version_only_keys = {"roborazzi", "robolectric"}
        if "id =" in val or "id=" in val:
            assert re.search(r'\bid\s*=\s*"io\.github\.takahirom\.roborazzi"', val), f"Unapproved plugin in gradle/libs.versions.toml: {body}"
        elif val.startswith('"'):
            assert m.group(1) in version_only_keys and ":" not in val, f"Unapproved bare string coordinate in gradle/libs.versions.toml: {body}"
        else:
            gm = re.search(r'\bgroup\s*=\s*"([^"]+)"', val)
            mm = re.search(r'\bmodule\s*=\s*"([^":]+):', val)
            grp = gm.group(1) if gm else (mm.group(1) if mm else None)
            assert grp in approved_groups, f"Unapproved or missing library group in gradle/libs.versions.toml: {body}"
print("PASS: Protected-6 guard (5 untouched files SHA-256 + git diff zero-diff; libs.versions.toml test-only additions verified)")
EOF


python3 "$REPO_ROOT/scripts/verify_all_shaders_glslang.py" --require-glslang
cargo test --manifest-path engine-media/rust/Cargo.toml


./gradlew \
  :core-model:test :core-evaluator:test \
  :core-platform-api:testDebugUnitTest :engine-media:testDebugUnitTest \
  :engine-render:testDebugUnitTest :engine-ai:testDebugUnitTest \
  :ui-studio:testDebugUnitTest :app:testDebugUnitTest \
  :app:lintDebug -PkinetixAllowDebugSign=true :app:assembleRelease :app:bundleRelease --no-daemon


# Parse pure-JVM JUnit XMLs across all 8 modules (excluding TEST-*Roborazzi*.xml) and enforce >= 1,460 floor
python3 - "$REPO_ROOT" << 'EOF'
import fnmatch, glob, os, sys, xml.etree.ElementTree as ET


repo_root = sys.argv[1]
raw_xmls = (
    glob.glob(os.path.join(repo_root, "*", "build", "test-results", "test", "TEST-*.xml"))
    + glob.glob(os.path.join(repo_root, "*", "build", "test-results", "testDebugUnitTest", "TEST-*.xml"))
)
xml_files = sorted(p for p in set(raw_xmls) if not fnmatch.fnmatch(os.path.basename(p), "TEST-*Roborazzi*.xml"))
assert xml_files, "No pure-JVM JUnit XML files found under */build/test-results/{test,testDebugUnitTest}/TEST-*.xml"
total = failures = errors = skipped = 0
for path in xml_files:
    root = ET.parse(path).getroot()
    total += int(root.attrib.get("tests", 0))
    failures += int(root.attrib.get("failures", 0))
    errors += int(root.attrib.get("errors", 0))
    skipped += int(root.attrib.get("skipped", 0))
executed = total - skipped
assert failures == 0 and errors == 0, f"JUnit failures={failures}, errors={errors} across {len(xml_files)} XMLs"
assert executed >= 1460, f"Cumulative pure-JVM test floor violated: executed={executed} < 1460 (total={total}, skipped={skipped})"
print(f"PASS: Pure-JVM JUnit XML audit — {executed} executed JVM @Tests (>= 1,460), 0 failures/errors across {len(xml_files)} XMLs")
EOF


python3 "$REPO_ROOT/scripts/verify_release_aab.py"


if ! adb -s "$SERIAL" get-state >/dev/null 2>&1; then
  if [ "$ALLOW_SKIP_AVD" = "1" ]; then
    echo "SKIP_AVD: $SERIAL offline (ALLOW_SKIP_AVD=1 explicitly set)."
    exit 0
  fi
  echo "FAIL: $SERIAL offline. Start KVM AVD on build VM or pass ALLOW_SKIP_AVD=1 for non-AVD check." >&2
  exit 1
fi


./gradlew :app:installDebug --no-daemon


# 1. Verify all 3 themes + Portrait BSP FX pane + BackHandler LIFO return to Timeline
for theme in obsidian_pro graphite_mono cinema_tungsten; do
  adb -s "$SERIAL" shell am force-stop "$PKG"
  adb -s "$SERIAL" shell am start -n "$PKG/.MainActivity" --ez kinetix_bsp_reset true --es kinetix_debug_theme "$theme" --es kinetix_debug_lower_deck fx
  sleep 3
  pid="$(adb -s "$SERIAL" shell pidof -s "$PKG" | tr -d '\r')"
  test -n "$pid" || { echo "FAIL: $PKG not running for theme=$theme" >&2; exit 1; }
  adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
  xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
  grep -qE 'FX &amp; Color|Inspector &amp; FX' <<< "$xml" || { echo "FAIL: Portrait BSP FX pane missing ($theme)" >&2; exit 1; }
done


adb -s "$SERIAL" shell input keyevent KEYCODE_BACK
sleep 1
cur_pid="$(adb -s "$SERIAL" shell pidof -s "$PKG" | tr -d '\r')"
test "$cur_pid" = "$pid" || { echo "FAIL: BackHandler exited app instead of returning to Timeline" >&2; exit 1; }
top_resumed="$(adb -s "$SERIAL" shell dumpsys activity activities | grep -E 'topResumedActivity=|mResumedActivity=' || true)"
grep -q "$PKG/.MainActivity" <<< "$top_resumed" || { echo "FAIL: $PKG/.MainActivity is no longer top resumed activity after KEYCODE_BACK" >&2; exit 1; }
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
grep -q 'Timeline' <<< "$xml" || { echo "FAIL: Timeline pane did not return after KEYCODE_BACK" >&2; exit 1; }
! grep -qE 'FX &amp; Color|Inspector &amp; FX' <<< "$xml" || { echo "FAIL: Portrait BSP FX pane remained visible after KEYCODE_BACK" >&2; exit 1; }


# 2. Verify Portrait BSP Audio pane + BSP swap to CURVE_EDITOR
adb -s "$SERIAL" shell am force-stop "$PKG"
adb -s "$SERIAL" shell am start -n "$PKG/.MainActivity" --ez kinetix_bsp_reset true --es kinetix_debug_theme obsidian_pro --es kinetix_debug_lower_deck audio
sleep 3
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
grep -qE 'Audio Mixer|Master|Reset EQ' <<< "$xml" || { echo "FAIL: Portrait BSP Audio pane missing" >&2; exit 1; }


adb -s "$SERIAL" shell am start -n "$PKG/.MainActivity" --es kinetix_bsp_swap "pane-timeline:CURVE_EDITOR"
sleep 2
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
grep -qE 'Curve Editor|Curves' <<< "$xml" || { echo "FAIL: BSP swap to CURVE_EDITOR did not render" >&2; exit 1; }


# 2b. Verify Custom Saved Workspace Preset save -> persist -> cold-start reload -> apply -> delete
adb -s "$SERIAL" shell "am start -n $PKG/.MainActivity --es kinetix_bsp_preset_save 'Color Grading'"
sleep 2
adb -s "$SERIAL" shell "run-as $PKG sh -c 'ls files/layouts/bsp_custom_presets_*_portrait.json >/dev/null 2>&1'" || { echo "FAIL: custom workspace presets file not persisted" >&2; exit 1; }
# Cold-start app restart to verify real readCustomPresets(...) disk reload
adb -s "$SERIAL" shell am force-stop "$PKG"
adb -s "$SERIAL" shell am start -n "$PKG/.MainActivity" --ez kinetix_bsp_reset true
sleep 3
adb -s "$SERIAL" shell "am start -n $PKG/.MainActivity --es kinetix_bsp_preset_apply 'Color Grading'"
sleep 2
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
grep -qE 'Curve Editor|Curves' <<< "$xml" || { echo "FAIL: Custom preset apply after cold restart did not restore CURVE_EDITOR" >&2; exit 1; }
adb -s "$SERIAL" shell "am start -n $PKG/.MainActivity --es kinetix_bsp_preset_delete 'Color Grading'"
sleep 2
adb -s "$SERIAL" shell "run-as $PKG sh -c 'f=\$(ls files/layouts/bsp_custom_presets_*_portrait.json 2>/dev/null | head -n 1); test -n \"\$f\" && ! grep -q \"Color Grading\" \"\$f\"'" || { echo "FAIL: Custom preset file missing or preset was not deleted from disk" >&2; exit 1; }


# 3. Verify contextual_clip_bar under fontScale=1.3x
FONT_SCALE_DIRTY=1
adb -s "$SERIAL" shell settings put system font_scale 1.3
adb -s "$SERIAL" shell am force-stop "$PKG"
adb -s "$SERIAL" shell am start -n "$PKG/.MainActivity" \
  --ez kinetix_bsp_reset true \
  --es kinetix_debug_theme graphite_mono \
  --es kinetix_debug_lower_deck timeline \
  --ez kinetix_debug_select_first_clip true
sleep 3
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
grep -q 'contextual_clip_bar' <<< "$xml" || { echo "FAIL: contextual_clip_bar missing under fontScale=1.3x" >&2; exit 1; }


# 4. Verify Reduce Motion via OS animator_duration_scale=0
ANIM_SCALE_DIRTY=1
adb -s "$SERIAL" shell settings put global animator_duration_scale 0
adb -s "$SERIAL" shell am force-stop "$PKG"
adb -s "$SERIAL" shell am start -n "$PKG/.MainActivity" \
  --es kinetix_debug_theme graphite_mono \
  --ez kinetix_debug_open_settings true
sleep 3
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
grep -q 'Follow System (Active)' <<< "$xml" || { echo "FAIL: Follow System (Active) missing under animator_duration_scale=0" >&2; exit 1; }


# Restore OS settings BEFORE steady-state playback
adb -s "$SERIAL" shell settings put system font_scale 1.0; FONT_SCALE_DIRTY=0
adb -s "$SERIAL" shell settings put global animator_duration_scale 1; ANIM_SCALE_DIRTY=0


# 5. PID-scoped KinetixRecomp == 0 during deterministic steady-state playback
adb -s "$SERIAL" shell am force-stop "$PKG"
adb -s "$SERIAL" shell am start -n "$PKG/.MainActivity" \
  --ez kinetix_bsp_reset true \
  --es kinetix_debug_theme obsidian_pro \
  --ez kinetix_debug_autoplay true
sleep 3
pid="$(adb -s "$SERIAL" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: $PKG not running for steady-state playback check" >&2; exit 1; }
sleep 1
adb -s "$SERIAL" logcat -c
sleep 3
recomp_hits="$(adb -s "$SERIAL" logcat -d --pid="$pid" -s KinetixRecomp:D | grep -cE 'scope=' || true)"
test "$recomp_hits" -eq 0 || { echo "FAIL: KinetixRecomp emitted $recomp_hits steady-state events" >&2; exit 1; }


echo "PASS: TASK-012D Tier-2 AVD verification complete."
