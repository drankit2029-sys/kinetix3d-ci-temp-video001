#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
SERIAL="${ADB_SERIAL:-emulator-5554}"
PKG="${APP_PKG:-com.kinetix3d.studio}"
ACTIVITY="$PKG/.MainActivity"
LOCAL_FIXTURE="${LOCAL_FIXTURE:-}"
FIXTURE_MEDIA_DIR="/sdcard/Movies/KinetixTask013A"
FIXTURE_NAME="kinetix-test-013a.mp4"
FIXTURE_REMOTE="$FIXTURE_MEDIA_DIR/$FIXTURE_NAME"
FIXTURE_URI=""
TMP_FIXTURE="/tmp/kinetix-test-013a.mp4"
ALLOW_SKIP_AVD="${ALLOW_SKIP_AVD:-0}"
FONT_SCALE_DIRTY=0
LEASE_ID=""


if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource avd --need exclusive --ttl 1800 2>/dev/null || true)"
fi


cleanup_avd() {
  rm -f "$TMP_FIXTURE" /tmp/task013a_before_gizmo.png /tmp/task013a_after_gizmo.png /tmp/task013a_after_undo.png >/dev/null 2>&1 || true
  if [ -n "${FIXTURE_URI:-}" ]; then
    adb -s "$SERIAL" shell "content delete --uri '$FIXTURE_URI'" >/dev/null 2>&1 || true
  fi
  adb -s "$SERIAL" shell rm -rf "$FIXTURE_MEDIA_DIR" "/sdcard/Android/data/$PKG/files/kinetix-test."* >/dev/null 2>&1 || true
  if [ "${FONT_SCALE_DIRTY:-0}" -eq 1 ]; then
    adb -s "$SERIAL" shell settings put system font_scale 1.0 >/dev/null 2>&1 || true
    FONT_SCALE_DIRTY=0
  fi
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release --lease "$LEASE_ID" >/dev/null 2>&1 || true
  fi
}
trap cleanup_avd EXIT INT TERM


cd "$REPO_ROOT"
echo "=== TASK-013A Tier-2: Tier-1 + Dead-Wire + Shaders + Rust + Lint + Release + AVD Timeline & Viewport E2E ==="


bash "$REPO_ROOT/scripts/verify_task_013a_jvm_screenshots.sh"
python3 "$REPO_ROOT/scripts/audit_dead_wires.py" --check-git-base main
python3 "$REPO_ROOT/scripts/verify_all_shaders_glslang.py" --require-glslang
cargo test --manifest-path engine-media/rust/Cargo.toml
./gradlew :app:lintDebug -PkinetixAllowDebugSign=true :app:assembleRelease :app:bundleRelease --no-daemon
python3 "$REPO_ROOT/scripts/verify_release_aab.py"


if ! adb -s "$SERIAL" get-state >/dev/null 2>&1; then
  if [ "$ALLOW_SKIP_AVD" = "1" ]; then
    echo "SKIP_AVD: $SERIAL offline (ALLOW_SKIP_AVD=1 explicitly set)."
    exit 0
  fi
  echo "FAIL: $SERIAL offline. Start KVM AVD on build VM or pass ALLOW_SKIP_AVD=1." >&2
  exit 1
fi


./gradlew :app:installDebug --no-daemon


# Test isolation: a cold launch restores the previous project snapshot plus the
# persisted source_path, so each step opens several concurrent MediaCodecSources.
# On the swiftshader AVD only one decoder instance makes progress: the extra ones
# never latch (KinetixRenderStats latched=false forever) and the autoplay latch
# confirmation times out. Wipe app data before every step so each launch starts
# from exactly one source. Assertions are unchanged.
reset_avd_state() {
  adb -s "$SERIAL" shell am force-stop "$PKG" >/dev/null 2>&1 || true
  adb -s "$SERIAL" shell pm clear "$PKG" >/dev/null 2>&1 || true
}


# Stage deterministic 20s test MP4 via proven MediaStore import path (zero reliance on autoload-park)
adb -s "$SERIAL" shell mkdir -p "$FIXTURE_MEDIA_DIR"
adb -s "$SERIAL" shell rm -f "$FIXTURE_REMOTE" >/dev/null 2>&1 || true
for stale_id in $(adb -s "$SERIAL" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' | grep "$FIXTURE_NAME" | sed -n 's/.*_id=\([0-9][0-9]*\).*/\1/p' || true); do
  adb -s "$SERIAL" shell "content delete --uri 'content://media/external/video/media/$stale_id'" >/dev/null 2>&1 || true
done
if [ -n "$LOCAL_FIXTURE" ] && [ -f "$LOCAL_FIXTURE" ]; then
  adb -s "$SERIAL" push "$LOCAL_FIXTURE" "$FIXTURE_REMOTE" >/dev/null
elif command -v ffmpeg >/dev/null 2>&1; then
  ffmpeg -y -f lavfi -i testsrc=duration=20:size=640x360:rate=30 -c:v libx264 -pix_fmt yuv420p -movflags +faststart "$TMP_FIXTURE" >/dev/null 2>&1
  adb -s "$SERIAL" push "$TMP_FIXTURE" "$FIXTURE_REMOTE" >/dev/null
else
  echo "FAIL: Neither LOCAL_FIXTURE nor ffmpeg is available to stage $FIXTURE_REMOTE" >&2
  exit 1
fi
if ! adb -s "$SERIAL" shell content call --uri content://media/external/file --method scan_file --arg "$FIXTURE_REMOTE" >/dev/null 2>&1; then
  adb -s "$SERIAL" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$FIXTURE_REMOTE" >/dev/null 2>&1 || true
fi
resolve_avd_uri() {
  local name="$1"
  for _ in $(seq 1 15); do
    local query found
    query="$(adb -s "$SERIAL" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' || true)"
    found="$(python3 - "$name" "$query" << 'PY'
import re, sys
name, text = sys.argv[1], sys.argv[2]
for line in text.splitlines():
    if name in line:
        m = re.search(r"_id=(\d+)", line)
        if m:
            print("content://media/external/video/media/" + m.group(1))
            sys.exit(0)
sys.exit(1)
PY
    )" && { printf '%s\n' "$found"; return 0; }
    sleep 1
  done
  return 1
}
FIXTURE_URI="$(resolve_avd_uri "$FIXTURE_NAME")" || { echo "FAIL: MediaStore URI for $FIXTURE_NAME not resolved on AVD" >&2; exit 1; }
echo "FIXTURE_READY uri=$FIXTURE_URI"


# 1. Portrait timeline: selected clip uses StudioContextualClipBar (no duplicate inline bar), tap-empty deselects
reset_avd_state
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$FIXTURE_URI" -t "video/mp4" \
  --es kinetix_import_uri "$FIXTURE_URI" \
  --ez kinetix_bsp_reset true \
  --es kinetix_debug_theme obsidian_pro \
  --es kinetix_debug_lower_deck timeline \
  --ez kinetix_debug_select_first_clip true
sleep 3
pid="$(adb -s "$SERIAL" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: $PKG not running on AVD" >&2; exit 1; }
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
grep -q 'contextual_clip_bar' <<< "$xml" || { echo "FAIL: contextual_clip_bar missing on portrait clip selection" >&2; exit 1; }
read -r W H < <(adb -s "$SERIAL" shell wm size | awk '/Physical size:/ {split($3,a,"x"); print a[1], a[2]; exit}')
read -r EMPTY_X EMPTY_Y < <(python3 - "$xml" << 'PYEOF'
import re, sys, xml.etree.ElementTree as ET


root = ET.fromstring(sys.argv[1])
bounds_re = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")


def parse_bounds(node):
    m = bounds_re.match(node.attrib.get("bounds", ""))
    return tuple(map(int, m.groups())) if m else None


tracks_node = None
for n in root.iter("node"):
    rid = n.attrib.get("resource-id", "")
    cdesc = n.attrib.get("content-desc", "")
    if rid.endswith("timeline_tracks_row") or cdesc == "timeline_tracks_row":
        tracks_node = n
        break


assert tracks_node is not None, "timeline_tracks_row not found in window_dump.xml"
tb = parse_bounds(tracks_node)
assert tb is not None, "Invalid bounds on timeline_tracks_row"
t_left, t_top, t_right, t_bottom = tb
# Guaranteed empty dead-space below the 3 portrait tracks inside timeline_tracks_row's outer tracks Box
# Use 3/4 horizontal position to stay clear of Android's right system edge-gesture inset
tap_x = t_left + ((t_right - t_left) * 3) // 4
tap_y = t_bottom - 12
assert t_left <= tap_x <= t_right and t_top <= tap_y <= t_bottom, f"Computed tap ({tap_x},{tap_y}) outside timeline_tracks_row {tb}"


print(f"{tap_x} {tap_y}")
PYEOF
)
adb -s "$SERIAL" shell input tap "$EMPTY_X" "$EMPTY_Y"
sleep 1
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
post_xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
! grep -q 'contextual_clip_bar' <<< "$post_xml" || { echo "FAIL: contextual_clip_bar still visible after tap-empty-timeline deselect" >&2; exit 1; }
step1_log="$(adb -s "$SERIAL" logcat -d --pid="$pid")"
grep -qE 'event=clip_select.*selectedClipId=null' <<< "$step1_log" || { echo "FAIL: Tap-empty-timeline deselect telemetry missing" >&2; exit 1; }


# 2. Verify viewport gizmo drag causes visual displacement, positive posX transform_commit, and Undo restores baseline
reset_avd_state
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$FIXTURE_URI" -t "video/mp4" \
  --es kinetix_import_uri "$FIXTURE_URI" \
  --ez kinetix_bsp_reset true \
  --es kinetix_debug_theme obsidian_pro \
  --es kinetix_debug_lower_deck timeline \
  --ez kinetix_debug_select_first_clip true
sleep 2
pid="$(adb -s "$SERIAL" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: $PKG not running on AVD for gizmo drag" >&2; exit 1; }
GIZMO_LATCH_OK=0
for _ in $(seq 1 20); do
  if adb -s "$SERIAL" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*latched=true'; then
    GIZMO_LATCH_OK=1
    break
  fi
  sleep 1
done
test "$GIZMO_LATCH_OK" -eq 1 || { echo "FAIL: Timed out waiting for paused frame latch before AVD gizmo drag" >&2; exit 1; }
BEFORE_GIZMO_PNG="/tmp/task013a_before_gizmo.png"
AFTER_GIZMO_PNG="/tmp/task013a_after_gizmo.png"
AFTER_UNDO_PNG="/tmp/task013a_after_undo.png"
adb -s "$SERIAL" exec-out screencap -p > "$BEFORE_GIZMO_PNG"
# Derive the gizmo BODY drag coordinates from the dumped composition rect instead of
# raw screen fractions: the gizmo anchor reticle sits at the clip center and the
# rotate-stem knob at top-center, both of which capture a naive center/quarter-screen
# swipe (ANCHOR drag compensates posX back to ~0; ROTATE_STEM leaves posX at 0).
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
gizmo_xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
read -r GX1 GY1 GX2 GY2 < <(python3 - "$gizmo_xml" << 'PYEOF'
import re, sys, xml.etree.ElementTree as ET


root = ET.fromstring(sys.argv[1])
bounds_re = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
rect = None
for n in root.iter("node"):
    if n.attrib.get("content-desc", "") == "preview_viewport_rect":
        m = bounds_re.match(n.attrib.get("bounds", ""))
        assert m is not None, f"Invalid bounds on preview_viewport_rect: {n.attrib.get('bounds')}"
        rect = tuple(map(int, m.groups()))
        break
assert rect is not None, "preview_viewport_rect not found in window_dump.xml"
left, top, right, bottom = rect
w, h = right - left, bottom - top
assert w > 0 and h > 0, f"Invalid preview_viewport_rect: {rect}"
# Upper-left quadrant start: clear of the center ANCHOR reticle, the four corner
# handles and the top-center ROTATE_STEM knob (all hit-tested before BODY), and
# above the bottom FloatingViewportHud whose Play button consumes touches.
sx = left + (w * 30) // 100
sy = top + (h * 55) // 100
# Rightward drag over 18% of composition width -> committed posX ~= 0.18 > 0.
ex = sx + (w * 18) // 100
print(f"{sx} {sy} {ex} {sy}")
PYEOF
)
echo "GIZMO_SWIPE from=($GX1,$GY1) to=($GX2,$GY2)"
adb -s "$SERIAL" shell input swipe "$GX1" "$GY1" "$GX2" "$GY2" 600
sleep 1
adb -s "$SERIAL" exec-out screencap -p > "$AFTER_GIZMO_PNG"
gizmo_log="$(adb -s "$SERIAL" logcat -d --pid="$pid")"
if grep -q 'FATAL EXCEPTION' <<< "$gizmo_log"; then
  echo "FAIL: Crash during viewport gizmo drag on AVD" >&2
  exit 1
fi
grep -qE 'KinetixWorkflow.*event=transform_commit' <<< "$gizmo_log" || { echo "FAIL: Missing KinetixWorkflow event=transform_commit on AVD" >&2; exit 1; }


# Trigger Undo via the top-bar Undo button (StudioViewportContainer.kt:1214 contentDescription="Undo")
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
undo_xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
read -r UNDO_X UNDO_Y < <(python3 - "$undo_xml" << 'PYEOF'
import re, sys, xml.etree.ElementTree as ET


root = ET.fromstring(sys.argv[1])
bounds_re = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
undo_node = None
for n in root.iter("node"):
    if n.attrib.get("content-desc", "") == "Undo" and n.attrib.get("enabled", "false") == "true":
        undo_node = n
        break
assert undo_node is not None, "Enabled Undo button (content-desc='Undo') not found in window_dump.xml"
m = bounds_re.match(undo_node.attrib.get("bounds", ""))
assert m is not None, f"Invalid bounds on Undo button: {undo_node.attrib.get('bounds')}"
l, t, r, b = map(int, m.groups())
print(f"{(l + r) // 2} {(t + b) // 2}")
PYEOF
)
adb -s "$SERIAL" shell input tap "$UNDO_X" "$UNDO_Y"
sleep 1
adb -s "$SERIAL" exec-out screencap -p > "$AFTER_UNDO_PNG"
undo_log="$(adb -s "$SERIAL" logcat -d --pid="$pid")"
grep -qE 'KinetixWorkflow.*event=undo' <<< "$undo_log" || { echo "FAIL: Missing KinetixWorkflow event=undo after tapping Undo on AVD" >&2; exit 1; }


python3 - "$REPO_ROOT" "$BEFORE_GIZMO_PNG" "$AFTER_GIZMO_PNG" "$AFTER_UNDO_PNG" "$gizmo_log" << 'PYEOF'
import os, re, sys


repo_root, before_png, after_png, undo_png, gizmo_log = sys.argv[1:6]
sys.path.insert(0, os.path.join(repo_root, "scripts"))
from check_ui_screenshots import decode_png_stdlib


m = re.search(r"KinetixWorkflow.*event=transform_commit.*posX=([-+]?[0-9]+(?:\.[0-9]+)?)", gizmo_log)
assert m is not None, "Missing numeric posX in event=transform_commit logcat"
pos_x = float(m.group(1))
assert pos_x > 0.0, f"Expected positive posX after rightward gizmo swipe, got posX={pos_x}"


bw, bh, brgb = decode_png_stdlib(before_png)
aw, ah, argb = decode_png_stdlib(after_png)
uw, uh, urgb = decode_png_stdlib(undo_png)
assert (bw, bh) == (aw, ah) == (uw, uh), f"Screenshot size mismatch: {(bw, bh)} vs {(aw, ah)} vs {(uw, uh)}"


x0, x1 = int(bw * 0.05), int(bw * 0.95)
y0, y1 = int(bh * 0.12), int(bh * 0.45)


def mean_abs_diff(rgb1, rgb2):
    total = 0
    count = 0
    for y in range(y0, y1, 2):
        row = y * bw * 3
        for x in range(x0, x1, 2):
            idx = row + x * 3
            total += abs(rgb1[idx] - rgb2[idx]) + abs(rgb1[idx + 1] - rgb2[idx + 1]) + abs(rgb1[idx + 2] - rgb2[idx + 2])
            count += 3
    return total / max(1, count)


before_after_diff = mean_abs_diff(brgb, argb)
after_undo_diff = mean_abs_diff(argb, urgb)
before_undo_diff = mean_abs_diff(brgb, urgb)
assert before_after_diff >= 1.0, f"Viewport region did not visually change after gizmo swipe (mean_abs_diff={before_after_diff:.3f} < 1.0)"
assert after_undo_diff >= 1.0 and before_undo_diff < before_after_diff, (
    f"Undo did not visually restore baseline viewport (before_after={before_after_diff:.3f}, after_undo={after_undo_diff:.3f}, before_undo={before_undo_diff:.3f})"
)
print(f"PASS: AVD gizmo visual & Undo proof — posX={pos_x:.4f}, before_after={before_after_diff:.2f}, after_undo={after_undo_diff:.2f}, before_undo={before_undo_diff:.2f}")
PYEOF


# 3. Verify fontScale=1.3x timeline & viewport legibility
FONT_SCALE_DIRTY=1
adb -s "$SERIAL" shell settings put system font_scale 1.3
reset_avd_state
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$FIXTURE_URI" -t "video/mp4" \
  --es kinetix_import_uri "$FIXTURE_URI" \
  --ez kinetix_bsp_reset true \
  --es kinetix_debug_theme graphite_mono \
  --es kinetix_debug_lower_deck timeline \
  --ez kinetix_debug_select_first_clip true
sleep 3
adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
xml="$(adb -s "$SERIAL" shell cat /sdcard/window_dump.xml)"
grep -q 'contextual_clip_bar' <<< "$xml" || { echo "FAIL: contextual_clip_bar missing under fontScale=1.3x" >&2; exit 1; }
adb -s "$SERIAL" shell settings put system font_scale 1.0
FONT_SCALE_DIRTY=0


# 4. Steady-state playback: wait for playback/latch confirmation, then verify KinetixRecomp == 0 over 3s window
reset_avd_state
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$FIXTURE_URI" -t "video/mp4" \
  --es kinetix_import_uri "$FIXTURE_URI" \
  --ez kinetix_bsp_reset true \
  --es kinetix_debug_theme obsidian_pro \
  --ez kinetix_autoplay true \
  --ez kinetix_debug_autoplay true
sleep 2
pid="$(adb -s "$SERIAL" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: $PKG not running for steady-state playback" >&2; exit 1; }
AVD_LATCHED_OK=0
# 60 iterations: during autoplay on a swiftshader/software-decoder AVD the first
# frame latch only lands when playback pauses at clip EOF (~20s fixture) because
# late frames are dropped as stale while the clock outruns the decoder. 20 polls
# (~1s sleep + adb overhead each) raced that EOF latch and timed out on loaded VMs.
for _ in $(seq 1 60); do
  if adb -s "$SERIAL" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*latched=true'; then
    AVD_LATCHED_OK=1
    break
  fi
  sleep 1
done
test "$AVD_LATCHED_OK" -eq 1 || { echo "FAIL: Timed out waiting for playback/latch confirmation (latched=true) on AVD" >&2; exit 1; }
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" --el kinetix_seek_us 0 --ez kinetix_autoplay true --ez kinetix_debug_autoplay true >/dev/null
sleep 1
adb -s "$SERIAL" logcat -c
sleep 3
recomp_hits="$(adb -s "$SERIAL" logcat -d --pid="$pid" -s KinetixRecomp:D | grep -cE 'scope=' || true)"
test "$recomp_hits" -eq 0 || { echo "FAIL: KinetixRecomp emitted $recomp_hits steady-state events" >&2; exit 1; }


echo "PASS: TASK-013A Tier-2 AVD verification complete."
