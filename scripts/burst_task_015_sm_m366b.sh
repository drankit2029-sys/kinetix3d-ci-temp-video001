#!/usr/bin/env bash
set -euo pipefail


# Kinetix3D Studio — TASK-015 Physical Hardware Burst on Samsung Galaxy M36 5G (SM-M366B, 8 GB RAM).
# Enforces Gate 0 (ad2f3f6 Protected-6), DECISION-013B-AUTONOMOUS-MERGE keyguard & thermal policy,
# Task015AudioParityAndroidTest on physical SM-M366B, ffmpeg ebur128 + spectral proof, and Gate E cleanup.


ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"


OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/burst_task_015_sm_m366b}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }


# Gate 0: Protected-6 SHA-256 (ad2f3f6) + coreV100==14 + ABI==4 + God-File Caps
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" <<'PY'
import hashlib, json, pathlib, re, sys
root = pathlib.Path(sys.argv[1])
PINNED = {
    "gradle/libs.versions.toml": "725aaac3b1df7c36fb8e4fc53bd2fc0e577daf94fe5e243052e0799d1ea215bb",
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
}
for rel, exp in PINNED.items():
    act = hashlib.sha256((root / rel).read_bytes()).hexdigest()
    assert act == exp, f"Protected-6 drift in {rel}: {act} != {exp}"
schema_txt = (root / "core-model/src/main/kotlin/com/kinetix3d/model/KinetixOperatorSchema.kt").read_text(encoding="utf-8")
m_core = re.search(r"val coreV100:\s*List<KinetixOperatorSchema>\s*=\s*listOf\((.*?)\)", schema_txt, re.DOTALL)
core_items = [x.strip() for x in m_core.group(1).split(",") if x.strip()] if m_core else []
assert len(core_items) == 14, f"KinetixOperatorCatalog.coreV100.size={len(core_items)} != 14"
rust_txt = (root / "engine-media/rust/src/lib.rs").read_text(encoding="utf-8")
assert re.search(r"const\s+KINETIX_AUDIO_ABI_VERSION:\s*jint\s*=\s*4\s*;", rust_txt), "ABI != 4"
sd_lines = len((root / "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt").read_text(encoding="utf-8").splitlines())
dag_lines = len((root / "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt").read_text(encoding="utf-8").splitlines())
assert sd_lines <= 1500 and dag_lines <= 1080, f"God-file cap exceeded: sd={sd_lines} dag={dag_lines}"
pathlib.Path(sys.argv[2]).write_text(json.dumps({"status": "PASS", "coreV100_size": len(core_items), "sd_lines": sd_lines, "dag_lines": dag_lines}, indent=2) + "\n")
print("GATE0_STATIC_PASS")
PY


# Verify prebuilt androidTest APK (or opt-in local build) BEFORE acquiring device lock
TEST_APK="$ROOT_DIR/engine-media/build/outputs/apk/androidTest/debug/engine-media-debug-androidTest.apk"
if [[ "${BUILD_TEST_APK:-0}" == "1" ]]; then
  ./gradlew --no-daemon :engine-media:assembleDebugAndroidTest 2>&1 | tee "$OUT_DIR/gradle_androidTest.log"
fi
test -f "$TEST_APK" || { echo "ERROR: APK_MISSING: $TEST_APK (build on VM first or pass BUILD_TEST_APK=1)" >&2; exit 2; }


PRIMARY_SERIAL="${PRIMARY_SERIAL:-${SM_M366B_SERIAL:-RZCY61Z8TPD}}"
TCPIP_FALLBACK="${TCPIP_FALLBACK:-100.82.141.117:5555}"


# Shared-device flock (aligned with burst_task_013b/c/d_sm_m366b.sh) + optional resmgr lease
if [ "${SM_M366B_LOCK_HELD:-0}" != "1" ]; then
  export SM_M366B_LOCK_HELD=1
  exec 9>>"${SM_M366B_LOCK_FILE:-/tmp/kinetix3d_phone_${PRIMARY_SERIAL}.lease}"
  flock -w 900 9 || { echo "ERROR: SM-M366B lock timeout" >&2; exit 2; }
fi
TEST_PKG="com.kinetix3d.media.test"
SERIAL=""
LEASE_ID=""
GATE_E_DONE=0
gate_e_cleanup() {
  local rc=$?
  if [ "$GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
  GATE_E_DONE=1
  if [ -n "${SERIAL:-}" ]; then
    adb -s "$SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task015 files/task015_out'" >/dev/null 2>&1 || true
    adb -s "$SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
  fi
  if [ -n "${LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
    "$HOME/bin/resmgr" release "$LEASE_ID" >/dev/null 2>&1 || true
  fi
  if [ -n "${SERIAL:-}" ]; then
    local pm_out
    pm_out="$(adb -s "$SERIAL" shell pm list packages "$TEST_PKG" 2>/dev/null)" || {
      echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
      return 1
    }
    if printf '%s\n' "$pm_out" | tr -d '\r' | grep -Fxq "package:${TEST_PKG}"; then
      log "GATE_E_FAIL: $TEST_PKG still installed"
      return 1
    fi
    log "GATE_E_PASS: SM-M366B cleaned, $TEST_PKG uninstalled"
  fi
  return "$rc"
}
trap 'gate_e_cleanup; exit 130' INT
trap 'gate_e_cleanup; exit 143' TERM
trap gate_e_cleanup EXIT
if [ -x "$HOME/bin/resmgr" ]; then
  LEASE_ID="$("$HOME/bin/resmgr" request --resource phone --need either --task "TASK-015 SM-M366B audio burst" 2>/dev/null || true)"
fi
resolve_device() {
  if [ -n "${ANDROID_SERIAL:-}" ]; then
    adb -s "$ANDROID_SERIAL" get-state >/dev/null 2>&1 || { log "FAIL: ANDROID_SERIAL unreachable"; exit 2; }
    SERIAL="$ANDROID_SERIAL"; return 0
  fi
  if adb devices | tr -d '\r' | awk -v s="$PRIMARY_SERIAL" 'NR>1 && $1==s && $2=="device" {found=1} END {exit !found}' \
     && adb -s "$PRIMARY_SERIAL" get-state >/dev/null 2>&1; then
    SERIAL="$PRIMARY_SERIAL"; return 0
  fi
  adb connect "$TCPIP_FALLBACK" >/dev/null 2>&1 || true
  if adb -s "$TCPIP_FALLBACK" get-state >/dev/null 2>&1; then
    SERIAL="$TCPIP_FALLBACK"; return 0
  fi
  log "PHONE_ABSENT: Neither USB ($PRIMARY_SERIAL) nor TCP/IP ($TCPIP_FALLBACK) reachable"
  exit 2
}
resolve_device
MODEL="$(adb -s "$SERIAL" shell getprop ro.product.model | tr -d '\r')"
log "Connected device: serial=$SERIAL model=$MODEL"
[[ "$MODEL" == "SM-M366B" ]] || { echo "ERROR: expected SM-M366B, got $MODEL" >&2; exit 2; }


# DECISION-013B-AUTONOMOUS-MERGE keyguard + Display-0 wakefulness + thermal guard (< 40.0 C)
check_device_preflight() {
  local phase="$1"
  local power_state window_policy th_out bat_temp
  power_state="$(adb -s "$SERIAL" shell dumpsys power 2>/dev/null | grep -E 'mWakefulness=' | head -n 1 || true)"
  window_policy="$(adb -s "$SERIAL" shell dumpsys window policy 2>/dev/null | tr -d '\r' || true)"
  if ! grep -q 'mWakefulness=Awake' <<< "$power_state" \
    || grep -qE 'Dozing|Asleep|Dreaming' <<< "$power_state" \
    || [ -z "$window_policy" ] \
    || grep -qE 'mShowingLockscreen=true|isKeyguardLocked=true|isKeyguardShowing=true|keyguardShowing=true|mDreamingLockscreen=true|isStatusBarKeyguard=true|mInputRestricted=true' <<< "$window_policy"; then
    echo "BLOCKED($phase): SM-M366B Display-0 asleep, empty policy, or keyguard locked — aborting" >&2
    exit 2
  fi
  th_out="$(adb -s "$SERIAL" shell dumpsys thermalservice 2>/dev/null | tr -d '\r' || true)"
  bat_temp="$(adb -s "$SERIAL" shell dumpsys battery 2>/dev/null | awk '/temperature:/ {print $2; exit}' | tr -dc '0-9')"
  python3 - "$phase" "$th_out" "${bat_temp:-999}" <<'PY'
import re, sys
phase, th, temp = sys.argv[1], sys.argv[2], int(sys.argv[3])
m_th = re.search(r"Thermal Status:\s*([A-Za-z0-9_]+)", th)
assert m_th, f"THERMAL_GUARD_FAIL({phase}): missing Thermal Status"
status = m_th.group(1).upper()
assert status in ("0", "1", "NONE", "LIGHT"), f"THERMAL_GUARD_FAIL({phase}): status={status}"
assert temp < 400, f"THERMAL_GUARD_FAIL({phase}): battery_temp={temp / 10.0:.1f}C >= 40.0C"
print(f"PREFLIGHT_PASS({phase}): Display-0=Awake keyguard=unlocked thermal={status} battery={temp / 10.0:.1f}C")
PY
}
check_device_preflight "pre_flight"


FIXTURE_MP4="$OUT_DIR/chirp_48k.mp4"
EQ_FIXTURE_MP4="$OUT_DIR/eq_tone_48k.mp4"
PULLED_DIR="$OUT_DIR/device_wavs"
rm -rf "$PULLED_DIR" && mkdir -p "$PULLED_DIR"


ffmpeg -y -hide_banner -loglevel error -f lavfi \
  -i "aevalsrc=0.25*sin(2*PI*(300*t+350*t*t))|0.25*sin(2*PI*(300*t+350*t*t)):s=48000:d=3.0" \
  -c:a aac -b:a 192k "$FIXTURE_MP4"
ffmpeg -y -hide_banner -loglevel error -f lavfi \
  -i "aevalsrc=0.15*sin(2*PI*120*t)+0.15*sin(2*PI*6000*t)|0.15*sin(2*PI*120*t)+0.15*sin(2*PI*6000*t):s=48000:d=3.0" \
  -c:a aac -b:a 192k "$EQ_FIXTURE_MP4"


# gate_e_cleanup trap armed immediately after resmgr lease acquisition above


adb -s "$SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" install -r -t "$TEST_APK"
tar -cf - -C "$OUT_DIR" chirp_48k.mp4 eq_tone_48k.mp4 \
  | adb -s "$SERIAL" shell -T "run-as $TEST_PKG sh -c 'rm -rf files/task015 files/task015_out && mkdir -p files/task015 files/task015_out && tar -xf - -C files/task015'"


adb -s "$SERIAL" shell am instrument -w \
  -e class com.kinetix3d.media.Task015AudioParityAndroidTest \
  "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
  | tee "$OUT_DIR/device_instrument.log"
grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/device_instrument.log"


adb -s "$SERIAL" exec-out "run-as $TEST_PKG sh -c 'tar -cf - -C files/task015_out . 2>/dev/null'" | tar -xf - -C "$PULLED_DIR"


python3 - "$PULLED_DIR" "$OUT_DIR/device_audio_verify.json" <<'PY'
import json, math, pathlib, re, struct, subprocess, sys, wave


wav_dir = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])


def read_wav_mono(path: pathlib.Path):
    with wave.open(str(path), "rb") as wf:
        sr, ch, n = wf.getframerate(), wf.getnchannels(), wf.getnframes()
        vals = struct.unpack(f"<{n * ch}h", wf.readframes(n))
    return sr, [vals[i * ch] / 32768.0 for i in range(n)]


def ebur128_integrated(path: pathlib.Path) -> float:
    proc = subprocess.run(
        ["ffmpeg", "-hide_banner", "-i", str(path), "-af", "ebur128=peak=true", "-f", "null", "-"],
        capture_output=True, text=True, check=True,
    )
    matches = re.findall(r"I:\s+(-?\d+(?:\.\d+)?)\s+LUFS", proc.stderr)
    assert matches, f"No ebur128 LUFS in ffmpeg output for {path}"
    return float(matches[-1])


def dominant_freq(samples, sr, start_s, dur_s):
    seg = samples[int(start_s * sr):int((start_s + dur_s) * sr)]
    return sum(1 for k in range(1, len(seg)) if seg[k - 1] <= 0.0 < seg[k]) / dur_s


def goertzel_rms(samples, sr, freq_hz, start_s=0.5, dur_s=2.0):
    seg = samples[int(start_s * sr):int((start_s + dur_s) * sr)]
    w = 2.0 * math.pi * freq_hz / sr
    coeff = 2.0 * math.cos(w)
    s1 = s2 = 0.0
    for x in seg:
        s0 = x + coeff * s1 - s2
        s2 = s1
        s1 = s0
    return math.hypot(s1 - s2 * math.cos(w), s2 * math.sin(w)) / max(1, len(seg))


sr_f, fwd = read_wav_mono(wav_dir / "forward_1x.wav")
sr_r, rev = read_wav_mono(wav_dir / "reversed_1x.wav")
sr_2, f2x = read_wav_mono(wav_dir / "forward_2x.wav")
sr_s, s05 = read_wav_mono(wav_dir / "slow_05x.wav")
sr_b, ramp = read_wav_mono(wav_dir / "ramp_bezier.wav")
sr_k, srev = read_wav_mono(wav_dir / "seek_reversed.wav")
sr_sf, sfwd = read_wav_mono(wav_dir / "seek_forward.wav")
sr_ef, eq_flat = read_wav_mono(wav_dir / "eq_flat.wav")
sr_el, eq_lufs = read_wav_mono(wav_dir / "eq_lufs.wav")
assert {sr_f, sr_r, sr_2, sr_s, sr_b, sr_k, sr_sf, sr_ef, sr_el} == {48000}


f_fwd_start, f_fwd_end = dominant_freq(fwd, sr_f, 0.3, 0.4), dominant_freq(fwd, sr_f, 2.2, 0.4)
f_rev_start, f_rev_end = dominant_freq(rev, sr_r, 0.3, 0.4), dominant_freq(rev, sr_r, 2.2, 0.4)
assert f_fwd_end > f_fwd_start * 2.0 and f_rev_start > f_rev_end * 2.0
assert abs(f_rev_start - dominant_freq(fwd, sr_f, 2.3, 0.4)) <= 100.0
assert abs(f_rev_end - dominant_freq(fwd, sr_f, 0.4, 0.4)) <= 100.0
for w in range(2, 27):
    seg = rev[int(w * 0.1 * sr_r):int((w + 1) * 0.1 * sr_r)]
    assert math.sqrt(sum(x * x for x in seg) / max(1, len(seg))) > 0.02, f"Dropout at {w * 0.1:.1f}s"


ratio_2x = dominant_freq(f2x, sr_2, 0.4, 0.3) / max(1.0, dominant_freq(fwd, sr_f, 0.8, 0.6))
assert 1.85 <= ratio_2x <= 2.15, f"2x ratio={ratio_2x}"
ratio_05x = dominant_freq(s05, sr_s, 0.8, 0.6) / max(1.0, dominant_freq(fwd, sr_f, 0.4, 0.3))
assert 0.42 <= ratio_05x <= 0.58, f"0.5x ratio={ratio_05x}"


f_ramp_early, f_ramp_late = dominant_freq(ramp, sr_b, 0.2, 0.3), dominant_freq(ramp, sr_b, 1.4, 0.3)
assert f_ramp_early < 500.0 and f_ramp_late > 2800.0 and f_ramp_late > f_ramp_early * 5.0
f_srev_early, f_srev_late = dominant_freq(srev, sr_k, 0.2, 0.4), dominant_freq(srev, sr_k, 1.3, 0.4)
assert f_srev_early > f_srev_late * 1.8
f_sfwd_early, f_sfwd_late = dominant_freq(sfwd, sr_sf, 0.2, 0.3), dominant_freq(sfwd, sr_sf, 1.0, 0.3)
assert f_sfwd_late > f_sfwd_early * 1.3, f"seek_forward (NEW-01) failed: {f_sfwd_early} -> {f_sfwd_late}"


low_gain_db = 20.0 * math.log10(max(1e-9, goertzel_rms(eq_lufs, sr_el, 120.0)) / max(1e-9, goertzel_rms(eq_flat, sr_ef, 120.0)))
high_gain_db = 20.0 * math.log10(max(1e-9, goertzel_rms(eq_lufs, sr_el, 6000.0)) / max(1e-9, goertzel_rms(eq_flat, sr_ef, 6000.0)))
assert low_gain_db >= 3.5 and high_gain_db <= -3.5


metrics = json.loads((wav_dir / "task015_metrics.json").read_text(encoding="utf-8"))
assert int(metrics["abi_version"]) == 4
assert float(metrics["seek_reversed_zero_peak"]) > 0.05
assert float(metrics["seek_forward_peak"]) > 0.05
peak_pss_kb = int(metrics["peak_pss_kb"])
assert 0 < peak_pss_kb < 389120, f"PSS exceeded 380 MB budget: {peak_pss_kb} KB"
ffmpeg_lufs = ebur128_integrated(wav_dir / "eq_lufs.wav")
meter_lufs = float(metrics["eq_lufs_integrated"])
assert abs(meter_lufs - ffmpeg_lufs) <= 0.5, f"LUFS mismatch: {meter_lufs} vs {ffmpeg_lufs}"


out_json.write_text(json.dumps({
    "status": "PASS",
    "abi_version": 4,
    "peak_pss_kb": peak_pss_kb,
    "ratio_2x": round(ratio_2x, 3),
    "ratio_05x": round(ratio_05x, 3),
    "ramp_hz": [round(f_ramp_early, 1), round(f_ramp_late, 1)],
    "seek_fwd_hz": [round(f_sfwd_early, 1), round(f_sfwd_late, 1)],
    "eq_low_120hz_db": round(low_gain_db, 2),
    "eq_high_6khz_db": round(high_gain_db, 2),
    "meter_lufs": round(meter_lufs, 3),
    "ffmpeg_lufs": round(ffmpeg_lufs, 3),
    "lufs_err": round(abs(meter_lufs - ffmpeg_lufs), 3),
}, indent=2) + "\n")
print("DEVICE_AUDIO_VERIFY_PASS")
PY


check_device_preflight "post_burst"
trap - EXIT INT TERM
gate_e_cleanup
log "BURST_TASK_015_SM_M366B_PASS"
