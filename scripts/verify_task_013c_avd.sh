#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
SERIAL="${ADB_SERIAL:-emulator-5554}"
PKG="${APP_PKG:-com.kinetix3d.studio}"
ACTIVITY="$PKG/.MainActivity"
ALLOW_SKIP_AVD="${ALLOW_SKIP_AVD:-0}"
OUT_DIR="${OUT_DIR:-/tmp/kinetix_task013c_avd}"
LEASE_ID=""


mkdir -p "$OUT_DIR"


AVD_NAME="${AVD_NAME:-}"
LEASE_OUT=""
if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ARGS=(request --resource emulator)
  if [ -n "$AVD_NAME" ]; then LEASE_ARGS+=(--avd "$AVD_NAME"); fi
  LEASE_OUT="$("$HOME/bin/resmgr" "${LEASE_ARGS[@]}" --task "TASK-013C Tier-2 KVM AVD E2E" --ttl-min 60 2>/dev/null || true)"
  LEASE_ID="$(printf '%s\n' "$LEASE_OUT" | sed -n 's/.*lease=\(lease-[0-9a-z]*\).*/\1/p' | head -n 1)"
fi


cleanup_avd() {
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release --lease "$LEASE_ID" >/dev/null 2>&1 || true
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
if hdr is None:
    print("missing")
    sys.exit(0)
if row is None:
    print("norow")
    sys.exit(0)
if hdr[1] >= row[1] and hdr[3] <= row[3]:
    print("visible")
    sys.exit(0)
sx = (row[0] + row[2]) // 2
sy_bot = row[1] + (row[3] - row[1]) * 80 // 100
sy_top = row[1] + (row[3] - row[1]) * 40 // 100
print(f"swipe {sx} {sy_bot} {sy_top}")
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
        read -r _ sx sy_bot sy_top <<< "$plan"
        adb -s "$SERIAL" shell input swipe "$sx" "$sy_bot" "$sx" "$sy_top" 250
        sleep 0.5
        dump_ui "$xml_file"
        ;;
      *) return 1 ;;
    esac
  done
  return 1
}


in_strip_bounds() {
  local xml_file="$1" xy="$2"
  [ -n "$xy" ] || return 1
  python3 - "$xml_file" "${xy%% *}" "${xy##* }" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
cx, cy = int(sys.argv[2]), int(sys.argv[3])
for n in root.iter("node"):
    if n.attrib.get("resource-id") == "timeline_transport_strip":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            sx1, sy1, sx2, sy2 = map(int, m.groups())
            sys.exit(0 if (sx1 + 12 < cx < sx2 - 12 and sy1 <= cy <= sy2) else 1)
sys.exit(0)
EOF
}


cd "$REPO_ROOT"


# 1. Tier-1 + shader/dead-wire/lint/release gates
bash "$REPO_ROOT/scripts/verify_task_013c_jvm_screenshots.sh"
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


# Query real display dimensions dynamically (never hardcode coordinates)
wm_wh="$(adb -s "$SERIAL" shell wm size | awk '/Override size:|Physical size:/ {sz=$NF} END{print sz}' | tr -d '\r')"
screen_w="${wm_wh%%x*}"
screen_h="${wm_wh##*x}"
test -n "$screen_w" && test -n "$screen_h" || { echo "FAIL: Could not read AVD wm size" >&2; exit 1; }


adb -s "$SERIAL" install -r "$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
adb -s "$SERIAL" shell am force-stop "$PKG"
adb -s "$SERIAL" shell pm clear "$PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" --ez kinetix_bsp_reset true
sleep 3


pid="$(adb -s "$SERIAL" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: App process not running on AVD" >&2; exit 1; }


# 2. Capture unselected baseline (verify unified transport + timeline_timecode_badge + preview_viewport_rect + timeline_ruler)
dump_ui "$OUT_DIR/unselected.xml"
adb -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/unselected.png"


# 3. Select first clip via valid debug intent & assert bottom-pinned contextual_clip_bar appears WITHOUT resizing viewport
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" --ez kinetix_debug_select_first_clip true
sleep 2
dump_ui "$OUT_DIR/selected.xml"
adb -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/selected.png"
adb -s "$SERIAL" logcat -d --pid="$pid" > "$OUT_DIR/select_logcat.txt"


# 4. Exercise Zoom In + Zoom Fit + Ruler Scrub (using exact timeline_ruler XML bounds) and verify KinetixRecomp == 0
zoom_in_xy="$(find_center_by_attr "$OUT_DIR/selected.xml" "resource-id" "timeline_zoom_in")"
adb -s "$SERIAL" shell input tap "${zoom_in_xy%% *}" "${zoom_in_xy##* }"
sleep 1
zoom_fit_xy="$(find_center_by_attr "$OUT_DIR/selected.xml" "resource-id" "timeline_zoom_fit")"
adb -s "$SERIAL" shell input tap "${zoom_fit_xy%% *}" "${zoom_fit_xy##* }"
sleep 1


ruler_scrub="$(python3 - "$OUT_DIR/selected.xml" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
for n in root.iter("node"):
    if n.attrib.get("resource-id") == "timeline_ruler":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            scrub_x1 = x1 + (x2 - x1) * 20 // 100
            scrub_x2 = x1 + (x2 - x1) * 80 // 100
            scrub_y = (y1 + y2) // 2
            print(f"{scrub_x1} {scrub_x2} {scrub_y}")
            sys.exit(0)
sys.exit(1)
EOF
)"
read -r scrub_x1 scrub_x2 scrub_y <<< "$ruler_scrub"
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell input swipe "$scrub_x1" "$scrub_y" "$scrub_x2" "$scrub_y" 350
sleep 1
adb -s "$SERIAL" logcat -d --pid="$pid" > "$OUT_DIR/scrub_logcat.txt"


# 5. Tap Close chip ("Dismiss selection") to verify deselection: contextual_clip_bar gone, preview_viewport_rect unchanged, surfaceChanged == 0
close_xy="$(find_center_by_attr "$OUT_DIR/selected.xml" "content-desc" "Dismiss selection")"
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell input tap "${close_xy%% *}" "${close_xy##* }"
sleep 1
dump_ui "$OUT_DIR/deselected.xml"
adb -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/deselected.png"
adb -s "$SERIAL" logcat -d --pid="$pid" > "$OUT_DIR/deselect_logcat.txt"


python3 - "$OUT_DIR/unselected.xml" "$OUT_DIR/selected.xml" "$OUT_DIR/deselected.xml" "$OUT_DIR/select_logcat.txt" "$OUT_DIR/scrub_logcat.txt" "$OUT_DIR/deselect_logcat.txt" "$screen_h" << 'EOF'
import re, sys, xml.etree.ElementTree as ET


def parse_bounds(xml_path, attr, target):
    for n in ET.parse(xml_path).getroot().iter("node"):
        if n.attrib.get(attr) == target:
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
            if m:
                return tuple(map(int, m.groups()))
    return None


u_xml, s_xml, d_xml = sys.argv[1], sys.argv[2], sys.argv[3]
sel_log, scrub_log, desel_log, screen_h = sys.argv[4], sys.argv[5], sys.argv[6], int(sys.argv[7])
sel_txt = open(sel_log, encoding="utf-8", errors="replace").read()
scrub_txt = open(scrub_log, encoding="utf-8", errors="replace").read()
desel_txt = open(desel_log, encoding="utf-8", errors="replace").read()
assert "FATAL EXCEPTION" not in sel_txt + scrub_txt + desel_txt, "Crash detected during AVD timeline E2E"


tc_bounds = parse_bounds(u_xml, "resource-id", "timeline_timecode_badge")
assert tc_bounds is not None, "Missing timeline_timecode_badge"
ruler_bounds = parse_bounds(s_xml, "resource-id", "timeline_ruler")
assert ruler_bounds is not None, "Missing timeline_ruler"
bar_bounds = parse_bounds(s_xml, "resource-id", "contextual_clip_bar")
assert bar_bounds is not None, "Missing bottom-pinned contextual_clip_bar after clip select"
assert bar_bounds[1] >= int(screen_h * 0.70), f"contextual_clip_bar must be bottom-pinned inside Timeline pane (top={bar_bounds[1]}, screen_h={screen_h})"


# D-01 Dual Non-Vacuous Gate (Select + Deselect): (a) exact Viewport bounds equality AND (b) 0 KinetixRenderView event=surfaceChanged lines
vp_unselected = parse_bounds(u_xml, "resource-id", "preview_viewport_rect")
vp_selected = parse_bounds(s_xml, "resource-id", "preview_viewport_rect")
vp_deselected = parse_bounds(d_xml, "resource-id", "preview_viewport_rect")
assert vp_unselected is not None and vp_selected is not None and vp_deselected is not None, "Missing preview_viewport_rect in uiautomator XML"
assert vp_unselected == vp_selected, f"Viewport bounds changed on clip select: {vp_unselected} != {vp_selected}"
assert vp_deselected == vp_unselected, f"Viewport bounds changed on clip deselect: {vp_deselected} != {vp_unselected}"
assert parse_bounds(d_xml, "resource-id", "contextual_clip_bar") is None, "contextual_clip_bar still present after tapping Close ('Dismiss selection')"
assert not re.search(r"KinetixRenderView.*event=surfaceChanged", sel_txt), "Viewport EGL SurfaceView resized on clip selection!"
assert not re.search(r"KinetixRenderView.*event=surfaceChanged", desel_txt), "Viewport EGL SurfaceView resized on clip deselection!"


assert not re.search(r"KinetixRecomp.*scope=(KinetixStudioApp|TimelinePanel)", scrub_txt), "KinetixStudioApp or TimelinePanel recomposed during timeline scrub"
print(f"PASS: AVD E2E Phase 1 verified — viewport={vp_selected} unchanged on select+deselect, contextual_clip_bar dismissed cleanly, ruler={ruler_bounds}, surfaceChanged=0, KinetixRecomp=0.")
EOF


# 6. Exercise D-17 Add Audio Track -> Track Options -> Delete Track -> Undo via UIAutomator
adb -s "$SERIAL" logcat -c
add_track_xy="$(find_center_by_attr "$OUT_DIR/deselected.xml" "resource-id" "timeline_add_track" || true)"
if ! in_strip_bounds "$OUT_DIR/deselected.xml" "$add_track_xy"; then
  add_track_xy=""
fi
if [ -z "$add_track_xy" ]; then
  # Swipe inside timeline_transport_strip bounds (falling back to min(zoom_out[0], fit[0]) - 12) so >= 400.dp AVDs never hit fixed timeline_zoom_out
  strip_swipe="$(python3 - "$OUT_DIR/deselected.xml" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
strip = tc = fit = zoom_out = None
for n in root.iter("node"):
    rid = n.attrib.get("resource-id")
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
    if not m:
        continue
    b = tuple(map(int, m.groups()))
    if rid == "timeline_transport_strip": strip = b
    elif rid == "timeline_timecode_badge": tc = b
    elif rid == "timeline_zoom_fit": fit = b
    elif rid == "timeline_zoom_out": zoom_out = b
if strip and strip[2] - strip[0] > 32:
    sx1 = strip[2] - 12
    sx2 = strip[0] + 12
    y = (strip[1] + strip[3]) // 2
else:
    assert tc and fit, "Missing transport bounds for strip swipe"
    right_candidates = [fit[0]]
    if zoom_out and zoom_out[0] > tc[2] + 32:
        right_candidates.append(zoom_out[0])
    sx1 = min(right_candidates) - 12
    sx2 = tc[2] + 12
    y = (tc[1] + tc[3]) // 2
assert sx1 > sx2, f"Invalid transport strip swipe bounds: sx1={sx1}, sx2={sx2}"
print(f"{sx1} {sx2} {y}")
EOF
)"
  read -r sx1 sx2 sy <<< "$strip_swipe"
  for _ in 1 2 3; do
    adb -s "$SERIAL" shell input swipe "$sx1" "$sy" "$sx2" "$sy" 250
    sleep 1
    dump_ui "$OUT_DIR/deselected_scrolled.xml"
    candidate_xy="$(find_center_by_attr "$OUT_DIR/deselected_scrolled.xml" "resource-id" "timeline_add_track" || true)"
    if in_strip_bounds "$OUT_DIR/deselected_scrolled.xml" "$candidate_xy"; then
      add_track_xy="$candidate_xy"
      break
    fi
  done
fi
test -n "$add_track_xy" || { echo "FAIL: timeline_add_track not found in transport bar" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${add_track_xy%% *}" "${add_track_xy##* }"
sleep 1
dump_ui "$OUT_DIR/add_track_menu.xml"


video_opt_xy="$(find_center_by_attr "$OUT_DIR/add_track_menu.xml" "resource-id" "timeline_add_video_track")"
audio_opt_xy="$(find_center_by_attr "$OUT_DIR/add_track_menu.xml" "resource-id" "timeline_add_audio_track")"
test -n "$video_opt_xy" && test -n "$audio_opt_xy" || { echo "FAIL: Add Video/Audio Track picker rows missing" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${audio_opt_xy%% *}" "${audio_opt_xy##* }"
sleep 1
dump_ui "$OUT_DIR/track_added.xml"


has_new_track_header() {
  python3 - "$OUT_DIR/deselected.xml" "$OUT_DIR/track_added.xml" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
def visible_headers(path):
    out = set()
    for n in ET.parse(path).getroot().iter("node"):
        rid = n.attrib.get("resource-id", "")
        if rid.startswith("track_header_") and n.attrib.get("visible-to-user", "true") == "true":
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                if x2 - x1 >= 24 and y2 - y1 >= 24:
                    out.add(rid)
    return out
before = visible_headers(sys.argv[1])
after = visible_headers(sys.argv[2])
sys.exit(0 if any(k not in before for k in after) else 1)
EOF
}


if ! has_new_track_header; then
  track_scroll_pts="$(python3 - "$OUT_DIR/track_added.xml" "$screen_w" "$screen_h" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
sw, sh = int(sys.argv[2]), int(sys.argv[3])
for target in ("timeline_tracks_canvas", "timeline_tracks_row"):
    for n in root.iter("node"):
        if n.attrib.get("resource-id") == target:
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                if x2 - x1 >= 40 and y2 - y1 >= 40:
                    sx = (x1 + x2) // 2
                    sy_bot = y1 + (y2 - y1) * 80 // 100
                    sy_top = y1 + (y2 - y1) * 25 // 100
                    print(f"{sx} {sy_bot} {sy_top}")
                    sys.exit(0)
print(f"{sw * 50 // 100} {sh * 82 // 100} {sh * 68 // 100}")
EOF
)"
  read -r ts_x ts_y_bot ts_y_top <<< "$track_scroll_pts"
  for _ in 1 2 3; do
    adb -s "$SERIAL" shell input swipe "$ts_x" "$ts_y_bot" "$ts_x" "$ts_y_top" 250
    sleep 1
    dump_ui "$OUT_DIR/track_added.xml"
    if has_new_track_header; then
      break
    fi
  done
fi


added_track_info="$(python3 - "$OUT_DIR/deselected.xml" "$OUT_DIR/track_added.xml" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
def headers(path):
    out = {}
    for n in ET.parse(path).getroot().iter("node"):
        rid = n.attrib.get("resource-id", "")
        if rid.startswith("track_header_") and n.attrib.get("visible-to-user", "true") == "true":
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
            if m:
                x1, y1, x2, y2 = map(int, m.groups())
                if x2 - x1 >= 24 and y2 - y1 >= 24:
                    out[rid] = ((x1 + x2) // 2, (y1 + y2) // 2)
    return out
before = headers(sys.argv[1])
after = headers(sys.argv[2])
added = [k for k in after if k not in before]
assert added, f"No new track_header_* appeared after tapping Add Audio Track (before={list(before)}, after={list(after)})"
tid = added[-1].removeprefix("track_header_")
cx, cy = after[added[-1]]
print(f"{tid} {cx} {cy}")
EOF
)"
read -r added_track_id hdr_x hdr_y <<< "$added_track_info"
if ! ensure_header_fully_visible "$OUT_DIR/track_added.xml" "timeline_tracks_row" "track_header_${added_track_id}"; then
  echo "FAIL: track_header_${added_track_id} not tappable after scroll" >&2
  exit 1
fi
hdr_xy="$(find_center_by_attr "$OUT_DIR/track_added.xml" "resource-id" "track_header_${added_track_id}" || true)"
test -n "$hdr_xy" || { echo "FAIL: track_header_${added_track_id} not tappable after scroll" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${hdr_xy%% *}" "${hdr_xy##* }"
sleep 1
dump_ui "$OUT_DIR/track_options.xml"


del_xy="$(find_center_by_attr "$OUT_DIR/track_options.xml" "resource-id" "track_delete_${added_track_id}" || true)"
test -n "$del_xy" || { echo "FAIL: track_delete_${added_track_id} missing in Track Options popover" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${del_xy%% *}" "${del_xy##* }"
sleep 1
dump_ui "$OUT_DIR/track_deleted.xml"


undo_xy="$(find_center_by_attr "$OUT_DIR/track_deleted.xml" "content-desc" "Undo")"
test -n "$undo_xy" || { echo "FAIL: Undo button missing after Delete Track" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${undo_xy%% *}" "${undo_xy##* }"
sleep 1
dump_ui "$OUT_DIR/track_undone.xml"
adb -s "$SERIAL" logcat -d --pid="$pid" > "$OUT_DIR/track_ops_logcat.txt"


python3 - "$OUT_DIR/track_deleted.xml" "$OUT_DIR/track_undone.xml" "$OUT_DIR/track_ops_logcat.txt" "$added_track_id" << 'EOF'
import sys, xml.etree.ElementTree as ET
def has_header(path, tid):
    target = f"track_header_{tid}"
    return any(n.attrib.get("resource-id") == target for n in ET.parse(path).getroot().iter("node"))
del_xml, undo_xml, log_path, tid = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
assert "FATAL EXCEPTION" not in open(log_path, encoding="utf-8", errors="replace").read(), "Crash detected during AVD Add/Delete/Undo track E2E"
assert not has_header(del_xml, tid), f"track_header_{tid} still present after tapping track_delete_{tid}"
assert has_header(undo_xml, tid), f"track_header_{tid} was not restored after tapping Undo"
print(f"PASS: AVD E2E Phase 2 verified — Add Audio Track ({tid}) -> Track Options -> Delete Track -> Undo restored cleanly.")
EOF


# 7. Exercise D-18 Curve Editor All-Keyframes / Keyframed Only filter chip via UIAutomator
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am start -W -n "$ACTIVITY" --ez kinetix_debug_select_first_clip true
sleep 1
dump_ui "$OUT_DIR/curve_select.xml"
curve_chip_xy="$(find_center_by_attr "$OUT_DIR/curve_select.xml" "text" "Curve" || true)"
test -n "$curve_chip_xy" || { echo "FAIL: Curve chip not found in contextual_clip_bar" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${curve_chip_xy%% *}" "${curve_chip_xy##* }"
sleep 1
dump_ui "$OUT_DIR/curve_editor.xml"
adb -s "$SERIAL" exec-out screencap -p > "$OUT_DIR/curve_editor.png"


filter_chip_xy="$(find_center_by_attr "$OUT_DIR/curve_editor.xml" "resource-id" "curve_keyframed_filter_chip" || true)"
if [ -z "$filter_chip_xy" ]; then
  ce_scroll_pts="$(python3 - "$OUT_DIR/curve_editor.xml" "$screen_w" "$screen_h" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
sw, sh = int(sys.argv[2]), int(sys.argv[3])
for n in root.iter("node"):
    if n.attrib.get("scrollable") == "true":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if y1 >= sh // 3 and x2 - x1 >= 80 and y2 - y1 >= 80:
                sx = (x1 + x2) // 2
                sy_bot = y1 + (y2 - y1) * 80 // 100
                sy_top = y1 + (y2 - y1) * 25 // 100
                print(f"{sx} {sy_bot} {sy_top}")
                sys.exit(0)
print(f"{sw * 50 // 100} {sh * 82 // 100} {sh * 62 // 100}")
EOF
)"
  read -r ce_x ce_y_bot ce_y_top <<< "$ce_scroll_pts"
  for _ in 1 2 3; do
    adb -s "$SERIAL" shell input swipe "$ce_x" "$ce_y_bot" "$ce_x" "$ce_y_top" 250
    sleep 1
    dump_ui "$OUT_DIR/curve_editor.xml"
    filter_chip_xy="$(find_center_by_attr "$OUT_DIR/curve_editor.xml" "resource-id" "curve_keyframed_filter_chip" || true)"
    if [ -n "$filter_chip_xy" ]; then
      break
    fi
  done
fi
test -n "$filter_chip_xy" || { echo "FAIL: curve_keyframed_filter_chip missing in Curve Editor" >&2; exit 1; }
adb -s "$SERIAL" shell input tap "${filter_chip_xy%% *}" "${filter_chip_xy##* }"
sleep 1
dump_ui "$OUT_DIR/curve_editor_filtered.xml"
adb -s "$SERIAL" logcat -d --pid="$pid" > "$OUT_DIR/curve_editor_logcat.txt"


python3 - "$OUT_DIR/curve_editor.xml" "$OUT_DIR/curve_editor_filtered.xml" "$OUT_DIR/curve_editor_logcat.txt" << 'EOF'
import sys, xml.etree.ElementTree as ET
def find_chip(path):
    for n in ET.parse(path).getroot().iter("node"):
        if n.attrib.get("resource-id") == "curve_keyframed_filter_chip":
            return n
    return None
before_xml, after_xml, log_path = sys.argv[1], sys.argv[2], sys.argv[3]
assert "FATAL EXCEPTION" not in open(log_path, encoding="utf-8", errors="replace").read(), "Crash detected during AVD Curve Editor D-18 E2E"
before_chip = find_chip(before_xml)
after_chip = find_chip(after_xml)
assert before_chip is not None and before_chip.attrib.get("clickable") == "true", "curve_keyframed_filter_chip must be present and clickable"
assert after_chip is not None, "curve_keyframed_filter_chip disappeared after tapping"
before_text = before_chip.attrib.get("text", "")
after_text = after_chip.attrib.get("text", "")
before_desc = before_chip.attrib.get("content-desc", "")
after_desc = after_chip.attrib.get("content-desc", "")
before_sel = before_chip.attrib.get("selected", "")
after_sel = after_chip.attrib.get("selected", "")
assert (
    before_text != after_text
    or before_desc != after_desc
    or before_sel != after_sel
), f"curve_keyframed_filter_chip state did not change after tapping (before: text={before_text!r}, desc={before_desc!r}, sel={before_sel!r}; after: text={after_text!r}, desc={after_desc!r}, sel={after_sel!r})"
print(f"PASS: AVD E2E Phase 3 verified — Curve Editor opened and curve_keyframed_filter_chip toggled ({before_text!r}/{before_sel!r} -> {after_text!r}/{after_sel!r}).")
EOF
