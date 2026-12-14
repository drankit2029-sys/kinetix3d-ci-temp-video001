#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
PHONE="${PHONE_SERIAL:-RZCY61Z8TPD}"
PKG="${APP_PKG:-com.kinetix3d.studio}"
ACTIVITY="$PKG/.MainActivity"
MAX_PSS_KB="${MAX_PSS_KB:-389120}" # 380 MB
OUT_DIR="${OUT_DIR:-/tmp/kinetix_task013d_sm_m366b}"
LEASE_FILE="/tmp/kinetix3d_phone_${PHONE}.lease"
LEASE_ID=""


mkdir -p "$OUT_DIR"
exec 9>>"$LEASE_FILE"
flock -w 900 9 || { echo "FAIL: Another SM-M366B smoke lease is active" >&2; exit 1; }


if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-013D SM-M366B smoke" 2>/dev/null || true)"
fi


FIXTURE_MEDIA_DIR="/sdcard/Movies/KinetixTask013D"
FIXTURE_REMOTE="$FIXTURE_MEDIA_DIR/kinetix-test-013d.mp4"
FIXTURE_URI=""


cleanup_phone() {
  set +e
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1
  if [ -n "${FIXTURE_URI:-}" ]; then
    adb -s "$PHONE" shell "content delete --uri '$FIXTURE_URI'" >/dev/null 2>&1
  fi
  adb -s "$PHONE" shell rm -rf "/sdcard/Android/data/$PKG/files/proxies" "/sdcard/Android/data/$PKG/files/kinetix-import-*.mp4" >/dev/null 2>&1
  adb -s "$PHONE" shell rm -f "$FIXTURE_REMOTE" >/dev/null 2>&1
  adb -s "$PHONE" shell rm -rf "$FIXTURE_MEDIA_DIR" >/dev/null 2>&1
  rm -f /tmp/kinetix-test-013d.mp4 >/dev/null 2>&1
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true
  fi
}
trap cleanup_phone EXIT INT TERM


resolve_phone_uri() {
  local name="$1" row_id=""
  for _ in $(seq 1 15); do
    row_id="$(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null \
      | tr -d '\r' | grep "$name" | sed -n 's/.*_id=\([0-9][0-9]*\).*/\1/p' | head -n 1 || true)"
    if [ -n "$row_id" ]; then
      printf 'content://media/external/video/media/%s\n' "$row_id"
      return 0
    fi
    sleep 1
  done
  return 1
}


find_phone_center() {
  local xml_file="$1" attr="$2" target="$3"
  python3 - "$xml_file" "$attr" "$target" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).getroot().iter("node"):
    if n.attrib.get(sys.argv[2]) == sys.argv[3] and n.attrib.get("visible-to-user", "true") == "true":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if x2 - x1 >= 24 and y2 - y1 >= 24:
                print(f"{(x1+x2)//2} {(y1+y2)//2}")
                sys.exit(0)
sys.exit(1)
EOF
}


adb devices | awk -v s="$PHONE" '$1==s && $2=="device" {ok=1} END{exit !ok}' || {
  echo "FAIL: SM-M366B ($PHONE) not connected" >&2; exit 1;
}


POWER_STATE="$(adb -s "$PHONE" shell dumpsys power 2>/dev/null | grep -E 'mWakefulness=' | head -n 1 || true)"
WINDOW_POLICY="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
if ! grep -q 'mWakefulness=Awake' <<< "$POWER_STATE" \
  || grep -qE 'Dozing|Asleep|Dreaming' <<< "$POWER_STATE" \
  || [ -z "$WINDOW_POLICY" ] \
  || grep -qE 'mShowingLockscreen=true|isKeyguardLocked=true|isKeyguardShowing=true|keyguardShowing=true|mDreamingLockscreen=true|isStatusBarKeyguard=true|mInputRestricted=true' <<< "$WINDOW_POLICY"; then
  echo "FAIL: SM-M366B Display-0 asleep, empty policy, or keyguard locked — aborting" >&2
  exit 2
fi
temp_tenths="$(adb -s "$PHONE" shell dumpsys battery | awk '/temperature:/ {print $2; exit}' | tr -dc '0-9')"
test "${temp_tenths:-999}" -lt 400 || { echo "FAIL: Battery temp ${temp_tenths} >= 400 (40.0 C)" >&2; exit 1; }


adb -s "$PHONE" shell mkdir -p "$FIXTURE_MEDIA_DIR"
ffmpeg -y -f lavfi -i testsrc=duration=30:size=1280x720:rate=30 -c:v libx264 -pix_fmt yuv420p -movflags +faststart /tmp/kinetix-test-013d.mp4 >/dev/null 2>&1
adb -s "$PHONE" push /tmp/kinetix-test-013d.mp4 "$FIXTURE_REMOTE" >/dev/null
adb -s "$PHONE" shell content call --uri content://media/external/file --method scan_file --arg "$FIXTURE_REMOTE" >/dev/null 2>&1 || true
FIXTURE_URI="$(resolve_phone_uri kinetix-test-013d.mp4)" || { echo "FAIL: MediaStore URI not resolved" >&2; exit 1; }


adb -s "$PHONE" install -r -d "$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" shell "run-as $PKG sh -c 'find files/layouts -mindepth 1 -delete 2>/dev/null || true'"
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$FIXTURE_URI" -t "video/mp4" \
  --es kinetix_import_uri "$FIXTURE_URI" \
  --ez kinetix_autoplay true --ez kinetix_debug_autoplay true --ez kinetix_bsp_reset true \
  --ez kinetix_debug_select_first_clip true
sleep 2


pid="$(adb -s "$PHONE" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: Process missing on SM-M366B" >&2; exit 1; }


LATCHED_OK=0
for _ in $(seq 1 30); do
  if adb -s "$PHONE" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*latched=true'; then
    LATCHED_OK=1; break
  fi
  sleep 1
done
test "$LATCHED_OK" -eq 1 || { echo "FAIL: Timed out waiting for KinetixRenderStats latched=true" >&2; exit 1; }


# Decoder warm-up wait: ensure steady playback (fps >= 50) before opening measurement window
adb -s "$PHONE" logcat -c
warm_ready=0
for _ in $(seq 1 20); do
  if adb -s "$PHONE" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*fps=([5-9][0-9]|[1-9][0-9]{2,}).*latched=true'; then
    warm_ready=1; break
  fi
  sleep 0.5
done
test "$warm_ready" -eq 1 || echo "WARN: warm-up wait timed out (10s); measuring anyway" >&2


adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" reset >/dev/null
adb -s "$PHONE" logcat -c
sleep 6
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/steady.log"
adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" framestats > "$OUT_DIR/gfxinfo.txt"


python3 - "$OUT_DIR/steady.log" "$OUT_DIR/gfxinfo.txt" << 'EOF'
import re, statistics, sys


steady_lines = open(sys.argv[1], encoding="utf-8", errors="replace").read().splitlines()
gfx_text = open(sys.argv[2], encoding="utf-8", errors="replace").read()
steady_txt = "\n".join(steady_lines)


assert "FATAL EXCEPTION" not in steady_txt, "Crash detected on SM-M366B"
assert not [ln for ln in steady_lines if "KinetixRecomp" in ln and "scope=" in ln], "Steady-state KinetixRecomp non-zero"


fps_vals, render_ms = [], []
for ln in steady_lines:
    if "KinetixRenderStats" in ln and "latched=true" in ln:
        mf = re.search(r"fps=([0-9]+(?:\.[0-9]+)?)", ln)
        mm = re.search(r"frameMs=([0-9]+(?:\.[0-9]+)?)", ln)
        if mf: fps_vals.append(float(mf.group(1)))
        if mm: render_ms.append(float(mm.group(1)))


assert len(fps_vals) >= 5 and len(render_ms) >= 5, "Insufficient latched samples"
med_fps = statistics.median(fps_vals)
assert med_fps >= 58.0, f"Median FPS {med_fps:.2f} < 58.0"
assert not [x for x in render_ms if x >= 33.0], "Render freeze >= 33.0 ms"


saw_hdr = in_prof = False
idx_f = idx_s = idx_e = None
hwui_frames = []
for ln in gfx_text.splitlines():
    if ln.strip() == "---PROFILEDATA---":
        saw_hdr = True; in_prof = not in_prof; continue
    if not in_prof: continue
    cols = [c.strip() for c in ln.rstrip(",").split(",")]
    if "Flags" in cols and "IntendedVsync" in cols and "FrameCompleted" in cols:
        idx_f, idx_s, idx_e = cols.index("Flags"), cols.index("IntendedVsync"), cols.index("FrameCompleted")
        continue
    if idx_f is not None and len(cols) > max(idx_f, idx_s, idx_e):
        try:
            f, s, e = int(cols[idx_f]), int(cols[idx_s]), int(cols[idx_e])
        except ValueError:
            continue
        if f == 0 and e > s > 0:
            hwui_frames.append((s, (e - s) / 1_000_000.0))


assert saw_hdr and hwui_frames, "Missing HWUI framestats"
hwui_frames.sort()
t0 = hwui_frames[0][0]
hwui_ms = [ms for s, ms in hwui_frames if (s - t0) >= 2_000_000_000]
assert len(hwui_ms) >= 30, f"Too few post-2s HWUI frames ({len(hwui_ms)} < 30)"
hwui_p95 = sorted(hwui_ms)[int(0.95 * (len(hwui_ms) - 1))]
assert hwui_p95 <= 33.0, f"HWUI p95 {hwui_p95:.2f} ms > 33.0 ms"
assert not [x for x in hwui_ms if x >= 50.0], "HWUI stall >= 50.0 ms detected"
print(f"PASS: SM-M366B steady-state — med_fps={med_fps:.2f}, hwui_frames={len(hwui_ms)}, p95={hwui_p95:.2f}ms, KinetixRecomp=0.")
EOF


# Hardware GPU exercise: Portrait Half-Sheet + Scrubber + Builtin GLSL recipe compile/render
# Clear logcat after steady-state window so hw_glsl.log captures only the Half-Sheet/Scrubber/GLSL exercise
adb -s "$PHONE" logcat -c
# Pause autoplay before uiautomator dumps so SM-M366B reaches idle state (2-attempt retry in case touch-mode focus drops the first KEYCODE_SPACE)
phone_dump_ok=0
for _ in 1 2; do
  adb -s "$PHONE" shell input keyevent KEYCODE_SPACE
  sleep 0.6
  if adb -s "$PHONE" shell uiautomator dump /sdcard/window_dump.xml >/dev/null 2>&1; then
    phone_dump_ok=1
    break
  fi
  sleep 0.6
done
test "$phone_dump_ok" -eq 1 || { echo "FAIL: uiautomator dump timed out on SM-M366B after 2 KEYCODE_SPACE pause attempts" >&2; exit 1; }
adb -s "$PHONE" pull /sdcard/window_dump.xml "$OUT_DIR/phone_ui.xml" >/dev/null
scrub_xy="$(find_phone_center "$OUT_DIR/phone_ui.xml" "resource-id" "viewport_frame_scrubber" || true)"
test -n "$scrub_xy" || { echo "FAIL: viewport_frame_scrubber missing on SM-M366B" >&2; exit 1; }
adb -s "$PHONE" shell input tap "${scrub_xy%% *}" "${scrub_xy##* }"
sleep 1
fx_xy="$(find_phone_center "$OUT_DIR/phone_ui.xml" "text" "FX")"
test -n "$fx_xy" || { echo "FAIL: FX chip missing on SM-M366B" >&2; exit 1; }
adb -s "$PHONE" shell input tap "${fx_xy%% *}" "${fx_xy##* }"
sleep 1
adb -s "$PHONE" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
adb -s "$PHONE" pull /sdcard/window_dump.xml "$OUT_DIR/phone_half_sheet.xml" >/dev/null
glsl_pill_xy="$(find_phone_center "$OUT_DIR/phone_half_sheet.xml" "text" "3D / GLSL" || true)"
if [ -z "$glsl_pill_xy" ]; then
  strip_bounds="$(python3 - "$OUT_DIR/phone_half_sheet.xml" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).getroot().iter("node"):
    if n.attrib.get("resource-id") == "inspector_pill_strip":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            print(" ".join(m.groups())); sys.exit(0)
sys.exit(1)
EOF
)"
  read -r px1 py1 px2 py2 <<< "$strip_bounds"
  adb -s "$PHONE" shell input swipe "$(( px1 + (px2 - px1) * 4 / 5 ))" "$(( (py1 + py2) / 2 ))" "$(( px1 + (px2 - px1) / 5 ))" "$(( (py1 + py2) / 2 ))" 250
  sleep 1
  adb -s "$PHONE" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
  adb -s "$PHONE" pull /sdcard/window_dump.xml "$OUT_DIR/phone_half_sheet.xml" >/dev/null
  glsl_pill_xy="$(find_phone_center "$OUT_DIR/phone_half_sheet.xml" "text" "3D / GLSL")"
fi
test -n "$glsl_pill_xy" || { echo "FAIL: 3D / GLSL pill missing on SM-M366B" >&2; exit 1; }
adb -s "$PHONE" shell input tap "${glsl_pill_xy%% *}" "${glsl_pill_xy##* }"
sleep 1
adb -s "$PHONE" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
adb -s "$PHONE" pull /sdcard/window_dump.xml "$OUT_DIR/phone_3d_glsl.xml" >/dev/null
glsl_subtab_xy="$(find_phone_center "$OUT_DIR/phone_3d_glsl.xml" "resource-id" "stage3d_subtab_glsl" || true)"
if [ -z "$glsl_subtab_xy" ]; then
  glsl_subtab_xy="$(find_phone_center "$OUT_DIR/phone_3d_glsl.xml" "text" "GLSL" || true)"
fi
test -n "$glsl_subtab_xy" || { echo "FAIL: GLSL sub-tab (stage3d_subtab_glsl / text='GLSL') missing on SM-M366B" >&2; exit 1; }
adb -s "$PHONE" shell input tap "${glsl_subtab_xy%% *}" "${glsl_subtab_xy##* }"
sleep 1
adb -s "$PHONE" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
adb -s "$PHONE" pull /sdcard/window_dump.xml "$OUT_DIR/phone_3d_glsl.xml" >/dev/null
apply_xy="$(find_phone_center "$OUT_DIR/phone_3d_glsl.xml" "resource-id" "glsl_recipe_apply_button" || true)"
if [ -z "$apply_xy" ]; then
  apply_xy="$(find_phone_center "$OUT_DIR/phone_3d_glsl.xml" "text" "Apply to Graph" || true)"
fi
for _ in 1 2 3; do
  [ -n "$apply_xy" ] && break
  sheet_bounds="$(python3 - "$OUT_DIR/phone_3d_glsl.xml" << 'EOF'
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).getroot().iter("node"):
    if n.attrib.get("resource-id") == "inspector_half_sheet":
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.attrib.get("bounds", ""))
        if m:
            print(" ".join(m.groups())); sys.exit(0)
sys.exit(1)
EOF
)"
  read -r hx1 hy1 hx2 hy2 <<< "$sheet_bounds"
  adb -s "$PHONE" shell input swipe "$(( (hx1 + hx2) / 2 ))" "$(( hy1 + (hy2 - hy1) * 4 / 5 ))" "$(( (hx1 + hx2) / 2 ))" "$(( hy1 + (hy2 - hy1) / 4 ))" 300
  sleep 1
  adb -s "$PHONE" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
  adb -s "$PHONE" pull /sdcard/window_dump.xml "$OUT_DIR/phone_3d_glsl.xml" >/dev/null
  apply_xy="$(find_phone_center "$OUT_DIR/phone_3d_glsl.xml" "resource-id" "glsl_recipe_apply_button" || true)"
  if [ -z "$apply_xy" ]; then
    apply_xy="$(find_phone_center "$OUT_DIR/phone_3d_glsl.xml" "text" "Apply to Graph" || true)"
  fi
done
test -n "$apply_xy" || { echo "FAIL: 'Apply to Graph' button not found on GLSL sub-tab on SM-M366B" >&2; exit 1; }
adb -s "$PHONE" shell input tap "${apply_xy%% *}" "${apply_xy##* }"
sleep 1
# Snapshot pre-resume logcat, then clear before resuming playback so post-GLSL latched=true check is strictly post-Apply
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/hw_glsl_pre_resume.log"
adb -s "$PHONE" logcat -c
# Resume playback briefly to confirm live shader rendering before PSS/Gate E cleanup
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --ez kinetix_autoplay true --ez kinetix_debug_autoplay true >/dev/null
sleep 1.5
pid_after="$(adb -s "$PHONE" shell pidof -s "$PKG" | tr -d '\r')"
test "$pid_after" = "$pid" || { echo "FAIL: Process crashed during Half-Sheet/GLSL hardware exercise" >&2; exit 1; }
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/hw_glsl_post_resume.log"
cat "$OUT_DIR/hw_glsl_pre_resume.log" "$OUT_DIR/hw_glsl_post_resume.log" > "$OUT_DIR/hw_glsl.log"
python3 - "$OUT_DIR/hw_glsl.log" "$OUT_DIR/hw_glsl_post_resume.log" << 'EOF'
import re, sys
full_txt = open(sys.argv[1], encoding="utf-8", errors="replace").read()
post_txt = open(sys.argv[2], encoding="utf-8", errors="replace").read()
assert "FATAL EXCEPTION" not in full_txt, "FATAL EXCEPTION during Half-Sheet/GLSL hardware exercise"
assert full_txt.count("event=surfaceDestroyed") == 0, f"Unexpected surfaceDestroyed events ({full_txt.count('event=surfaceDestroyed')}) during SM-M366B exercise"
assert full_txt.count("event=surfaceChanged") == 0, f"Unexpected surfaceChanged events ({full_txt.count('event=surfaceChanged')}) during SM-M366B exercise"
err_match = re.search(r"(GL_INVALID|shader compile|program link|GlslSandbox.*error)", full_txt, re.IGNORECASE)
assert not err_match, f"GL/shader compilation error detected in hw_glsl.log: {err_match.group(0)!r}"
assert re.search(r"KinetixRenderStats.*latched=true", post_txt), "No KinetixRenderStats latched=true observed after resuming playback post-GLSL Apply to Graph"
print("PASS: SM-M366B post-GLSL render verified (latched=true, 0 GL/shader errors, 0 surfaceDestroyed/surfaceChanged).")
EOF


total_pss_kb="$(adb -s "$PHONE" shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ && !found {print $3; found=1}' | tr -d '\r')"
test -n "$total_pss_kb" && test "$total_pss_kb" -lt "$MAX_PSS_KB" || { echo "FAIL: TOTAL PSS ${total_pss_kb:-unknown} KB >= ${MAX_PSS_KB} KB" >&2; exit 1; }


# Gate E cleanup
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 -delete 2>/dev/null || true'"
adb -s "$PHONE" shell rm -rf "/sdcard/Android/data/$PKG/files/proxies" "/sdcard/Android/data/$PKG/files/kinetix-import-*.mp4" >/dev/null 2>&1 || true
if [ -n "${FIXTURE_URI:-}" ]; then
  adb -s "$PHONE" shell "content delete --uri '$FIXTURE_URI'" >/dev/null 2>&1 || true
fi
adb -s "$PHONE" shell rm -rf "$FIXTURE_MEDIA_DIR" >/dev/null 2>&1 || true
rm -f /tmp/kinetix-test-013d.mp4 >/dev/null 2>&1 || true
residual="$(adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 2>/dev/null | wc -l'" | tr -dc '0-9')"
test "${residual:-1}" = "0" || { echo "FAIL: Gate E residual files=$residual" >&2; exit 1; }


echo "PASS: TASK-013D SM-M366B smoke complete — Half-Sheet/GLSL GPU verified, TOTAL PSS=${total_pss_kb} KB (< 380 MB), Gate E residual=0."
