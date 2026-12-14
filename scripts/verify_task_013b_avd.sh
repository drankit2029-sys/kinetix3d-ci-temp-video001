#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
SERIAL="${ADB_SERIAL:-emulator-5554}"
PKG="${APP_PKG:-com.kinetix3d.studio}"
ACTIVITY="$PKG/.MainActivity"
ALLOW_SKIP_AVD="${ALLOW_SKIP_AVD:-0}"
OUT_DIR="${OUT_DIR:-/tmp/kinetix_task013b_avd}"
LEASE_ID=""
LEASE_OUT=""


mkdir -p "$OUT_DIR"


# Optional VM emulator lease (real resmgr CLI: request/status/release/heartbeat).
# A failed/queued request must never skip the gate below: device availability is
# still enforced by the adb check (or an explicit ALLOW_SKIP_AVD=1).
AVD_NAME="${AVD_NAME:-}"
if [ -x "$HOME/bin/resmgr" ]; then
  if [ -n "$AVD_NAME" ]; then
    LEASE_OUT="$("$HOME/bin/resmgr" request --resource emulator --avd "$AVD_NAME" --task "TASK-013B Tier-2 AVD E2E" --ttl-min 180 2>/dev/null || true)"
  else
    LEASE_OUT="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-013B Tier-2 AVD E2E" --ttl-min 180 2>/dev/null || true)"
  fi
  LEASE_ID="$(printf '%s\n' "$LEASE_OUT" | sed -n 's/.*lease=\(lease-[0-9a-z]*\).*/\1/p' | head -n 1)"
fi


cleanup_avd() {
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true
  fi
}
trap cleanup_avd EXIT


dump_ui() {
  local dest="$1"
  adb -s "$SERIAL" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
  adb -s "$SERIAL" pull /sdcard/window_dump.xml "$dest" >/dev/null
}


find_center_by_attr() {
  local xml_file="$1" attr="$2" target="$3"
  python3 - "$xml_file" "$attr" "$target" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
attr, target = sys.argv[2], sys.argv[3]
for n in root.iter("node"):
    if n.attrib.get(attr) == target:
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            print(f"{(x1+x2)//2} {(y1+y2)//2}")
            sys.exit(0)
sys.exit(1)
EOF
}


cd "$REPO_ROOT"


# 1. Tier-1 + engine/shader/lint/release gates
bash "$REPO_ROOT/scripts/verify_task_013b_jvm_screenshots.sh"
python3 "$REPO_ROOT/scripts/verify_all_shaders_glslang.py" --require-glslang
python3 "$REPO_ROOT/scripts/audit_dead_wires.py"
./gradlew :app:assembleDebug :app:assembleRelease :ui-studio:lintDebug -PkinetixAllowDebugSign=true --no-daemon


if ! adb devices | awk -v s="$SERIAL" '$1==s && $2=="device" {ok=1} END{exit !ok}'; then
  if [ "$ALLOW_SKIP_AVD" = "1" ]; then
    echo "WARN: AVD $SERIAL offline and ALLOW_SKIP_AVD=1; skipping emulator UI phase."
    exit 0
  fi
  echo "FAIL: AVD $SERIAL not online." >&2
  exit 1
fi


# Query real display dimensions dynamically (never hardcode swipe offsets)
wm_wh="$(adb -s "$SERIAL" shell wm size | awk '/Override size:|Physical size:/ {sz=$NF} END{print sz}' | tr -d '\r')"
screen_w="${wm_wh%%x*}"
screen_h="${wm_wh##*x}"
test -n "$screen_w" && test -n "$screen_h" || { echo "FAIL: Could not read AVD wm size" >&2; exit 1; }
merge_end_y=$(( screen_h * 90 / 100 ))
split_x=$(( screen_w / 2 ))
split_y1=$(( screen_h * 30 / 100 ))
split_y2=$(( screen_h * 55 / 100 ))


adb -s "$SERIAL" install -r "$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
adb -s "$SERIAL" shell am force-stop "$PKG"
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" --ez kinetix_bsp_reset true
sleep 3


pid="$(adb -s "$SERIAL" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: App process not running on AVD" >&2; exit 1; }


# 2. Verify standardized Viewport header (2 "Switch pane" nodes in default 2-pane Portrait) + zero legacy header buttons
dump_ui "$OUT_DIR/default_portrait.xml"
adb -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/default_portrait.png"


python3 - "$OUT_DIR/default_portrait.xml" << 'EOF'
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
descs = [n.attrib.get("content-desc", "") for n in root.iter("node")]
switch_count = sum(1 for d in descs if d == "Switch pane")
assert switch_count >= 2, f"Expected >= 2 'Switch pane' headers (including Viewport), found {switch_count}"
assert "More actions" in descs, "Missing global 'More actions' overflow button"
for forbidden in ("Split horizontally", "Split vertically", "Maximize pane", "Join pane"):
    assert forbidden not in descs, f"Legacy header button still present: {forbidden}"
print(f"PASS: Default portrait dump verified ({switch_count} standardized pane headers, zero legacy split/merge buttons).")
EOF


# 3. Exercise smooth 1:1 sash drag (check KinetixBspLayout ratio update & KinetixRecomp == 0)
sash_xy="$(find_center_by_attr "$OUT_DIR/default_portrait.xml" "content-desc" "Resize split pane")"
sx="${sash_xy%% *}"
sy="${sash_xy##* }"
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell input swipe "$sx" "$sy" "$sx" $(( sy + screen_h * 7 / 100 )) 400
sleep 1
adb -s "$SERIAL" logcat -d --pid="$pid" > "$OUT_DIR/sash_drag_logcat.txt"


# 4. Re-dump uiautomator to read ACTUAL committed sash center (sx2, sy2) before Slide-to-Merge -> dynamic screen_h * 0.90
dump_ui "$OUT_DIR/post_drag_portrait.xml"
sash2_xy="$(find_center_by_attr "$OUT_DIR/post_drag_portrait.xml" "content-desc" "Resize split pane")"
sx2="${sash2_xy%% *}"
sy2="${sash2_xy##* }"


adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell input swipe "$sx2" "$sy2" "$sx2" "$merge_end_y" 450
sleep 1


# 5. Tap real pruned ⋮ ("More actions") -> "Split Pane" -> verify Darkened Split Mode -> drag to split -> 2 leaves
dump_ui "$OUT_DIR/post_merge_1pane.xml"
more_xy="$(find_center_by_attr "$OUT_DIR/post_merge_1pane.xml" "content-desc" "More actions")"
adb -s "$SERIAL" shell input tap ${more_xy%% *} ${more_xy##* }
sleep 1
dump_ui "$OUT_DIR/overflow_menu.xml"
split_menu_xy="$(find_center_by_attr "$OUT_DIR/overflow_menu.xml" "text" "Split Pane")"
adb -s "$SERIAL" shell input tap ${split_menu_xy%% *} ${split_menu_xy##* }
sleep 1
adb -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/split_mode_overlay.png"
adb -s "$SERIAL" shell input swipe "$split_x" "$split_y1" "$split_x" "$split_y2" 350
sleep 1
adb -s "$SERIAL" logcat -d --pid="$pid" > "$OUT_DIR/merge_and_split_logcat.txt"


# 6. Verify Inspector & FX -> 3D / GLSL sub-tab AND on-demand OmniTrackpad sheet
adb -s "$SERIAL" shell am start -n "$ACTIVITY" --es kinetix_debug_lower_deck "fx"
sleep 1
dump_ui "$OUT_DIR/inspector_fx.xml"
tab_3d_xy="$(find_center_by_attr "$OUT_DIR/inspector_fx.xml" "content-desc" "3D / GLSL")"
adb -s "$SERIAL" shell input tap ${tab_3d_xy%% *} ${tab_3d_xy##* }
sleep 1
dump_ui "$OUT_DIR/inspector_3d_glsl.xml"
adb -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/inspector_3d_glsl.png"


# Switch back to FX & Color and open on-demand Trackpad sheet
tab_fx_xy="$(find_center_by_attr "$OUT_DIR/inspector_3d_glsl.xml" "content-desc" "FX & Color")"
adb -s "$SERIAL" shell input tap ${tab_fx_xy%% *} ${tab_fx_xy##* }
sleep 1
dump_ui "$OUT_DIR/inspector_fx_tab0.xml"
tp_xy="$(find_center_by_attr "$OUT_DIR/inspector_fx_tab0.xml" "content-desc" "Open OmniTrackpad")"
adb -s "$SERIAL" shell input tap ${tp_xy%% *} ${tp_xy##* }
sleep 1
dump_ui "$OUT_DIR/trackpad_sheet.xml"
adb -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/trackpad_sheet.png"


python3 - "$OUT_DIR/sash_drag_logcat.txt" "$OUT_DIR/merge_and_split_logcat.txt" "$OUT_DIR/inspector_3d_glsl.xml" "$OUT_DIR/trackpad_sheet.xml" << 'EOF'
import re, sys, xml.etree.ElementTree as ET


sash_txt = open(sys.argv[1], encoding="utf-8", errors="replace").read()
ms_txt = open(sys.argv[2], encoding="utf-8", errors="replace").read()
assert "FATAL EXCEPTION" not in sash_txt + ms_txt, "Crash detected during AVD BSP gestures"
assert re.search(r"KinetixBspLayout.*event=ratio", sash_txt), "Missing event=ratio after smooth sash drag"
assert not re.search(r"KinetixRecomp.*scope=KinetixStudioApp", sash_txt), "KinetixStudioApp recomposed during sash drag"
assert re.search(r"KinetixBspLayout.*event=merge.*leaves=1", ms_txt), "Missing slide-to-merge event=merge leaves=1"
assert re.search(r"KinetixBspLayout.*event=split_mode active=true", ms_txt), "Missing Split Mode activation via pruned ⋮ -> Split Pane"
assert re.search(r"KinetixBspLayout.*event=split.*leaves=2", ms_txt), "Missing Split Mode drag confirmation leaves=2"


glsl_texts = {n.attrib.get("text", "") for n in ET.parse(sys.argv[3]).getroot().iter("node")}
for expected in ("3D Stage", "Particles", "GLSL"):
    assert expected in glsl_texts, f"Missing {expected!r} inside Inspector & FX -> 3D / GLSL sub-tab"


tp_texts = {n.attrib.get("text", "") for n in ET.parse(sys.argv[4]).getroot().iter("node")}
assert "OmniTrackpad" in tp_texts, "On-demand OmniTrackpad sheet title not visible after tapping Open OmniTrackpad"


print("PASS: AVD E2E smooth sash drag (KinetixRecomp == 0), slide-to-merge, real ⋮ -> Split Pane, Inspector 3D / GLSL, and on-demand Trackpad sheet verified.")
EOF
