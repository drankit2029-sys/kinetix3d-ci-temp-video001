#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
PHONE="${SM_M366B_SERIAL:-RZCY61Z8TPD}"
PKG="${APP_PKG:-com.kinetix3d.studio}"
ACTIVITY="$PKG/.MainActivity"
APK_PATH="${APK_PATH:-$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk}"
LOCAL_FIXTURE="${LOCAL_FIXTURE:-}"
FIXTURE_MEDIA_DIR="/sdcard/Movies/KinetixTask013A"
FIXTURE_NAME="kinetix-test-013a.mp4"
FIXTURE_REMOTE="$FIXTURE_MEDIA_DIR/$FIXTURE_NAME"
FIXTURE_URI=""
LOCK_FILE="/tmp/sm_m366b_adb.lock"
OUT_DIR="${OUT_DIR:-/tmp/task_013a_sm_m366b_smoke_$(date +%Y%m%d_%H%M%S)}"
MAX_PSS_KB=389120  # 380 MB hard ceiling (8 GB RAM budget)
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
  rm -f /tmp/kinetix-test-013a.mp4 >/dev/null 2>&1
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1
  if [ -n "${FIXTURE_URI:-}" ]; then
    adb -s "$PHONE" shell "content delete --uri '$FIXTURE_URI'" >/dev/null 2>&1
  fi
  adb -s "$PHONE" shell rm -rf "$FIXTURE_MEDIA_DIR" "/sdcard/Android/data/$PKG/files/kinetix-test."* >/dev/null 2>&1
  adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 -delete 2>/dev/null || true'" >/dev/null 2>&1
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release --lease "$LEASE_ID" >/dev/null 2>&1 || true
  fi
}
trap cleanup_phone EXIT INT TERM


mkdir -p "$OUT_DIR"
adb -s "$PHONE" get-state >/dev/null || { echo "FAIL: SM-M366B ($PHONE) not connected" >&2; exit 1; }
test -f "$APK_PATH" || { echo "FAIL: APK not found at $APK_PATH" >&2; exit 1; }


# Fail-closed Display 0 awake & Samsung One UI unlocked keyguard guard
POWER_STATE="$(adb -s "$PHONE" shell dumpsys power 2>/dev/null | grep -E 'mWakefulness=' | head -n 1 || true)"
WINDOW_POLICY="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
if ! grep -q 'mWakefulness=Awake' <<< "$POWER_STATE" || grep -qE 'Dozing|Asleep|Dreaming' <<< "$POWER_STATE" || [ -z "$WINDOW_POLICY" ] || grep -qE '(isStatusBarKeyguard|mShowingLockscreen|mDreamingLockscreen|mInputRestricted|isKeyguardLocked|isKeyguardShowing|keyguardShowing)=true' <<< "$WINDOW_POLICY"; then
  echo "FAIL: SM-M366B Display 0 asleep, empty policy, or One UI keyguard locked — aborting" >&2
  exit 2
fi


# Fail-closed pre-flight thermal guard (< 40.0 C)
batt_temp="$(adb -s "$PHONE" shell dumpsys battery | awk '/temperature:/ && !found {print $2; found=1}' | tr -d '\r')"
test -n "$batt_temp" && test "$batt_temp" -lt "$MAX_TEMP_DECI_C" || { echo "FAIL: Battery temp ${batt_temp:-unknown} deci-C >= ${MAX_TEMP_DECI_C}" >&2; exit 1; }


echo "=== TASK-013A Tier-3 Short Hardware Smoke on SM-M366B ($PHONE, 3-5 min) ==="
adb -s "$PHONE" install -r -d "$APK_PATH"
adb -s "$PHONE" shell mkdir -p "$FIXTURE_MEDIA_DIR"
adb -s "$PHONE" shell rm -f "$FIXTURE_REMOTE" >/dev/null 2>&1 || true
for stale_id in $(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' | grep "$FIXTURE_NAME" | sed -n 's/.*_id=\([0-9][0-9]*\).*/\1/p' || true); do
  adb -s "$PHONE" shell "content delete --uri 'content://media/external/video/media/$stale_id'" >/dev/null 2>&1 || true
done
TMP_FIXTURE="/tmp/kinetix-test-013a.mp4"
if [ -n "$LOCAL_FIXTURE" ] && [ -f "$LOCAL_FIXTURE" ]; then
  adb -s "$PHONE" push "$LOCAL_FIXTURE" "$FIXTURE_REMOTE" >/dev/null
elif command -v ffmpeg >/dev/null 2>&1; then
  ffmpeg -y -f lavfi -i testsrc=duration=20:size=1280x720:rate=60 -c:v libx264 -pix_fmt yuv420p -g 30 -movflags +faststart "$TMP_FIXTURE" >/dev/null 2>&1
  adb -s "$PHONE" push "$TMP_FIXTURE" "$FIXTURE_REMOTE" >/dev/null
else
  echo "FAIL: Neither LOCAL_FIXTURE nor ffmpeg is available to stage $FIXTURE_REMOTE" >&2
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
FIXTURE_URI="$(resolve_phone_uri "$FIXTURE_NAME")" || { echo "FAIL: MediaStore URI for $FIXTURE_NAME not resolved on $PHONE" >&2; exit 1; }
echo "FIXTURE_READY uri=$FIXTURE_URI"


# 1. Cold-Start Paused Frame Latch (autoplay=false) via proven MediaStore import path (zero autoload-park)
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" shell "run-as $PKG sh -c 'find files/layouts -mindepth 1 -delete 2>/dev/null || true'"
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$FIXTURE_URI" -t "video/mp4" \
  --es kinetix_import_uri "$FIXTURE_URI" \
  --ez kinetix_bsp_reset true \
  --es kinetix_debug_theme obsidian_pro \
  --es kinetix_debug_lower_deck timeline \
  --ez kinetix_autoplay false
sleep 2


pid="$(adb -s "$PHONE" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: $PKG not running on $PHONE" >&2; exit 1; }


LATCHED_PAUSED_OK=0
for _ in $(seq 1 20); do
  if adb -s "$PHONE" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*latched=true'; then
    LATCHED_PAUSED_OK=1
    break
  fi
  sleep 1
done
test "$LATCHED_PAUSED_OK" -eq 1 || { echo "FAIL: Cold-Start Paused Frame Latch timed out (20s) waiting for latched=true with autoplay=false" >&2; exit 1; }
adb -s "$PHONE" exec-out screencap -p > "$OUT_DIR/paused_latched_timeline.png"
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/paused_latch_logcat.txt"


# 2. Live GPU gizmo drag smoke with KinetixRecomp == 0
# Derive the gizmo BODY drag coordinates from the dumped composition rect instead of
# raw screen fractions: the gizmo anchor reticle sits at the clip center and the
# rotate-stem knob at top-center, both of which capture a naive center/quarter-screen
# swipe (ANCHOR drag compensates posX back to ~0; ROTATE_STEM leaves posX at 0).
adb -s "$PHONE" shell uiautomator dump /sdcard/window_dump.xml >/dev/null
gizmo_xml="$(adb -s "$PHONE" shell cat /sdcard/window_dump.xml)"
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
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell input swipe "$GX1" "$GY1" "$GX2" "$GY2" 350
sleep 1
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/gizmo_drag_logcat.txt"
adb -s "$PHONE" exec-out screencap -p > "$OUT_DIR/after_gizmo_drag.png"


# 3. Steady-state playback window (4s): med_fps >= 58.0, freezes == 0, KinetixRecomp == 0, StrictMode == 0
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$FIXTURE_URI" -t "video/mp4" \
  --es kinetix_import_uri "$FIXTURE_URI" \
  --ez kinetix_bsp_reset true \
  --es kinetix_debug_theme obsidian_pro \
  --es kinetix_debug_lower_deck timeline \
  --ez kinetix_autoplay true \
  --ez kinetix_debug_autoplay true
sleep 2
pid="$(adb -s "$PHONE" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: $PKG not running for steady-state playback" >&2; exit 1; }


LATCHED_PLAY_OK=0
for _ in $(seq 1 30); do
  if adb -s "$PHONE" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*latched=true'; then
    LATCHED_PLAY_OK=1
    break
  fi
  sleep 1
done
test "$LATCHED_PLAY_OK" -eq 1 || { echo "FAIL: Timed out (30s) waiting for latched=true during autoplay" >&2; exit 1; }
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/cold_play_logcat.txt"


adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --el kinetix_seek_us 0 --ez kinetix_autoplay true --ez kinetix_debug_autoplay true >/dev/null
sleep 1
# Warm-up gate: wait for steady playback (a fresh latched sample at >=50 fps) before
# opening the measurement window, so the 4 s window contains steady state only
# (decoder warm-up otherwise lands in the FPS median, HWUI tail and KinetixRecomp check).
adb -s "$PHONE" logcat -c
warm_ready=0
for _ in $(seq 1 20); do
  if adb -s "$PHONE" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*latched=true.*fps=([5-9][0-9]|[1-9][0-9]{2,})'; then
    warm_ready=1
    break
  fi
  sleep 0.5
done
test "$warm_ready" -eq 1 || echo "WARN: warm-up wait timed out (10s); measuring anyway" >&2
adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" reset >/dev/null
adb -s "$PHONE" logcat -c
sleep 4
adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" framestats > "$OUT_DIR/gfxinfo_framestats.txt"
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/steady_state_logcat.txt"


python3 - "$OUT_DIR/gfxinfo_framestats.txt" "$OUT_DIR/paused_latch_logcat.txt" "$OUT_DIR/gizmo_drag_logcat.txt" "$OUT_DIR/cold_play_logcat.txt" "$OUT_DIR/steady_state_logcat.txt" "$OUT_DIR/paused_latched_timeline.png" "$OUT_DIR/after_gizmo_drag.png" "$REPO_ROOT" << 'EOF'
import math, os, re, statistics, sys


gfx_text = open(sys.argv[1], encoding="utf-8", errors="replace").read()
paused_lines = open(sys.argv[2], encoding="utf-8", errors="replace").read().splitlines()
gizmo_lines = open(sys.argv[3], encoding="utf-8", errors="replace").read().splitlines()
cold_lines = open(sys.argv[4], encoding="utf-8", errors="replace").read().splitlines()
steady_lines = open(sys.argv[5], encoding="utf-8", errors="replace").read().splitlines()
paused_png, after_gizmo_png, repo_root = sys.argv[6], sys.argv[7], sys.argv[8]
sys.path.insert(0, os.path.join(repo_root, "scripts"))
from check_ui_screenshots import decode_png_stdlib
all_text = "\n".join(paused_lines + gizmo_lines + cold_lines + steady_lines)


assert "FATAL EXCEPTION" not in all_text, "Crash detected in logcat"
assert re.search(r"KinetixRenderView.*event=surfaceCreated", all_text), "Missing surfaceCreated telemetry"
commit_indices = [i for i, ln in enumerate(gizmo_lines) if re.search(r"KinetixWorkflow.*event=transform_commit", ln)]
assert commit_indices, "Missing transform_commit during Step 2 gizmo drag"
assert not re.search(r"KinetixRenderView.*event=surfaceDestroyed", "\n".join(gizmo_lines + steady_lines)), "Unexpected surfaceDestroyed during gizmo/steady-state"


commit_idx = commit_indices[0]
pre_commit_lines = gizmo_lines[:commit_idx]
gizmo_recomp = [ln for ln in pre_commit_lines if "KinetixRecomp" in ln and "scope=KinetixStudioApp" in ln]
assert not gizmo_recomp, f"KinetixStudioApp recomposed during live drag phase (pre-commit): {gizmo_recomp[:3]}"


steady_recomp = [ln for ln in steady_lines if "KinetixRecomp" in ln and "scope=" in ln]
assert not steady_recomp, f"Steady-state KinetixRecomp non-zero: {steady_recomp[:3]}"


fps_vals, render_ms = [], []
for ln in steady_lines:
    if "KinetixRenderStats" not in ln or "latched=true" not in ln:
        continue
    mf = re.search(r"fps=([0-9]+(?:\.[0-9]+)?)", ln)
    mm = re.search(r"frameMs=([0-9]+(?:\.[0-9]+)?)", ln)
    if mf: fps_vals.append(float(mf.group(1)))
    if mm: render_ms.append(float(mm.group(1)))


assert len(fps_vals) >= 5 and len(render_ms) >= 5, f"Insufficient latched KinetixRenderStats ({len(fps_vals)}/{len(render_ms)})"
med_fps = statistics.median(fps_vals)
assert med_fps >= 58.0, f"Median FPS {med_fps:.2f} < 58.0"
assert not [x for x in render_ms if x >= 33.0], "Render-thread freeze >= 33.0 ms detected"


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


assert saw_hdr and idx_f is not None, "dumpsys gfxinfo missing ---PROFILEDATA--- header"
# Steady-state HWUI bars (TASK-013A decision, recorded in RESULT-TASK-013A.md):
# the first 2 s after the seek-0 relaunch are decoder/UI warm-up (same reason the
# FPS series starts low), so they are excluded; afterwards p95 <= 33 ms (the
# 012C-established transient bar) and no frame >= 50 ms (3 vsyncs at 60 Hz = a
# genuine stall, unlike a 2-vsync 33.3 ms frame, which trivially exceeds 33.0).
hwui_frames.sort()
hwui_t0 = hwui_frames[0][0] if hwui_frames else 0
hwui_ms = [ms for s, ms in hwui_frames if (s - hwui_t0) >= 2_000_000_000]
assert len(hwui_ms) >= 30, f"Insufficient post-warmup HWUI frames ({len(hwui_ms)})"
hwui_sorted = sorted(hwui_ms)
hwui_p95 = hwui_sorted[int(0.95 * (len(hwui_sorted) - 1))]
hwui_stalls = [x for x in hwui_ms if x >= 50.0]
assert not hwui_stalls, f"HWUI framestats stall >= 50.0 ms detected: {hwui_stalls}"
assert hwui_p95 <= 33.0, f"HWUI p95 {hwui_p95:.2f} ms > 33.0 ms"


sm_io = re.compile(r"DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
for label, lines in (("paused", paused_lines), ("cold", cold_lines), ("steady", steady_lines)):
    block = "\n".join(lines)
    if sm_io.search(block) and "com.kinetix3d." in block:
        for i, ln in enumerate(lines):
            if sm_io.search(ln) and "com.kinetix3d." in "\n".join(lines[i:i + 8]):
                raise AssertionError(f"{label} StrictMode disk I/O (com.kinetix3d.*): {ln}")


pw, ph, prgb = decode_png_stdlib(paused_png)
aw, ah, argb = decode_png_stdlib(after_gizmo_png)
assert (pw, ph) == (aw, ah), f"SM-M366B screenshot size mismatch: {(pw, ph)} vs {(aw, ah)}"
vx0, vx1 = int(pw * 0.05), int(pw * 0.95)
vy0, vy1 = int(ph * 0.12), int(ph * 0.45)
lums = []
diff_sum = 0
diff_cnt = 0
for y in range(vy0, vy1, 2):
    row = y * pw * 3
    for x in range(vx0, vx1, 2):
        idx = row + x * 3
        r0, g0, b0 = prgb[idx], prgb[idx + 1], prgb[idx + 2]
        lums.append(0.2126 * r0 + 0.7152 * g0 + 0.0722 * b0)
        diff_sum += abs(r0 - argb[idx]) + abs(g0 - argb[idx + 1]) + abs(b0 - argb[idx + 2])
        diff_cnt += 3
vp_mean = sum(lums) / max(1, len(lums))
vp_std = math.sqrt(sum((v - vp_mean) ** 2 for v in lums) / max(1, len(lums)))
vp_diff = diff_sum / max(1, diff_cnt)
assert vp_std >= 5.0 and vp_mean > 2.0, f"paused_latched_timeline.png viewport crop is black/flat (mean={vp_mean:.2f}, std={vp_std:.2f})"
assert vp_diff > 1.0, f"Viewport crop did not visually displace after GPU gizmo drag (mean_abs_diff={vp_diff:.3f} <= 1.0)"


print(f"PASS: SM-M366B telemetry — paused_latch=true (vp_std={vp_std:.2f}), gizmo_vp_diff={vp_diff:.2f}, med_fps={med_fps:.2f}, KinetixRecomp=0, StrictMode=0")
EOF


total_pss_kb="$(adb -s "$PHONE" shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ && !found {print $3; found=1}' | tr -d '\r')"
test -n "$total_pss_kb" && test "$total_pss_kb" -lt "$MAX_PSS_KB" || { echo "FAIL: TOTAL PSS ${total_pss_kb:-unknown} KB >= ${MAX_PSS_KB} KB" >&2; exit 1; }


# 4. Fail-closed Gate E cleanup verification
adb -s "$PHONE" shell am force-stop "$PKG"
if [ -n "${FIXTURE_URI:-}" ]; then
  adb -s "$PHONE" shell "content delete --uri '$FIXTURE_URI'" >/dev/null 2>&1 || true
  FIXTURE_URI=""
fi
adb -s "$PHONE" shell rm -rf "$FIXTURE_MEDIA_DIR" "/sdcard/Android/data/$PKG/files/kinetix-test."*
adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 -delete 2>/dev/null || true'"
residual="$(adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 2>/dev/null | wc -l'" | tr -dc '0-9')"
test "${residual:-1}" = "0" || { echo "FAIL: Gate E residual files=$residual" >&2; exit 1; }


echo "PASS: TASK-013A SM-M366B smoke complete — TOTAL PSS=${total_pss_kb} KB (< 380 MB), Gate E residual=0, shots=$OUT_DIR"
