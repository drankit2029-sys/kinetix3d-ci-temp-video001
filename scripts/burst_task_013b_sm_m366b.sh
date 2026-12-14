#!/usr/bin/env bash
set -euo pipefail


REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
PHONE="${PHONE_SERIAL:-RZCY61Z8TPD}"
PKG="${APP_PKG:-com.kinetix3d.studio}"
ACTIVITY="$PKG/.MainActivity"
MAX_PSS_KB="${MAX_PSS_KB:-389120}" # 380 MB
OUT_DIR="${OUT_DIR:-/tmp/kinetix_task013b_sm_m366b}"
LEASE_FILE="/tmp/kinetix3d_phone_${PHONE}.lease"
LEASE_ID=""
LEASE_OUT=""


mkdir -p "$OUT_DIR"
exec 9>>"$LEASE_FILE"
flock -w 900 9 || { echo "FAIL: Another SM-M366B smoke lease is active" >&2; exit 1; }


# Optional phone lease (real resmgr CLI: request/status/release/heartbeat).
# A failed/queued request must never skip the gate below: the adb presence check
# and the Display-0/keyguard/thermal pre-flight still abort fail-closed.
PHONE_NEED="${PHONE_NEED:-either}"
if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_OUT="$("$HOME/bin/resmgr" request --resource phone --need "$PHONE_NEED" --task "TASK-013B Tier-3 SM-M366B smoke" --ttl-min 30 2>/dev/null || true)"
  LEASE_ID="$(printf '%s\n' "$LEASE_OUT" | sed -n 's/.*lease=\(lease-[0-9a-z]*\).*/\1/p' | head -n 1)"
fi


FIXTURE_MEDIA_DIR="/sdcard/Movies/KinetixTask013B"
FIXTURE_REMOTE="$FIXTURE_MEDIA_DIR/kinetix-test-013b.mp4"
FIXTURE_URI=""


cleanup_phone() {
  set +e
  adb -s "$PHONE" shell am force-stop "$PKG" >/dev/null 2>&1
  if [ -n "${FIXTURE_URI:-}" ]; then
    adb -s "$PHONE" shell "content delete --uri '$FIXTURE_URI'" >/dev/null 2>&1
  fi
  adb -s "$PHONE" shell rm -f "$FIXTURE_REMOTE" >/dev/null 2>&1
  adb -s "$PHONE" shell rm -rf "$FIXTURE_MEDIA_DIR" >/dev/null 2>&1
  rm -f /tmp/kinetix-test-013b.mp4 >/dev/null 2>&1
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true
  fi
}
trap cleanup_phone EXIT INT TERM


resolve_phone_uri() {
  local name="$1" row_id=""
  for _ in $(seq 1 15); do
    row_id="$(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null \
      | tr -d '\r' \
      | grep "$name" \
      | sed -n 's/.*_id=\([0-9][0-9]*\).*/\1/p' \
      | head -n 1 || true)"
    if [ -n "$row_id" ]; then
      printf 'content://media/external/video/media/%s\n' "$row_id"
      return 0
    fi
    sleep 1
  done
  return 1
}


find_sash_from_logcat() {
  local log_file="$1"
  python3 - "$log_file" << 'EOF'
import re, sys
text = open(sys.argv[1], encoding="utf-8", errors="replace").read()
m = None
for match in re.finditer(
    r"KinetixBspLayout[^\n]*event=layout[^\n]*splitId=([^\s]+)\s+axis=(HORIZONTAL|VERTICAL)\s+sashX=([0-9.]+)\s+sashY=([0-9.]+)\s+ratio=([0-9.]+)",
    text,
):
    m = match
assert m is not None, f"Missing KinetixBspLayout event=layout with sashX/sashY in {sys.argv[1]}"
sx, sy = int(round(float(m.group(3)))), int(round(float(m.group(4))))
print(f"{sx} {sy}")
EOF
}


adb devices | awk -v s="$PHONE" '$1==s && $2=="device" {ok=1} END{exit !ok}' || {
  echo "FAIL: SM-M366B ($PHONE) not connected" >&2
  exit 1
}


# Pre-flight: Display-0 awake, keyguard unlocked (full dumpsys window policy), battery < 40.0 C
POWER_STATE="$(adb -s "$PHONE" shell dumpsys power 2>/dev/null | grep -E 'mWakefulness=' | head -n 1 || true)"
WINDOW_POLICY="$(adb -s "$PHONE" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
if ! grep -q 'mWakefulness=Awake' <<< "$POWER_STATE" \
  || grep -qE 'Dozing|Asleep|Dreaming' <<< "$POWER_STATE" \
  || [ -z "$WINDOW_POLICY" ] \
  || grep -qE 'mShowingLockscreen=true|isKeyguardLocked=true|isKeyguardShowing=true|keyguardShowing=true|mDreamingLockscreen=true|isStatusBarKeyguard=true|mInputRestricted=true' <<< "$WINDOW_POLICY"; then
  echo "FAIL: SM-M366B Display-0 asleep, empty policy, or keyguard locked — aborting without touching Display 0" >&2
  exit 2
fi
temp_tenths="$(adb -s "$PHONE" shell dumpsys battery | awk '/temperature:/ {print $2; exit}' | tr -dc '0-9')"
test "${temp_tenths:-999}" -lt 400 || { echo "FAIL: Battery temp ${temp_tenths} >= 400 (40.0 C)" >&2; exit 1; }


# Query real display dimensions dynamically (never hardcode swipe offsets)
wm_wh="$(adb -s "$PHONE" shell wm size | awk '/Override size:|Physical size:/ {sz=$NF} END{print sz}' | tr -d '\r')"
screen_w="${wm_wh%%x*}"
screen_h="${wm_wh##*x}"
test -n "$screen_w" && test -n "$screen_h" || { echo "FAIL: Could not read SM-M366B wm size" >&2; exit 1; }
merge_end_y=$(( screen_h * 90 / 100 ))
split_x=$(( screen_w / 2 ))
split_y1=$(( screen_h * 30 / 100 ))
split_y2=$(( screen_h * 55 / 100 ))


# Generate deterministic 30s 720p H.264 MP4 fixture, push to /sdcard/Movies, scan MediaStore & resolve content:// URI
adb -s "$PHONE" shell mkdir -p "$FIXTURE_MEDIA_DIR"
adb -s "$PHONE" shell rm -f "$FIXTURE_REMOTE" >/dev/null 2>&1 || true
for stale_id in $(adb -s "$PHONE" shell "content query --uri 'content://media/external/video/media' --projection _id:_display_name" 2>/dev/null | tr -d '\r' | grep 'kinetix-test-013b.mp4' | sed -n 's/.*_id=\([0-9][0-9]*\).*/\1/p' || true); do
  adb -s "$PHONE" shell "content delete --uri 'content://media/external/video/media/$stale_id'" >/dev/null 2>&1 || true
done
if command -v ffmpeg >/dev/null 2>&1 && ffmpeg -y -f lavfi -i testsrc=duration=30:size=1280x720:rate=30 -c:v libx264 -pix_fmt yuv420p -movflags +faststart /tmp/kinetix-test-013b.mp4 >/dev/null 2>&1; then
  adb -s "$PHONE" push /tmp/kinetix-test-013b.mp4 "$FIXTURE_REMOTE" >/dev/null
else
  echo "FAIL: 30s 720p testsrc mp4 generation failed (MediaStore import needs a video fixture)" >&2
  exit 1
fi
if ! adb -s "$PHONE" shell content call --uri content://media/external/file --method scan_file --arg "$FIXTURE_REMOTE" >/dev/null 2>&1; then
  adb -s "$PHONE" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$FIXTURE_REMOTE" >/dev/null 2>&1 || true
fi
FIXTURE_URI="$(resolve_phone_uri kinetix-test-013b.mp4)" || { echo "FAIL: MediaStore URI for kinetix-test-013b.mp4 not resolved" >&2; exit 1; }
echo "FIXTURE_READY uri=$FIXTURE_URI"


adb -s "$PHONE" install -r -d "$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" shell "run-as $PKG sh -c 'find files/layouts -mindepth 1 -delete 2>/dev/null || true'"
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" \
  --grant-read-uri-permission -d "$FIXTURE_URI" -t "video/mp4" \
  --es kinetix_import_uri "$FIXTURE_URI" \
  --ez kinetix_autoplay true \
  --ez kinetix_debug_autoplay true \
  --ez kinetix_bsp_reset true
sleep 2


pid="$(adb -s "$PHONE" shell pidof -s "$PKG" | tr -d '\r')"
test -n "$pid" || { echo "FAIL: Process missing on SM-M366B" >&2; exit 1; }


# Fail-closed poll for first latched=true KinetixRenderStats frame (timeout 30s)
LATCHED_OK=0
for _ in $(seq 1 30); do
  if adb -s "$PHONE" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*latched=true'; then
    LATCHED_OK=1
    break
  fi
  sleep 1
done
test "$LATCHED_OK" -eq 1 || { echo "FAIL: Timed out (30s) waiting for KinetixRenderStats latched=true on $PHONE" >&2; exit 1; }
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/launch.log"


# 1. Capture standardized 7-pane shell + read initial sashX/sashY directly from KinetixBspLayout launch.log (avoids flaky uiautomator idle timeout under active 60fps playback)
adb -s "$PHONE" exec-out screencap -p > "$OUT_DIR/phone_default.png"
sash_xy="$(find_sash_from_logcat "$OUT_DIR/launch.log")"
sx="${sash_xy%% *}"
sy="${sash_xy##* }"


# 2. Smooth 1:1 sash drag on real GPU
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell input swipe "$sx" "$sy" "$sx" $(( sy + screen_h * 6 / 100 )) 350
sleep 1
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/sash_drag.log"


# 3. Read ACTUAL committed sashX/sashY directly from KinetixBspLayout sash_drag.log before Slide-to-Merge -> dynamic screen_h * 0.90
sash2_xy="$(find_sash_from_logcat "$OUT_DIR/sash_drag.log")"
sx2="${sash2_xy%% *}"
sy2="${sash2_xy##* }"


adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell input swipe "$sx2" "$sy2" "$sx2" "$merge_end_y" 450
sleep 1
adb -s "$PHONE" shell am start -n "$ACTIVITY" --ez kinetix_bsp_split_mode true
sleep 1
adb -s "$PHONE" exec-out screencap -p > "$OUT_DIR/phone_split_mode.png"
adb -s "$PHONE" shell input swipe "$split_x" "$split_y1" "$split_x" "$split_y2" 350
sleep 1
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/merge_split.log"


# 4. Steady-state GPU/FPS/framestats/PSS/StrictMode telemetry (resume playback after BSP gestures)
adb -s "$PHONE" logcat -c
adb -s "$PHONE" shell am start -W -n "$ACTIVITY" --el kinetix_seek_us 0 --ez kinetix_autoplay true --ez kinetix_debug_autoplay true >/dev/null
# Warm-up gate: wait for steady latched playback >= 50 fps (RenderThread.kt:738-744 logs fps= before latched=true)
warm_ready=0
for _ in $(seq 1 10); do
  if adb -s "$PHONE" logcat -d --pid="$pid" | grep -qE 'KinetixRenderStats.*fps=([5-9][0-9]|[1-9][0-9]{2,}).*latched=true'; then
    warm_ready=1
    break
  fi
  sleep 1
done
test "$warm_ready" -eq 1 || echo "WARN: warm-up wait timed out (10s); measuring anyway" >&2
adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" reset >/dev/null
adb -s "$PHONE" logcat -c
# 6 s active latched playback window yields ~360 vsyncs (~240 post-2s steady-state HWUI frames, well above >= 30 floor)
sleep 6
adb -s "$PHONE" logcat -d --pid="$pid" > "$OUT_DIR/steady.log"
adb -s "$PHONE" shell dumpsys gfxinfo "$PKG" framestats > "$OUT_DIR/gfxinfo.txt"


python3 - "$OUT_DIR/launch.log" "$OUT_DIR/sash_drag.log" "$OUT_DIR/merge_split.log" "$OUT_DIR/steady.log" "$OUT_DIR/gfxinfo.txt" << 'EOF'
import re, statistics, sys


launch_txt = open(sys.argv[1], encoding="utf-8", errors="replace").read()
sash_txt = open(sys.argv[2], encoding="utf-8", errors="replace").read()
ms_txt = open(sys.argv[3], encoding="utf-8", errors="replace").read()
steady_lines = open(sys.argv[4], encoding="utf-8", errors="replace").read().splitlines()
gfx_text = open(sys.argv[5], encoding="utf-8", errors="replace").read()
steady_txt = "\n".join(steady_lines)
all_text = "\n".join([launch_txt, sash_txt, ms_txt, steady_txt])


assert "FATAL EXCEPTION" not in all_text, "Crash detected on SM-M366B"
assert re.search(r"KinetixBspLayout.*event=ratio", sash_txt), "Missing sash drag event=ratio"
assert not re.search(r"KinetixRecomp.*scope=KinetixStudioApp", sash_txt), "KinetixStudioApp recomposed during sash drag"
assert re.search(r"KinetixBspLayout.*event=merge.*leaves=1", ms_txt), "Missing slide-to-merge leaves=1"
assert re.search(r"KinetixBspLayout.*event=split.*leaves=2", ms_txt), "Missing Split Mode drag leaves=2"
assert not [ln for ln in steady_lines if "KinetixRecomp" in ln and "scope=" in ln], "Steady-state KinetixRecomp non-zero"


surface_created = len(re.findall(r"KinetixRenderView.*event=surfaceCreated", all_text))
surface_destroyed = len(re.findall(r"KinetixRenderView.*event=surfaceDestroyed", steady_txt))
assert surface_created >= 1, f"Expected surfaceCreated >= 1, found {surface_created}"
assert surface_destroyed == 0, f"Unexpected surfaceDestroyed={surface_destroyed} during steady-state"


fps_vals, render_ms = [], []
for ln in steady_lines:
    if "KinetixRenderStats" in ln and "latched=true" in ln:
        mf = re.search(r"fps=([0-9]+(?:\.[0-9]+)?)", ln)
        mm = re.search(r"frameMs=([0-9]+(?:\.[0-9]+)?)", ln)
        if mf: fps_vals.append(float(mf.group(1)))
        if mm: render_ms.append(float(mm.group(1)))


assert len(fps_vals) >= 5, f"Insufficient latched KinetixRenderStats samples: {len(fps_vals)} < 5 (never fabricate FPS)"
med_fps = statistics.median(fps_vals)
assert med_fps >= 58.0, f"Median FPS {med_fps:.2f} < 58.0"
assert not [x for x in render_ms if x >= 33.0], f"Render freeze >= 33.0 ms: {[x for x in render_ms if x >= 33.0]}"


# Parse HWUI ---PROFILEDATA--- framestats via dynamic CSV header lookup (Android 12-16 compatible)
saw_hdr = in_prof = False
idx_f = idx_s = idx_e = None
hwui_frames = []
for ln in gfx_text.splitlines():
    if ln.strip() == "---PROFILEDATA---":
        saw_hdr = True
        in_prof = not in_prof
        continue
    if not in_prof:
        continue
    cols = [c.strip() for c in ln.rstrip(",").split(",")]
    if "Flags" in cols and "IntendedVsync" in cols and "FrameCompleted" in cols:
        idx_f = cols.index("Flags")
        idx_s = cols.index("IntendedVsync")
        idx_e = cols.index("FrameCompleted")
        continue
    if idx_f is not None and len(cols) > max(idx_f, idx_s, idx_e):
        try:
            f, s, e = int(cols[idx_f]), int(cols[idx_s]), int(cols[idx_e])
        except ValueError:
            continue
        if f == 0 and e > s > 0:
            hwui_frames.append((s, (e - s) / 1_000_000.0))


assert saw_hdr and idx_f is not None, "dumpsys gfxinfo missing ---PROFILEDATA--- header (Flags/IntendedVsync/FrameCompleted)"
assert hwui_frames, "No valid HWUI ---PROFILEDATA--- framestats rows parsed from gfxinfo.txt"
# Steady-state HWUI bar (aligned with TASK-013A proven gate): discard first 2 s warm-up frames,
# enforce p95 <= 33.0 ms and 0 stalls >= 50.0 ms, and log raw >= 33.0 ms count as diagnostic.
hwui_frames.sort()
hwui_t0 = hwui_frames[0][0]
hwui_ms = [ms for s, ms in hwui_frames if (s - hwui_t0) >= 2_000_000_000]
assert len(hwui_ms) >= 30, f"Too few post-warmup HWUI frames ({len(hwui_ms)} < 30)"
hwui_sorted = sorted(hwui_ms)
hwui_p95 = hwui_sorted[int(0.95 * (len(hwui_sorted) - 1))]
hwui_stalls = [x for x in hwui_ms if x >= 50.0]
hwui_over_33 = [x for x in hwui_ms if x >= 33.0]
assert not hwui_stalls, f"HWUI framestats stall >= 50.0 ms detected: {hwui_stalls}"
assert hwui_p95 <= 33.0, f"HWUI p95 {hwui_p95:.2f} ms > 33.0 ms"


sm_io = re.compile(r"DiskReadViolation|DiskWriteViolation", re.IGNORECASE)
for i, ln in enumerate(steady_lines):
    if sm_io.search(ln) and "com.kinetix3d." in "\n".join(steady_lines[i:i + 8]):
        raise AssertionError(f"StrictMode violation: {ln}")


print(
    f"PASS: SM-M366B hardware smoke — med_fps={med_fps:.2f} ({len(fps_vals)} samples), "
    f"hwui_frames={len(hwui_ms)} (p95={hwui_p95:.2f}ms, max={max(hwui_ms):.2f}ms, "
    f"over33_diag={len(hwui_over_33)}, stalls50=0), surfaceCreated={surface_created}, "
    f"surfaceDestroyed=0, KinetixRecomp=0, StrictMode=0."
)
EOF


total_pss_kb="$(adb -s "$PHONE" shell dumpsys meminfo "$PKG" | awk '/TOTAL PSS:/ && !found {print $3; found=1}' | tr -d '\r')"
test -n "$total_pss_kb" && test "$total_pss_kb" -lt "$MAX_PSS_KB" || { echo "FAIL: TOTAL PSS ${total_pss_kb:-unknown} KB >= ${MAX_PSS_KB} KB" >&2; exit 1; }


# 5. Fail-closed Gate E cleanup (app data + pushed MediaStore video fixture)
adb -s "$PHONE" shell am force-stop "$PKG"
adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 -delete 2>/dev/null || true'"
if [ -n "${FIXTURE_URI:-}" ]; then
  adb -s "$PHONE" shell "content delete --uri '$FIXTURE_URI'" >/dev/null 2>&1 || true
fi
adb -s "$PHONE" shell rm -f "$FIXTURE_REMOTE" >/dev/null 2>&1 || true
adb -s "$PHONE" shell rm -rf "$FIXTURE_MEDIA_DIR" >/dev/null 2>&1 || true
rm -f /tmp/kinetix-test-013b.mp4 >/dev/null 2>&1 || true
residual="$(adb -s "$PHONE" shell "run-as $PKG sh -c 'find cache files/projects files/layouts -mindepth 1 2>/dev/null | wc -l'" | tr -dc '0-9')"
test "${residual:-1}" = "0" || { echo "FAIL: Gate E residual files=$residual" >&2; exit 1; }


echo "PASS: TASK-013B SM-M366B smoke complete — TOTAL PSS=${total_pss_kb} KB (< 380 MB), Gate E residual=0, shots=$OUT_DIR"
