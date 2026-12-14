#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
SERIAL="${ADB_SERIAL:-emulator-5554}"
PKG="${APP_PKG:-com.kinetix3d.studio}"
ACTIVITY="$PKG/.MainActivity"
ALLOW_SKIP_AVD="${ALLOW_SKIP_AVD:-0}"
OUT_DIR="${OUT_DIR:-/tmp/kinetix_task013d_avd}"
LEASE_ID=""


mkdir -p "$OUT_DIR"


if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-013D Tier-2 AVD E2E" 2>/dev/null || true)"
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
    if n.attrib.get(attr) == target and n.attrib.get("visible-to-user", "true") == "true":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if x2 - x1 >= 24 and y2 - y1 >= 24:
                print(f"{(x1+x2)//2} {(y1+y2)//2}")
                sys.exit(0)
sys.exit(1)
EOF
}


find_bounds_by_rid_exact() {
  local xml_file="$1" target_rid="$2"
  python3 - "$xml_file" "$target_rid" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
target = sys.argv[2]
for n in root.iter("node"):
    if n.attrib.get("resource-id", "") == target and n.attrib.get("visible-to-user", "true") == "true":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if x2 - x1 >= 24 and y2 - y1 >= 24:
                print(f"{x1} {y1} {x2} {y2}")
                sys.exit(0)
sys.exit(1)
EOF
}


find_bounds_by_rid_prefix() {
  local xml_file="$1" prefix="$2"
  python3 - "$xml_file" "$prefix" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
prefix = sys.argv[2]
for n in root.iter("node"):
    rid = n.attrib.get("resource-id", "")
    if rid.startswith(prefix) and n.attrib.get("visible-to-user", "true") == "true":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if x2 - x1 >= 24 and y2 - y1 >= 24:
                print(f"{x1} {y1} {x2} {y2}")
                sys.exit(0)
sys.exit(1)
EOF
}


# Decide whether a track header is fully inside the scrollable tracks row viewport.
# Prints "visible", "norow", or "swipe <x> <y_from> <y_to>" for a vertical scroll.
# A header absent from the hierarchy is normally an off-screen LazyColumn item, so it
# plans a scroll too instead of giving up.
header_visibility_plan() {
  local xml_file="$1" row_id="$2" header_id="$3"
  python3 - "$xml_file" "$row_id" "$header_id" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
row = hdr = None
def bounds(n):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
    return tuple(map(int, m.groups())) if m else None
for n in root.iter("node"):
    rid = n.attrib.get("resource-id")
    if rid == sys.argv[2]:
        row = bounds(n)
    elif rid == sys.argv[3]:
        hdr = bounds(n)
if row is None:
    print("norow")
    sys.exit(0)
if hdr is not None and hdr[1] >= row[1] and hdr[3] <= row[3]:
    print("visible")
    sys.exit(0)
# Non-interactive x: the row's left gutter, clear of clip lanes and header menus.
sx = row[0] + 40
sy_from = row[1] + (row[3] - row[1]) * 80 // 100
sy_to = row[1] + (row[3] - row[1]) * 45 // 100
print(f"swipe {sx} {sy_from} {sy_to}")
EOF
}


ensure_header_fully_visible() {
  local xml_file="$1" row_id="$2" header_id="$3"
  local attempt plan
  for attempt in 0 1 2 3 4 5 6; do
    plan="$(header_visibility_plan "$xml_file" "$row_id" "$header_id")"
    case "$plan" in
      visible) return 0 ;;
      swipe\ *)
        [ "$attempt" -eq 6 ] && return 1
        read -r _ sx sy_from sy_to <<< "$plan"
        adb -s "$SERIAL" shell input swipe "$sx" "$sy_from" "$sx" "$sy_to" 250
        sleep 0.5
        dump_ui "$xml_file"
        ;;
      *) return 1 ;;
    esac
  done
  return 1
}


read_text_by_rid() {
  local xml_file="$1" target_rid="$2"
  python3 - "$xml_file" "$target_rid" << 'EOF'
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
for n in root.iter("node"):
    if n.attrib.get("resource-id") == sys.argv[2]:
        txt = (n.attrib.get("text") or n.attrib.get("content-desc") or "").strip()
        if txt:
            print(txt)
            sys.exit(0)
sys.exit(1)
EOF
}


# Container rows (e.g. color_wheel_readout_*) carry no text themselves: join descendant text.
read_text_tree_by_rid() {
  local xml_file="$1" target_rid="$2"
  python3 - "$xml_file" "$target_rid" << 'EOF'
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
for n in root.iter("node"):
    if n.attrib.get("resource-id") == sys.argv[2]:
        parts = [
            (c.attrib.get("text") or c.attrib.get("content-desc") or "").strip()
            for c in n.iter("node")
        ]
        txt = " ".join(p for p in parts if p)
        if txt:
            print(txt)
            sys.exit(0)
sys.exit(1)
EOF
}


assert_rid_present() {
  local xml_file="$1" target_rid="$2"
  python3 - "$xml_file" "$target_rid" << 'EOF'
import sys, xml.etree.ElementTree as ET
rids = {
    n.attrib.get("resource-id", "")
    for n in ET.parse(sys.argv[1]).getroot().iter("node")
    if n.attrib.get("visible-to-user", "true") == "true"
}
assert sys.argv[2] in rids, f"Expected resource-id '{sys.argv[2]}' not visible in {sys.argv[1]}"
EOF
}


assert_attr_present() {
  local xml_file="$1" attr="$2" target_val="$3"
  python3 - "$xml_file" "$attr" "$target_val" << 'EOF'
import sys, xml.etree.ElementTree as ET
attr, target = sys.argv[2], sys.argv[3]
vals = {
    n.attrib.get(attr, "")
    for n in ET.parse(sys.argv[1]).getroot().iter("node")
    if n.attrib.get("visible-to-user", "true") == "true"
}
assert target in vals, f"Expected {attr}='{target}' not visible in {sys.argv[1]}"
EOF
}


assert_rid_absent() {
  local xml_file="$1" target_rid="$2"
  python3 - "$xml_file" "$target_rid" << 'EOF'
import sys, xml.etree.ElementTree as ET
rids = {
    n.attrib.get("resource-id", "")
    for n in ET.parse(sys.argv[1]).getroot().iter("node")
    if n.attrib.get("visible-to-user", "true") == "true"
}
assert sys.argv[2] not in rids, f"Expected resource-id '{sys.argv[2]}' to be dismissed in {sys.argv[1]}"
EOF
}


tap_pill_in_strip() {
  local xml_file="$1" pill_label="$2" scroll_dir="${3:-left}"
  local pxy="" strip_bounds="" x1 y1 x2 y2 y_mid
  pxy="$(find_center_by_attr "$xml_file" "text" "$pill_label" || true)"
  if [ -z "$pxy" ]; then
    strip_bounds="$(find_bounds_by_rid_exact "$xml_file" "inspector_pill_strip")"
    read -r x1 y1 x2 y2 <<< "$strip_bounds"
    y_mid=$(( (y1 + y2) / 2 ))
    if [ "$scroll_dir" = "right" ]; then
      adb -s "$SERIAL" shell input swipe "$(( x1 + (x2 - x1) / 5 ))" "$y_mid" "$(( x1 + (x2 - x1) * 4 / 5 ))" "$y_mid" 250
    else
      adb -s "$SERIAL" shell input swipe "$(( x1 + (x2 - x1) * 4 / 5 ))" "$y_mid" "$(( x1 + (x2 - x1) / 5 ))" "$y_mid" 250
    fi
    sleep 1
    dump_ui "$xml_file"
    pxy="$(find_center_by_attr "$xml_file" "text" "$pill_label")"
  fi
  test -n "$pxy" || { echo "FAIL: Half-Sheet pill '$pill_label' missing after scrolling inspector_pill_strip" >&2; exit 1; }
  adb -s "$SERIAL" shell input tap "${pxy%% *}" "${pxy##* }"
  sleep 1
}


cd "$REPO_ROOT"


# 1. Tier-1 + shader/dead-wire/lint/release gates
bash "$REPO_ROOT/scripts/verify_task_013d_jvm_screenshots.sh"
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


adb -s "$SERIAL" install -r "$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
adb -s "$SERIAL" shell am force-stop "$PKG"
adb -s "$SERIAL" shell pm clear "$PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" --ez kinetix_bsp_reset true --ez kinetix_debug_select_first_clip true
sleep 3


pid="$(adb -s "$SERIAL" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: App process not running on AVD" >&2; exit 1; }


dump_ui "$OUT_DIR/selected.xml"


# Flow 1: Shared Viewport Frame Scrubber (exact resource-id match, timecode delta + KinetixRecomp == 0)
tc_before="$(read_text_by_rid "$OUT_DIR/selected.xml" "viewport_frame_scrubber_timecode")"
test -n "$tc_before" || { echo "FAIL: viewport_frame_scrubber_timecode missing before scrub" >&2; exit 1; }
scrub_bounds="$(find_bounds_by_rid_exact "$OUT_DIR/selected.xml" "viewport_frame_scrubber")"
read -r sx1 sy1 sx2 sy2 <<< "$scrub_bounds"
sx_start=$(( sx1 + (sx2 - sx1) / 5 ))
sx_end=$(( sx1 + (sx2 - sx1) * 4 / 5 ))
sy_mid=$(( (sy1 + sy2) / 2 ))
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell input swipe "$sx_start" "$sy_mid" "$sx_end" "$sy_mid" 300
sleep 1
dump_ui "$OUT_DIR/after_scrub.xml"
tc_after="$(read_text_by_rid "$OUT_DIR/after_scrub.xml" "viewport_frame_scrubber_timecode")"
test -n "$tc_after" && [ "$tc_before" != "$tc_after" ] || {
  echo "FAIL: Scrubber timecode did not advance ('$tc_before' -> '${tc_after:-empty}')" >&2; exit 1
}
adb -s "$SERIAL" logcat -d --pid="$pid" > "$OUT_DIR/scrubber_logcat.txt"
python3 - "$OUT_DIR/scrubber_logcat.txt" << 'EOF'
import re, sys
txt = open(sys.argv[1], encoding="utf-8", errors="replace").read()
assert "FATAL EXCEPTION" not in txt, "Crash during ViewportFrameScrubber scrub"
assert not re.search(r"KinetixRecomp.*scope=(KinetixStudioApp|StudioViewportContainer)", txt), \
    "KinetixRecomp non-zero during ViewportFrameScrubber scrub"
print("PASS [Flow 1]: ViewportFrameScrubber advanced timecode with KinetixRecomp == 0.")
EOF


# Flow 2: Non-Modal Contextual Inspector Half-Sheet + all 4 pills (with horizontal pill strip scroll on 360dp)
fx_xy="$(find_center_by_attr "$OUT_DIR/after_scrub.xml" "text" "FX")"
test -n "$fx_xy" || { echo "FAIL: FX chip missing in contextual bar" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${fx_xy%% *}" "${fx_xy##* }"
sleep 1
dump_ui "$OUT_DIR/half_sheet.xml"
assert_rid_present "$OUT_DIR/half_sheet.xml" "inspector_half_sheet"
assert_rid_present "$OUT_DIR/half_sheet.xml" "inspector_half_sheet_close"
assert_rid_present "$OUT_DIR/half_sheet.xml" "preview_viewport_rect"


declare -A PILL_CONTENT_RIDS=(
  ["FX Stack"]="inspector_pill_fx_stack_content"
  ["Transform"]="inspector_pill_transform_content"
  ["Color / Mask"]="inspector_pill_color_mask_content"
  ["3D / GLSL"]="inspector_pill_3d_glsl_content"
)
cur_xml="$OUT_DIR/half_sheet.xml"
for pill in "FX Stack" "Transform" "Color / Mask" "3D / GLSL"; do
  tap_pill_in_strip "$cur_xml" "$pill" "left"
  pill_xml="$OUT_DIR/pill_${pill//[^a-zA-Z0-9]/_}.xml"
  dump_ui "$pill_xml"
  assert_rid_present "$pill_xml" "${PILL_CONTENT_RIDS[$pill]}"
  cur_xml="$pill_xml"
done
echo "PASS [Flow 2]: Non-modal Half-Sheet verified across all 4 pills with unique content testTags."


# Flow 3: Pin toggle asserts pinned state in InspectorFxRootPanel then Unpin restores TIMELINE + re-opens Half-Sheet
pin_xy="$(find_center_by_attr "$cur_xml" "resource-id" "inspector_pin_button")"
test -n "$pin_xy" || { echo "FAIL: inspector_pin_button missing" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${pin_xy%% *}" "${pin_xy##* }"
sleep 1
dump_ui "$OUT_DIR/pinned.xml"
python3 - "$OUT_DIR/pinned.xml" << 'EOF'
import sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).getroot().iter("node"):
    if n.attrib.get("resource-id") == "inspector_pin_button":
        cd = n.attrib.get("content-desc", "")
        sel = n.attrib.get("selected", "false")
        assert cd == "Unpin Inspector" or sel == "true", f"Pin toggle did not enter pinned state (desc={cd!r}, selected={sel!r})"
        print("PASS [Flow 3]: Inspector Pin toggle entered pinned state.")
        sys.exit(0)
raise AssertionError("inspector_pin_button missing after pin tap")
EOF
unpin_xy="$(find_center_by_attr "$OUT_DIR/pinned.xml" "resource-id" "inspector_pin_button")"
adb -s "$SERIAL" shell input tap "${unpin_xy%% *}" "${unpin_xy##* }"
sleep 1


# Flow 4: + Add FX Browser Sheet -> category -> insert -> assert exact fx_stack_card_ count delta == +1
dump_ui "$OUT_DIR/unpinned.xml"
assert_rid_present "$OUT_DIR/unpinned.xml" "inspector_half_sheet"
tap_pill_in_strip "$OUT_DIR/unpinned.xml" "FX Stack" "right"
dump_ui "$OUT_DIR/half_sheet_fx.xml"
before_cards="$(python3 - "$OUT_DIR/half_sheet_fx.xml" << 'EOF'
import sys, xml.etree.ElementTree as ET
cards = {
    n.attrib.get("resource-id", "")
    for n in ET.parse(sys.argv[1]).getroot().iter("node")
    if n.attrib.get("resource-id", "").startswith("fx_stack_card_")
}
print(len(cards))
EOF
)"
add_fx_xy=""
for _ in 1 2 3; do
  add_fx_xy="$(find_center_by_attr "$OUT_DIR/half_sheet_fx.xml" "content-desc" "+ Add Effect" || true)"
  [ -n "$add_fx_xy" ] && break
  sheet_bounds="$(find_bounds_by_rid_exact "$OUT_DIR/half_sheet_fx.xml" "inspector_half_sheet")"
  read -r hx1 hy1 hx2 hy2 <<< "$sheet_bounds"
  adb -s "$SERIAL" shell input swipe "$(( (hx1 + hx2) / 2 ))" "$(( hy1 + (hy2 - hy1) * 4 / 5 ))" "$(( (hx1 + hx2) / 2 ))" "$(( hy1 + (hy2 - hy1) / 4 ))" 300
  sleep 1
  dump_ui "$OUT_DIR/half_sheet_fx.xml"
done
test -n "$add_fx_xy" || { echo "FAIL: + Add Effect button missing after vertical scroll" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${add_fx_xy%% *}" "${add_fx_xy##* }"
sleep 1
dump_ui "$OUT_DIR/add_fx_browser.xml"
adb -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/add_fx_browser.png"
assert_rid_present "$OUT_DIR/add_fx_browser.xml" "add_fx_browser_sheet"
cat_xy="$(find_center_by_attr "$OUT_DIR/add_fx_browser.xml" "text" "Color")"
test -n "$cat_xy" || { echo "FAIL: Color category pill missing in +Add FX Browser" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${cat_xy%% *}" "${cat_xy##* }"
sleep 1
dump_ui "$OUT_DIR/add_fx_color.xml"
item_bounds="$(find_bounds_by_rid_prefix "$OUT_DIR/add_fx_color.xml" "add_fx_item_")"
read -r ix1 iy1 ix2 iy2 <<< "$item_bounds"
adb -s "$SERIAL" shell input tap "$(( (ix1 + ix2) / 2 ))" "$(( (iy1 + iy2) / 2 ))"
sleep 1
dump_ui "$OUT_DIR/after_add_fx.xml"
fx_card_count() {
  python3 - "$1" << 'EOF'
import sys, xml.etree.ElementTree as ET
print(len({
    n.attrib.get("resource-id", "")
    for n in ET.parse(sys.argv[1]).getroot().iter("node")
    if n.attrib.get("resource-id", "").startswith("fx_stack_card_")
}))
EOF
}
after_count="$(fx_card_count "$OUT_DIR/after_add_fx.xml")"
# The inserted card can land below the fold of the half-sheet (not present in the uiautomator dump):
# scroll the FX list inside the half-sheet content, re-dump and recount, up to 4 times.
for _ in 1 2 3 4; do
  [ "$after_count" -ge "$(( before_cards + 1 ))" ] && break
  sheet_bounds="$(find_bounds_by_rid_exact "$OUT_DIR/after_add_fx.xml" "inspector_half_sheet" || true)"
  [ -n "$sheet_bounds" ] || break
  read -r hx1 hy1 hx2 hy2 <<< "$sheet_bounds"
  adb -s "$SERIAL" shell input swipe "$(( (hx1 + hx2) / 2 ))" "$(( hy1 + (hy2 - hy1) * 4 / 5 ))" "$(( (hx1 + hx2) / 2 ))" "$(( hy1 + (hy2 - hy1) * 45 / 100 ))" 300
  sleep 0.5
  dump_ui "$OUT_DIR/after_add_fx.xml"
  after_count="$(fx_card_count "$OUT_DIR/after_add_fx.xml")"
done
if ! python3 - "$OUT_DIR/after_add_fx.xml" "$before_cards" << 'EOF'
import sys, xml.etree.ElementTree as ET
before_count = int(sys.argv[2])
after_cards = {
    n.attrib.get("resource-id", "")
    for n in ET.parse(sys.argv[1]).getroot().iter("node")
    if n.attrib.get("resource-id", "").startswith("fx_stack_card_")
}
assert len(after_cards) == before_count + 1, \
    f"Expected fx_stack_card_ count {before_count + 1}, got {len(after_cards)} ({sorted(after_cards)})"
print(f"PASS [Flow 4]: +Add FX Browser Sheet inserted effect card ({before_count} -> {len(after_cards)}).")
EOF
then
  echo "FAIL [Flow 4]: fx_stack_card_ count still $after_count after 4 scroll retries in inspector_half_sheet (expected $(( before_cards + 1 )))." >&2
  exit 1
fi


# Flow 5: Color / Mask pill -> vertical scroll-into-view inside inspector_half_sheet -> Color Wheel drag (assert readout changed) + Undo (assert readout reverted)
tap_pill_in_strip "$OUT_DIR/after_add_fx.xml" "Color / Mask" "left"
dump_ui "$OUT_DIR/color_mask.xml"
assert_rid_present "$OUT_DIR/color_mask.xml" "inspector_pill_color_mask_content"
wheel_info=""
for _ in 1 2 3; do
  wheel_info="$(python3 - "$OUT_DIR/color_mask.xml" << 'EOF' || true
import sys, xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.argv[1]).getroot().iter("node"))
visible_rids = {
    n.attrib.get("resource-id", "")
    for n in nodes
    if n.attrib.get("visible-to-user", "true") == "true"
}
for n in nodes:
    rid = n.attrib.get("resource-id", "")
    if rid.startswith("color_wheel_readout_") and n.attrib.get("visible-to-user", "true") == "true":
        # The readout row itself has no text; its R/G/B values are child TextViews.
        txt = " ".join(
            t for t in (
                (c.attrib.get("text") or c.attrib.get("content-desc") or "").strip()
                for c in n.iter("node")
            ) if t
        )
        wheel_key = rid[len("color_wheel_readout_"):]
        if txt and f"color_wheel_{wheel_key}" in visible_rids:
            print(f"{wheel_key}\t{rid}\t{txt}")
            sys.exit(0)
sys.exit(1)
EOF
)"
  [ -n "$wheel_info" ] && break
  sheet_bounds="$(find_bounds_by_rid_exact "$OUT_DIR/color_mask.xml" "inspector_half_sheet")"
  read -r hx1 hy1 hx2 hy2 <<< "$sheet_bounds"
  # Non-interactive origin: the sheet pads its content by 12.dp, so hx1 + 14.dp sits just
  # inside the scrollable column's left edge - away from the centered color-wheel canvas
  # (which consumes all pointers) and from the capsule sliders (which yield vertical drags).
  scroll_x=$(( hx1 + 28 ))
  adb -s "$SERIAL" shell input swipe "$scroll_x" "$(( hy1 + (hy2 - hy1) * 4 / 5 ))" "$scroll_x" "$(( hy1 + (hy2 - hy1) * 2 / 5 ))" 300
  sleep 1
  dump_ui "$OUT_DIR/color_mask.xml"
done
IFS=$'\t' read -r wheel_key readout_rid readout_before <<< "$wheel_info"
test -n "$readout_before" || { echo "FAIL: color_wheel_readout_ or color_wheel_ missing after vertical scroll" >&2; exit 1; }
wheel_bounds="$(find_bounds_by_rid_exact "$OUT_DIR/color_mask.xml" "color_wheel_${wheel_key}")"
read -r wx1 wy1 wx2 wy2 <<< "$wheel_bounds"
adb -s "$SERIAL" shell input swipe "$(( (wx1 + wx2) / 2 ))" "$(( (wy1 + wy2) / 2 ))" "$(( wx1 + (wx2 - wx1) * 3 / 4 ))" "$(( wy1 + (wy2 - wy1) / 3 ))" 250
sleep 1
dump_ui "$OUT_DIR/after_wheel.xml"
readout_after="$(read_text_tree_by_rid "$OUT_DIR/after_wheel.xml" "$readout_rid")"
test -n "$readout_after" && [ "$readout_after" != "$readout_before" ] || {
  echo "FAIL: Color wheel readout ($readout_rid) did not change after drag ('$readout_before' -> '${readout_after:-empty}')" >&2; exit 1
}
undo_xy="$(find_center_by_attr "$OUT_DIR/after_wheel.xml" "content-desc" "Undo")"
test -n "$undo_xy" || { echo "FAIL: Top-bar Undo button missing" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${undo_xy%% *}" "${undo_xy##* }"
sleep 1
dump_ui "$OUT_DIR/after_wheel_undo.xml"
readout_undone="$(read_text_tree_by_rid "$OUT_DIR/after_wheel_undo.xml" "$readout_rid")"
[ "$readout_undone" = "$readout_before" ] || {
  echo "FAIL: Color wheel readout ($readout_rid) did not revert on Undo ('$readout_undone' != '$readout_before')" >&2; exit 1
}
echo "PASS [Flow 5]: Color / Mask wheel drag ('$readout_before' -> '$readout_after') + Undo revert verified."


# Flow 6: KEYCODE_BACK dismisses Half-Sheet keeping clip selected -> "Open in Node Comp" -> TASK-013C track_header_ Lock guard
adb -s "$SERIAL" shell input keyevent KEYCODE_BACK
sleep 1
dump_ui "$OUT_DIR/back_to_timeline.xml"
assert_rid_absent "$OUT_DIR/back_to_timeline.xml" "inspector_half_sheet"
assert_rid_present "$OUT_DIR/back_to_timeline.xml" "contextual_clip_bar"
more_xy="$(find_center_by_attr "$OUT_DIR/back_to_timeline.xml" "content-desc" "More clip actions" || true)"
if [ -z "$more_xy" ]; then
  bar_bounds="$(find_bounds_by_rid_exact "$OUT_DIR/back_to_timeline.xml" "contextual_clip_bar")"
  read -r bx1 by1 bx2 by2 <<< "$bar_bounds"
  by_mid=$(( (by1 + by2) / 2 ))
  adb -s "$SERIAL" shell input swipe "$(( bx1 + (bx2 - bx1) * 4 / 5 ))" "$by_mid" "$(( bx1 + (bx2 - bx1) / 5 ))" "$by_mid" 250
  sleep 1
  dump_ui "$OUT_DIR/back_to_timeline.xml"
  more_xy="$(find_center_by_attr "$OUT_DIR/back_to_timeline.xml" "content-desc" "More clip actions" || true)"
fi
test -n "$more_xy" || { echo "FAIL: More clip actions button missing (clip was unexpectedly deselected on Back)" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${more_xy%% *}" "${more_xy##* }"
sleep 1
dump_ui "$OUT_DIR/more_menu.xml"
node_xy="$(find_center_by_attr "$OUT_DIR/more_menu.xml" "resource-id" "clip_open_node_comp")"
test -n "$node_xy" || { echo "FAIL: clip_open_node_comp missing in More menu" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${node_xy%% *}" "${node_xy##* }"
sleep 1
dump_ui "$OUT_DIR/node_studio.xml"
assert_rid_present "$OUT_DIR/node_studio.xml" "node_studio_canvas"


# Lock selected clip's track via TASK-013C Phone Portrait track_header_ DropdownMenu ("Lock Track") and verify guarded mutation feedback.
# On clean pm clear launch, emptyProjectState() starts with [V1, A1] and kinetix_debug_select_first_clip appends the Text clip onto V2 ([V1, A1, V2]).
# Scroll timeline_tracks_row until track_header_V2 is FULLY inside the row viewport before tapping: a header clipped
# below the row still yields a center point outside the viewport, so the tap would never open the DropdownMenu.
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" --ez kinetix_bsp_reset true --ez kinetix_debug_select_first_clip true
sleep 2
dump_ui "$OUT_DIR/lock_pre.xml"
target_track_xy=""
if ensure_header_fully_visible "$OUT_DIR/lock_pre.xml" "timeline_tracks_row" "track_header_V2"; then
  target_track_xy="$(find_center_by_attr "$OUT_DIR/lock_pre.xml" "resource-id" "track_header_V2" || true)"
fi
test -n "$target_track_xy" || { echo "FAIL: track_header_V2 not tappable after scroll" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${target_track_xy%% *}" "${target_track_xy##* }"
sleep 1
dump_ui "$OUT_DIR/track_menu.xml"
lock_item_xy="$(find_center_by_attr "$OUT_DIR/track_menu.xml" "text" "Lock Track" || true)"
test -n "$lock_item_xy" || { echo "FAIL: 'Lock Track' menu item missing in track_header_ DropdownMenu" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${lock_item_xy%% *}" "${lock_item_xy##* }"
sleep 1
dump_ui "$OUT_DIR/lock_post.xml"
fx_locked_xy="$(find_center_by_attr "$OUT_DIR/lock_post.xml" "text" "FX")"
test -n "$fx_locked_xy" || { echo "FAIL: FX chip missing after locking track" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${fx_locked_xy%% *}" "${fx_locked_xy##* }"
sleep 1
dump_ui "$OUT_DIR/locked_half_sheet.xml"
assert_rid_present "$OUT_DIR/locked_half_sheet.xml" "inspector_locked_track_banner"
locked_add_fx_xy=""
for _ in 1 2 3; do
  locked_add_fx_xy="$(find_center_by_attr "$OUT_DIR/locked_half_sheet.xml" "content-desc" "+ Add Effect" || true)"
  [ -n "$locked_add_fx_xy" ] && break
  sheet_bounds="$(find_bounds_by_rid_exact "$OUT_DIR/locked_half_sheet.xml" "inspector_half_sheet")"
  read -r hx1 hy1 hx2 hy2 <<< "$sheet_bounds"
  adb -s "$SERIAL" shell input swipe "$(( (hx1 + hx2) / 2 ))" "$(( hy1 + (hy2 - hy1) * 4 / 5 ))" "$(( (hx1 + hx2) / 2 ))" "$(( hy1 + (hy2 - hy1) / 4 ))" 300
  sleep 1
  dump_ui "$OUT_DIR/locked_half_sheet.xml"
done
test -n "$locked_add_fx_xy" || { echo "FAIL: + Add Effect trigger missing in locked Half-Sheet after vertical scroll" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${locked_add_fx_xy%% *}" "${locked_add_fx_xy##* }"
sleep 0.3
dump_ui "$OUT_DIR/locked_mutation_attempt.xml"
assert_rid_absent "$OUT_DIR/locked_mutation_attempt.xml" "add_fx_browser_sheet"
python3 - "$OUT_DIR/locked_mutation_attempt.xml" << 'EOF'
import sys, xml.etree.ElementTree as ET
banner_hits = []
other_texts = []
for n in ET.parse(sys.argv[1]).getroot().iter("node"):
    if n.attrib.get("visible-to-user", "true") != "true":
        continue
    rid = (n.attrib.get("resource-id") or "").strip()
    txt = (n.attrib.get("text") or "").strip()
    if rid == "inspector_locked_track_banner":
        continue
    if txt:
        other_texts.append((rid, txt))
        if txt == "Unlock track to edit":
            banner_hits.append((rid, txt))
assert banner_hits, \
    f"Expected visible StudioStatusBanner node (excluding inspector_locked_track_banner) with exact text 'Unlock track to edit'; saw: {other_texts[:20]}"
EOF


adb -s "$SERIAL" logcat -d --pid="$pid" > "$OUT_DIR/final_logcat.txt"
python3 - "$OUT_DIR/final_logcat.txt" << 'EOF'
import sys
txt = open(sys.argv[1], encoding="utf-8", errors="replace").read()
assert "FATAL EXCEPTION" not in txt, "Unhandled FATAL EXCEPTION during AVD E2E"
assert txt.count("event=surfaceDestroyed") == 0, f"Unexpected surfaceDestroyed events ({txt.count('event=surfaceDestroyed')}) during AVD E2E"
assert txt.count("event=surfaceChanged") == 0, f"Unexpected surfaceChanged events ({txt.count('event=surfaceChanged')}) during AVD E2E"
print("PASS [Flow 6]: KEYCODE_BACK dismiss, Open in Node Comp (node_studio_canvas), locked-track guard & 0 surfaceDestroyed/surfaceChanged verified.")
EOF
