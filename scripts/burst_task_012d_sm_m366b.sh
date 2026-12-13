#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
PHONE="${SM_M366B_SERIAL:-RZCY61Z8TPD}"
PKG="${APP_PKG:-com.kinetix3d.studio}"
ACTIVITY="$PKG/.MainActivity"
APK_PATH="${APK_PATH:-$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk}"
LOCK_FILE="/tmp/sm_m366b_adb.lock"
OUT_DIR="${OUT_DIR:-/tmp/task_012d_sm_m366b_smoke_$(date +%Y%m%d_%H%M%S)}"
MAX_PSS_KB=389120  # 380 MB hard ceiling
MAX_TEMP_DECI_C=400 # 40.0 C pre-flight thermal guard
LEASE_ID=""


if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  exec 9>>"$LOCK_FILE"
  flock -w 900 9 || { echo "FAIL: SM-M366B lock busy ($LOCK_FILE)" >&2; exit 1; }
  export SM_M366B_LOCK_HELD=1
fi


if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need exclusive --ttl 600 2>/dev/null || true)"
fi


cleanup_phone() {
  set +e
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1
  adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 -delete 2>/dev/null || true'" >/dev/null 2>&1
  adb -s "$PHONE" shell rm -f "/sdcard/Android/data/$PKG/files/kinetix-test."* >/dev/null 2>&1
  if [ -n "${FIXTURE_URI:-}" ]; then
    adb -s "$PHONE" shell "content delete --uri '$FIXTURE_URI'" >/dev/null 2>&1
  fi
  adb -s "$PHONE" shell rm -rf "${FIXTURE_MEDIA_DIR:-/sdcard/Movies/KinetixTask012D}" >/dev/null 2>&1
  rm -f /tmp/kinetix-test-012d.* >/dev/null 2>&1
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release --lease "$LEASE_ID" >/dev/null 2>&1 || true
  fi
}
trap cleanup_phone EXIT INT TERM


mkdir -p "$OUT_DIR"
adb -s "$PHONE" get-state >/dev/null || { echo "FAIL: SM-M366B ($PHONE) not connected" >&2; exit 1; }
test -f "$APK_PATH" || { echo "FAIL: APK not found at $APK_PATH" >&2; exit 1; }


# Fail-closed Display 0 awake & unlocked preservation guard (full dumpsys window policy, no head truncation)
POWER_STATE="$(adb -s "$PHONE" shell dumpsys power 2>/dev/null | grep -E 'mWakefulness=' | head -n 1 || true)"
WINDOW_POLICY="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
if ! grep -q 'mWakefulness=Awake' <<< "$POWER_STATE" || grep -qE 'Dozing|Asleep|Dreaming' <<< "$POWER_STATE" || [ -z "$WINDOW_POLICY" ] || grep -qE '(isStatusBarKeyguard|mShowingLockscreen|mDreamingLockscreen|mInputRestricted|isKeyguardLocked|isKeyguardShowing|keyguardShowing)=true' <<< "$WINDOW_POLICY"; then
  echo "FAIL: SM-M366B Display 0 asleep, empty policy, or keyguard locked — aborting without touching Display 0" >&2
  exit 2
fi


# Fail-closed pre-flight thermal guard (< 40.0 C)
batt_temp="$(adb -s "$PHONE" shell dumpsys battery | awk '/temperature:/ && !found {print $2; found=1}' | tr -d '\r')"
test -n "$batt_temp" && test "$batt_temp" -lt "$MAX_TEMP_DECI_C" || { echo "FAIL: Battery temp ${batt_temp:-unknown} deci-C >= ${MAX_TEMP_DECI_C}" >&2; exit 1; }


echo "=== TASK-012D Tier-3 Short Hardware Smoke on SM-M366B ($PHONE, target 3-5 min) ==="
adb -s "$PHONE" install -r -d "$APK_PATH"
adb -s "$PHONE" shell "run-as $PKG sh -c 'find files/layouts -mindepth 1 -delete 2>/dev/null || true'"


# 1. Capture Portrait BSP FX + 3 themes
for theme in obsidian_pro graphite_mono cinema_tungsten; do
  adb -s "$PHONE" shell am force-stop "$PKG"
  adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --ez kinetix_bsp_reset true --es kinetix_debug_theme "$theme" --es kinetix_debug_lower_deck fx
  sleep 3
  adb -s "$PHONE" exec-out screencap -p > "$OUT_DIR/portrait_bsp_fx_${theme}.png"
done


# 2. Cold-start launch with deterministic MediaStore import + autoplay + BSP telemetry
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" shell "run-as $PKG sh -c 'find files/layouts -mindepth 1 -delete 2>/dev/null || true'"
adb -s "$PHONE" logcat -c
FIXTURE_MEDIA_DIR="/sdcard/Movies/KinetixTask012D"
FIXTURE_REMOTE="$FIXTURE_MEDIA_DIR/kinetix-test-012d.mp4"
FIXTURE_URI=""
adb -s "$PHONE" shell mkdir -p "$FIXTURE_MEDIA_DIR"
adb -s "$PHONE" shell rm -f "$FIXTURE_REMOTE" >/dev/null 2>&1 || true
# Drop stale MediaStore rows for this fixture name so URI resolution is deterministic.
for stale_id in $(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' | grep 'kinetix-test-012d.mp4' | sed -n 's/.*_id=\([0-9][0-9]*\).*/\1/p' || true); do
  adb -s "$PHONE" shell "content delete --uri 'content://media/external/video/media/$stale_id'" >/dev/null 2>&1 || true
done
if command -v ffmpeg >/dev/null 2>&1 && ffmpeg -y -f lavfi -i testsrc=duration=30:size=320x180:rate=30 -c:v libx264 -pix_fmt yuv420p -movflags +faststart /tmp/kinetix-test-012d.mp4 >/dev/null 2>&1; then
  adb -s "$PHONE" push /tmp/kinetix-test-012d.mp4 "$FIXTURE_REMOTE" >/dev/null
else
  echo "FAIL: 30s testsrc mp4 generation failed (MediaStore import needs a video fixture)" >&2
  exit 1
fi
if ! adb -s "$PHONE" shell content call --uri content://media/external/file --method scan_file --arg "$FIXTURE_REMOTE" >/dev/null 2>&1; then
  adb -s "$PHONE" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$FIXTURE_REMOTE" >/dev/null 2>&1 || true
fi
resolve_phone_uri() {
  local name="$1"
  for _ in $(seq 1 15); do
    local query found
    query="$(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' || true)"
    found="$(python3 - "$name" "$query" <<'PY'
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
FIXTURE_URI="$(resolve_phone_uri kinetix-test-012d.mp4)" || { echo "FAIL: MediaStore URI for kinetix-test-012d.mp4 not resolved" >&2; exit 1; }
echo "FIXTURE_READY uri=$FIXTURE_URI"
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$FIXTURE_URI" -t "video/mp4" \
  --es kinetix_import_uri "$FIXTURE_URI" \
  --ez kinetix_autoplay true \
  --ez kinetix_bsp_reset true \
  --es kinetix_debug_theme obsidian_pro \
  --es kinetix_debug_lower_deck fx \
  --ez kinetix_debug_autoplay true
sleep 2


pid="$(adb -s "$PHONE" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: $PKG not running on $PHONE" >&2; exit 1; }


# Fail-closed poll for first latched=true render stats frame (timeout 20s) before steady-state window
LATCHED_OK=0
for _ in $(seq 1 30); do
  if adb -s "$PHONE" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*latched=true'; then
    LATCHED_OK=1
    break
  fi
  sleep 1
done
test "$LATCHED_OK" -eq 1 || { echo "FAIL: Timed out (30s) waiting for KinetixRenderStats latched=true on $PHONE" >&2; exit 1; }
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/cold_start_logcat.txt"


# Proxy-swap handoff can park playback after latch (seek ... playing=false): resume before the window.
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --el kinetix_seek_us 0 --ez kinetix_autoplay true --ez kinetix_debug_autoplay true >/dev/null
sleep 1


# 3. 4s steady-state playback window (FPS, HWUI framestats, KinetixRecomp == 0, StrictMode == 0)
sleep 1
adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" reset >/dev/null
adb -s "$PHONE" logcat -c
sleep 4
adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" framestats > "$OUT_DIR/gfxinfo_framestats.txt"
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/steady_state_logcat.txt"


# 4. Isolated Phone Portrait BSP sash drag window (KinetixRecomp == 0, surfaceDestroyed == 0)
read -r DRAG_SPLIT_ID SX1 SY1 SX2 SY2 OLD_RATIO < <(
  python3 - "$OUT_DIR/cold_start_logcat.txt" << 'EOF'
import re, sys
text = open(sys.argv[1], encoding="utf-8", errors="replace").read()
m = None
for match in re.finditer(r"event=layout[^\n]*splitId=([^\s]+)\s+axis=(HORIZONTAL|VERTICAL)\s+sashX=([0-9.]+)\s+sashY=([0-9.]+)\s+ratio=([0-9.]+)", text):
    m = match
assert m is not None, "Missing KinetixBspLayout event=layout with sashX/sashY"
split_id, axis = m.group(1), m.group(2)
sx, sy, old_ratio = int(round(float(m.group(3)))), int(round(float(m.group(4)))), float(m.group(5))
if axis == "VERTICAL":
    x1, y1, x2, y2 = sx, sy, sx, sy + 200
else:
    x1, y1, x2, y2 = sx, sy, sx + 200, sy
print(f"{split_id} {x1} {y1} {x2} {y2} {old_ratio:.4f}")
EOF
)


adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell input swipe "$SX1" "$SY1" "$SX2" "$SY2" 350
sleep 1
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/sash_drag_logcat.txt"


# 5. Validate RenderStats, Framestats, SurfaceHolder telemetry, Sash Drag, KinetixRecomp & StrictMode
python3 - "$OUT_DIR/gfxinfo_framestats.txt" "$OUT_DIR/cold_start_logcat.txt" "$OUT_DIR/steady_state_logcat.txt" "$OUT_DIR/sash_drag_logcat.txt" "$DRAG_SPLIT_ID" "$OLD_RATIO" << 'EOF'
import re, statistics, sys


gfx_text = open(sys.argv[1], encoding="utf-8", errors="replace").read()
cold_lines = open(sys.argv[2], encoding="utf-8", errors="replace").read().splitlines()
steady_lines = open(sys.argv[3], encoding="utf-8", errors="replace").read().splitlines()
drag_lines = open(sys.argv[4], encoding="utf-8", errors="replace").read().splitlines()
drag_split_id, old_ratio = sys.argv[5], float(sys.argv[6])
all_text = "\n".join(cold_lines + steady_lines + drag_lines)


assert "FATAL EXCEPTION" not in all_text, "Crash detected in logcat"


surface_created = len(re.findall(r"KinetixRenderView.*event=surfaceCreated", all_text))
surface_destroyed = len(re.findall(r"KinetixRenderView.*event=surfaceDestroyed", all_text))
assert surface_created >= 1, f"Expected surfaceCreated >= 1, got {surface_created}"
assert surface_destroyed == 0, f"Expected surfaceDestroyed == 0, got {surface_destroyed}"


fps_vals, render_ms = [], []
for ln in steady_lines:
    if "KinetixRenderStats" not in ln or "latched=true" not in ln:
        continue
    mf = re.search(r"fps=([0-9]+(?:\.[0-9]+)?)", ln)
    mm = re.search(r"frameMs=([0-9]+(?:\.[0-9]+)?)", ln)
    if mf: fps_vals.append(float(mf.group(1)))
    if mm: render_ms.append(float(mm.group(1)))


assert len(fps_vals) >= 5 and len(render_ms) >= 5, f"Insufficient latched KinetixRenderStats samples ({len(fps_vals)}/{len(render_ms)})"
med_fps = statistics.median(fps_vals)
assert med_fps >= 58.0, f"Median FPS {med_fps:.2f} < 58.0"
assert not [x for x in render_ms if x >= 33.0], "Render-thread freeze >= 33.0 ms detected"


saw_hdr = in_prof = False
idx_f = idx_s = idx_e = None
hwui_ms = []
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
            hwui_ms.append((e - s) / 1_000_000.0)


assert saw_hdr and idx_f is not None, "dumpsys gfxinfo missing ---PROFILEDATA--- header"
assert not [x for x in hwui_ms if x >= 33.0], "HWUI framestats freeze >= 33.0 ms detected"


steady_recomp = [ln for ln in steady_lines if "KinetixRecomp" in ln and "scope=" in ln]
assert not steady_recomp, f"Steady-state KinetixRecomp non-zero: {steady_recomp[:3]}"


drag_text = "\n".join(drag_lines)
ratio_matches = re.findall(rf"event=ratio[^\n]*splitId={re.escape(drag_split_id)}[^\n]*ratio=([0-9.]+)", drag_text)
assert ratio_matches, f"Missing event=ratio during Portrait BSP sash drag ({drag_split_id})"
ratio_delta = abs(float(ratio_matches[-1]) - old_ratio)
assert ratio_delta >= 0.04, f"Sash drag ratio delta too small: {ratio_delta:.4f}"
drag_recomp = [ln for ln in drag_lines if "KinetixRecomp" in ln and "scope=KinetixStudioApp" in ln]
assert not drag_recomp, f"KinetixStudioApp recomposed during sash drag: {drag_recomp[:3]}"


sm_io = re.compile(r"DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
for label, lines in (("cold", cold_lines), ("steady", steady_lines)):
    block = "\n".join(lines)
    if sm_io.search(block) and "com.kinetix3d." in block:
        for i, ln in enumerate(lines):
            if sm_io.search(ln) and "com.kinetix3d." in "\n".join(lines[i:i + 8]):
                raise AssertionError(f"{label} StrictMode disk I/O (com.kinetix3d.*): {ln}")


print(f"PASS: SM-M366B telemetry — med_fps={med_fps:.2f}, surfaceCreated={surface_created}, surfaceDestroyed=0, sash_delta={ratio_delta:.4f}, KinetixRecomp=0, StrictMode=0")
EOF


total_pss_kb="$(adb -s "$PHONE" shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ && !found {print $3; found=1}' | tr -d '\r')"
test -n "$total_pss_kb" && test "$total_pss_kb" -lt "$MAX_PSS_KB" || { echo "FAIL: TOTAL PSS ${total_pss_kb:-unknown} KB >= ${MAX_PSS_KB} KB" >&2; exit 1; }


# 6. Fail-closed run-as Gate E cleanup verification
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 -delete 2>/dev/null || true'"
adb -s "$PHONE" shell rm -f "/sdcard/Android/data/$PKG/files/kinetix-test."* >/dev/null 2>&1 || true
adb -s "$PHONE" shell rm -rf "/sdcard/Android/data/$PKG/files/proxies" "/sdcard/Android/data/$PKG/files/kinetix-import-*.mp4" >/dev/null 2>&1 || true
if [ -n "${FIXTURE_URI:-}" ]; then
  adb -s "$PHONE" shell "content delete --uri '$FIXTURE_URI'" >/dev/null 2>&1 || true
fi
adb -s "$PHONE" shell rm -rf "$FIXTURE_MEDIA_DIR" >/dev/null 2>&1 || true
adb -s "$PHONE" shell content call --uri content://media/external/file --method scan_volume --arg external_primary >/dev/null 2>&1 || true
residual="$(adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 2>/dev/null | wc -l'" | tr -dc '0-9')"
test "${residual:-1}" = "0" || { echo "FAIL: Gate E residual files=$residual" >&2; exit 1; }
media_residual="$(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _display_name" 2>/dev/null | tr -d '\r' | grep -c 'kinetix-test-012d.mp4' || true)"
test "${media_residual:-1}" = "0" || { echo "FAIL: Gate E MediaStore residual rows=$media_residual" >&2; exit 1; }
fixture_residual="$(adb -s "$PHONE" shell "test -e '$FIXTURE_REMOTE' && echo 1 || echo 0" 2>/dev/null | tr -dc '0-9')"
test "${fixture_residual:-1}" = "0" || { echo "FAIL: Gate E fixture file residual=$fixture_residual" >&2; exit 1; }


echo "PASS: SM-M366B smoke complete — TOTAL PSS=${total_pss_kb} KB (< 380 MB), Gate E residual=0, shots=$OUT_DIR"
