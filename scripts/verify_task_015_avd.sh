#!/usr/bin/env bash
set -euo pipefail


# Kinetix3D Studio — TASK-015 Static, Unit, Packaging, Lint & AVD Audio Parity Suite.
# Runs on remote build VM (ssh kinetix3d-tunnel); set SKIP_AVD=1 on headless VM runs.


ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"


OUT_DIR="${OUT_DIR:-$ROOT_DIR/build/verify_task_015_avd}"
mkdir -p "$OUT_DIR"
log() { echo "[$(date +%H:%M:%S)] $*"; }


# ---------------------------------------------------------------------------
# Gate 0: Protected-6 SHA-256 Pins (ad2f3f6), coreV100==14, ABI==4,
# God-File Caps, Dead-Wire Audit, Roborazzi 93/93 0-Diff & ktlint-1.8.0
# ---------------------------------------------------------------------------
log "GATE 0: Verifying Protected-6 SHA-256 pins (ad2f3f6), ABI==4, god-file caps, and ktlint-1.8.0..."
python3 - "$ROOT_DIR" "$OUT_DIR/gate0_static.json" <<'PY'
import hashlib
import json
import pathlib
import re
import sys


root = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])


PINNED_FILES = {
    "gradle/libs.versions.toml": "725aaac3b1df7c36fb8e4fc53bd2fc0e577daf94fe5e243052e0799d1ea215bb",
    "settings.gradle.kts": "a2edbdbb9b22084c016fdb62cbc4e085682be8478f7158927a8d6d00ceed9dcc",
    "app/src/main/AndroidManifest.xml": "c04faf45395bee98d89eee159bf3227fd846878be1ff8fd6818021c56f77ce9a",
    "core-model/src/main/kotlin/com/kinetix3d/model/ProjectState.kt": "2d3136490a5bc2b8a7dfbf5fd34baabd4c4f10872feba4d314ad6c4bd7b70b8a",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuad.kt": "53a9ddf26a99a3c7de655daa4df718711ba281510ffaa69bdda0ffaa5c58457e",
    "engine-render/src/main/kotlin/com/kinetix3d/render/FullscreenQuadEs3.kt": "1b3ce4ed8dcddc49af5dc4b6e57388a490479ec852cf6a6efcf808df0720623d",
}


errors = []
for rel, expected in PINNED_FILES.items():
    p = root / rel
    if not p.is_file():
        errors.append(f"Missing pinned file: {rel}")
        continue
    actual = hashlib.sha256(p.read_bytes()).hexdigest()
    if actual != expected:
        errors.append(f"SHA-256 drift in {rel}: actual={actual} expected={expected}")


schema_txt = (root / "core-model/src/main/kotlin/com/kinetix3d/model/KinetixOperatorSchema.kt").read_text(encoding="utf-8")
m_core = re.search(r"val coreV100:\s*List<KinetixOperatorSchema>\s*=\s*listOf\((.*?)\)", schema_txt, re.DOTALL)
core_items = [x.strip() for x in m_core.group(1).split(",") if x.strip()] if m_core else []
if len(core_items) != 14:
    errors.append(f"KinetixOperatorCatalog.coreV100.size={len(core_items)} != 14")


rust_txt = (root / "engine-media/rust/src/lib.rs").read_text(encoding="utf-8")
m_abi = re.search(r"const\s+KINETIX_AUDIO_ABI_VERSION:\s*jint\s*=\s*(\d+)\s*;", rust_txt)
abi_ver = int(m_abi.group(1)) if m_abi else -1
if abi_ver != 4:
    errors.append(f"KINETIX_AUDIO_ABI_VERSION={abi_ver} != 4")


sd_lines = len((root / "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDialogs.kt").read_text(encoding="utf-8").splitlines())
dag_lines = len((root / "engine-render/src/main/kotlin/com/kinetix3d/render/DagRenderExecutor.kt").read_text(encoding="utf-8").splitlines())
if sd_lines > 1500:
    errors.append(f"StudioDialogs.kt lines={sd_lines} > 1500")
if dag_lines > 1080:
    errors.append(f"DagRenderExecutor.kt lines={dag_lines} > 1080")


report = {
    "status": "PASS" if not errors else "FAIL",
    "pinned_files_verified": len(PINNED_FILES),
    "coreV100_size": len(core_items),
    "kinetix_audio_abi_version": abi_ver,
    "studio_dialogs_lines": sd_lines,
    "dag_render_executor_lines": dag_lines,
    "errors": errors,
}
out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
if errors:
    raise SystemExit(1)
PY


python3 "$ROOT_DIR/scripts/audit_dead_wires.py" --check-git-base main --json-out "$OUT_DIR/dead_wires.json" \
  | tee "$OUT_DIR/dead_wires.log"


# Verify 93/93 Roborazzi golden PNGs are 100% untouched
if [ -n "$(git diff --name-only main -- ui-studio/src/test/snapshots/images/ 2>/dev/null || true)" ]; then
  log "FAIL: Roborazzi golden PNGs must remain 0-diff in TASK-015"
  exit 1
fi


KTLINT_BIN="${KTLINT_BIN:-$HOME/.cache/check-on-phone/ktlint-1.8.0}"
if [ ! -x "$KTLINT_BIN" ]; then
  KTLINT_BIN="$(command -v ktlint-1.8.0 || command -v ktlint || true)"
fi
if [ -z "$KTLINT_BIN" ] || [ ! -x "$KTLINT_BIN" ]; then
  log "FAIL: Standalone ktlint-1.8.0 binary not found"
  exit 1
fi
"$KTLINT_BIN" --relative \
  "app/src/**/*.kt" \
  "core-evaluator/src/**/*.kt" \
  "core-model/src/**/*.kt" \
  "core-platform-api/src/**/*.kt" \
  "engine-ai/src/**/*.kt" \
  "engine-media/src/**/*.kt" \
  "engine-render/src/**/*.kt" \
  "ui-studio/src/**/*.kt" \
  2>&1 | tee "$OUT_DIR/ktlint.log"


# ---------------------------------------------------------------------------
# Gate 1: Rust cargo test (17/17) + Full 8-Module JVM Unit Tests + Roborazzi Verify
# ---------------------------------------------------------------------------
log "GATE 1: Running cargo test (17/17), 8-module JVM unit tests, Roborazzi verify, and :app:lintDebug..."
cargo test --manifest-path engine-media/rust/Cargo.toml 2>&1 | tee "$OUT_DIR/cargo_test.log"
grep -q "17 passed; 0 failed" "$OUT_DIR/cargo_test.log"


./gradlew --no-daemon \
  :core-model:test \
  :core-evaluator:test \
  :core-platform-api:testDebugUnitTest \
  :engine-ai:testDebugUnitTest \
  :engine-media:testDebugUnitTest \
  :engine-render:testDebugUnitTest \
  :ui-studio:testDebugUnitTest \
  :app:testDebugUnitTest \
  :ui-studio:verifyRoborazziDebug \
  :app:lintDebug \
  2>&1 | tee "$OUT_DIR/gradle_unit_tests.log"


python3 - "$ROOT_DIR" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET


root = pathlib.Path(sys.argv[1])


required_xmls = [
    "core-model/build/test-results/test/TEST-com.kinetix3d.model.OperatorCatalogTest.xml",
    "core-model/build/test-results/test/TEST-com.kinetix3d.model.ProjectStateTest.xml",
    "core-platform-api/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.platform.project.PortableProjectArchiveTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.ProxyCacheManagerTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.BeatDetectorTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.ThermalThrottlePolicyTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.StreamingMultiTrackMixerTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.AudioDuckingEnvelopeTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.StreamingMultiTrackDuckingTest.xml",
    # TASK-015 new suites
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.AudioTimeRemapResamplerTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.LufsLoudnessMeterTest.xml",
    "engine-media/build/test-results/testDebugUnitTest/TEST-com.kinetix3d.media.TrackBusEqFallbackParityTest.xml",
]


module_dirs = [
    "core-model/build/test-results/test",
    "core-evaluator/build/test-results/test",
    "core-platform-api/build/test-results/testDebugUnitTest",
    "engine-ai/build/test-results/testDebugUnitTest",
    "engine-media/build/test-results/testDebugUnitTest",
    "engine-render/build/test-results/testDebugUnitTest",
    "ui-studio/build/test-results/testDebugUnitTest",
    "app/build/test-results/testDebugUnitTest",
]


for rel in required_xmls:
    p = root / rel
    assert p.is_file(), f"Missing required JUnit XML: {rel}"
    suite = ET.parse(p).getroot()
    tests = int(suite.attrib.get("tests", "0"))
    failures = int(suite.attrib.get("failures", "0"))
    errors = int(suite.attrib.get("errors", "0"))
    assert tests > 0, f"Zero tests executed in {rel}"
    assert failures == 0 and errors == 0, f"Test failures in {rel}: failures={failures} errors={errors}"


total_tests = 0
non_roborazzi_tests = 0
engine_media_tests = 0
for mdir in module_dirs:
    d = root / mdir
    xmls = sorted(d.glob("TEST-*.xml")) if d.is_dir() else []
    assert xmls, f"No JUnit XMLs found in {mdir}"
    for x in xmls:
        s = ET.parse(x).getroot()
        assert int(s.attrib.get("failures", "0")) == 0 and int(s.attrib.get("errors", "0")) == 0, f"Failure in {x}"
        cnt = int(s.attrib.get("tests", "0"))
        total_tests += cnt
        if "Roborazzi" not in x.name:
            non_roborazzi_tests += cnt
        if mdir.startswith("engine-media/"):
            engine_media_tests += cnt


assert engine_media_tests >= 255, f":engine-media regression: {engine_media_tests} < 255"
assert non_roborazzi_tests >= 1887, f"8-module non-Roborazzi regression: {non_roborazzi_tests} < 1887"
assert total_tests >= 1993, f"Repo-wide total regression: {total_tests} < 1993"
print(
    f"JUNIT_XML_OK engine_media={engine_media_tests} (>=255) "
    f"non_roborazzi={non_roborazzi_tests} (>=1887) total={total_tests} (>=1993)"
)
PY


# ---------------------------------------------------------------------------
# Gate 2: APK/AAB + 16 KB ELF Alignment + :engine-media:assembleDebugAndroidTest
# ---------------------------------------------------------------------------
log "GATE 2: Building APK/AAB + 16 KB ELF check + engine-media androidTest APK..."
./gradlew --no-daemon \
  :app:assembleDebug \
  :app:assembleRelease \
  :app:bundleRelease \
  :engine-media:assembleDebugAndroidTest \
  -PkinetixAllowDebugSign=true \
  2>&1 | tee "$OUT_DIR/gradle_apk_aab.log"


python3 "$ROOT_DIR/scripts/verify_release_aab.py" \
  --json-out "$OUT_DIR/release_aab.json" \
  | tee "$OUT_DIR/release_aab.log"


# ---------------------------------------------------------------------------
# Gate 3: AVD Instrumentation (Task015AudioParityAndroidTest) + ffmpeg ebur128 + Spectral Proof
# ---------------------------------------------------------------------------
if [ "${SKIP_AVD:-0}" != "1" ]; then
  log "GATE 3: Running Task015AudioParityAndroidTest on API <= 36 AVD..."
  TEST_APK="$ROOT_DIR/engine-media/build/outputs/apk/androidTest/debug/engine-media-debug-androidTest.apk"
  TEST_PKG="com.kinetix3d.media.test"
  AVD_SERIAL=""
  AVD_LEASE_ID=""
  AVD_GATE_E_DONE=0
  cleanup_avd() {
    local rc=$?
    if [ "$AVD_GATE_E_DONE" -eq 1 ]; then return "$rc"; fi
    AVD_GATE_E_DONE=1
    if [ -n "${AVD_SERIAL:-}" ]; then
      adb -s "$AVD_SERIAL" shell "run-as $TEST_PKG sh -c 'rm -rf files/task015 files/task015_out'" >/dev/null 2>&1 || true
      adb -s "$AVD_SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
    fi
    if [ -n "${AVD_LEASE_ID:-}" ] && [ -x "$HOME/bin/resmgr" ]; then
      "$HOME/bin/resmgr" release "$AVD_LEASE_ID" >/dev/null 2>&1 || true
    fi
    if [ -n "${AVD_SERIAL:-}" ]; then
      local pm_out
      pm_out="$(adb -s "$AVD_SERIAL" shell pm list packages "$TEST_PKG" 2>/dev/null)" || {
        echo "ERROR: GATE_E_FAIL (adb pm list packages failed)" >&2
        return 1
      }
      if printf '%s\n' "$pm_out" | tr -d '\r' | grep -Fxq "package:${TEST_PKG}"; then
        log "GATE_E_FAIL: $TEST_PKG still installed on AVD"
        return 1
      fi
      log "GATE_E_PASS: AVD cleaned, $TEST_PKG uninstalled"
    fi
    return "$rc"
  }
  trap 'cleanup_avd; exit 130' INT
  trap 'cleanup_avd; exit 143' TERM
  trap cleanup_avd EXIT
  if [ -x "$HOME/bin/resmgr" ]; then
    AVD_LEASE_ID="$("$HOME/bin/resmgr" request --resource emulator --profile phone --task "TASK-015 Tier-2 AVD audio parity" 2>/dev/null || true)"
  fi


  AVD_SERIAL="$(adb devices | awk '/^emulator-[0-9]+\tdevice$/ && !seen {print $1; seen=1}' | tr -d '\r')"
  if [ -z "$AVD_SERIAL" ]; then
    log "FAIL: No running AVD emulator found (set SKIP_AVD=1 on headless VM)"
    exit 1
  fi
  AVD_SDK="$(adb -s "$AVD_SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
  if [ "${AVD_SDK:-99}" -gt 36 ]; then
    log "FAIL: AVD API level $AVD_SDK > 36"
    exit 1
  fi


  FIXTURE_MP4="$OUT_DIR/chirp_48k.mp4"
  EQ_FIXTURE_MP4="$OUT_DIR/eq_tone_48k.mp4"
  PULLED_DIR="$OUT_DIR/avd_wavs"
  rm -rf "$PULLED_DIR" && mkdir -p "$PULLED_DIR"


  ffmpeg -y -hide_banner -loglevel error -f lavfi \
    -i "aevalsrc=0.25*sin(2*PI*(300*t+350*t*t))|0.25*sin(2*PI*(300*t+350*t*t)):s=48000:d=3.0" \
    -c:a aac -b:a 192k "$FIXTURE_MP4"
  ffmpeg -y -hide_banner -loglevel error -f lavfi \
    -i "aevalsrc=0.15*sin(2*PI*120*t)+0.15*sin(2*PI*6000*t)|0.15*sin(2*PI*120*t)+0.15*sin(2*PI*6000*t):s=48000:d=3.0" \
    -c:a aac -b:a 192k "$EQ_FIXTURE_MP4"


  adb -s "$AVD_SERIAL" uninstall "$TEST_PKG" >/dev/null 2>&1 || true
  adb -s "$AVD_SERIAL" install -r -t "$TEST_APK"
  tar -cf - -C "$OUT_DIR" chirp_48k.mp4 eq_tone_48k.mp4 \
    | adb -s "$AVD_SERIAL" shell -T "run-as $TEST_PKG sh -c 'rm -rf files/task015 files/task015_out && mkdir -p files/task015 files/task015_out && tar -xf - -C files/task015'"


  adb -s "$AVD_SERIAL" shell am instrument -w \
    -e class com.kinetix3d.media.Task015AudioParityAndroidTest \
    "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner" \
    | tee "$OUT_DIR/avd_instrument.log"
  grep -qE "^OK \([1-9][0-9]* tests?\)" "$OUT_DIR/avd_instrument.log"


  adb -s "$AVD_SERIAL" exec-out "run-as $TEST_PKG sh -c 'tar -cf - -C files/task015_out . 2>/dev/null'" | tar -xf - -C "$PULLED_DIR"


  python3 - "$PULLED_DIR" "$OUT_DIR/avd_audio_verify.json" <<'PY'
import json
import math
import pathlib
import re
import struct
import subprocess
import sys
import wave


wav_dir = pathlib.Path(sys.argv[1])
out_json = pathlib.Path(sys.argv[2])


def read_wav_mono(path: pathlib.Path):
    with wave.open(str(path), "rb") as wf:
        sr, ch, n = wf.getframerate(), wf.getnchannels(), wf.getnframes()
        raw = wf.readframes(n)
    vals = struct.unpack(f"<{n * ch}h", raw)
    return sr, [vals[i * ch] / 32768.0 for i in range(n)]


def ebur128_integrated(path: pathlib.Path) -> float:
    proc = subprocess.run(
        ["ffmpeg", "-hide_banner", "-i", str(path), "-af", "ebur128=peak=true", "-f", "null", "-"],
        capture_output=True, text=True, check=True,
    )
    matches = re.findall(r"I:\s+(-?\d+(?:\.\d+)?)\s+LUFS", proc.stderr)
    assert matches, f"No ebur128 I: LUFS found for {path}"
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
    real = s1 - s2 * math.cos(w)
    imag = s2 * math.sin(w)
    return math.hypot(real, imag) / max(1, len(seg))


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


f_fwd_start = dominant_freq(fwd, sr_f, 0.3, 0.4)
f_fwd_end = dominant_freq(fwd, sr_f, 2.2, 0.4)
f_rev_start = dominant_freq(rev, sr_r, 0.3, 0.4)
f_rev_end = dominant_freq(rev, sr_r, 2.2, 0.4)
f_fwd_late = dominant_freq(fwd, sr_f, 2.3, 0.4)
f_fwd_early = dominant_freq(fwd, sr_f, 0.4, 0.4)
assert f_fwd_end > f_fwd_start * 2.0, f"forward chirp did not rise: {f_fwd_start} -> {f_fwd_end}"
assert f_rev_start > f_rev_end * 2.0, f"reversed chirp did not fall: {f_rev_start} -> {f_rev_end}"
assert abs(f_rev_start - f_fwd_late) <= 100.0, f"reversed_1x start mirror drift: {f_rev_start:.1f} vs {f_fwd_late:.1f}"
assert abs(f_rev_end - f_fwd_early) <= 100.0, f"reversed_1x end mirror drift: {f_rev_end:.1f} vs {f_fwd_early:.1f}"


for w in range(2, 27):
    seg = rev[int(w * 0.1 * sr_r):int((w + 1) * 0.1 * sr_r)]
    assert math.sqrt(sum(x * x for x in seg) / max(1, len(seg))) > 0.02, f"Reversed dropout at {w * 0.1:.1f}s"


ratio_2x = dominant_freq(f2x, sr_2, 0.4, 0.3) / max(1.0, dominant_freq(fwd, sr_f, 0.8, 0.6))
assert 1.85 <= ratio_2x <= 2.15, f"2x frequency ratio out of bounds: {ratio_2x}"


ratio_05x = dominant_freq(s05, sr_s, 0.8, 0.6) / max(1.0, dominant_freq(fwd, sr_f, 0.4, 0.3))
assert 0.42 <= ratio_05x <= 0.58, f"0.5x frequency ratio out of bounds: {ratio_05x}"


f_ramp_early = dominant_freq(ramp, sr_b, 0.2, 0.3)
f_ramp_late = dominant_freq(ramp, sr_b, 1.4, 0.3)
assert f_ramp_early < 500.0 and f_ramp_late > 2800.0 and f_ramp_late > f_ramp_early * 5.0, (
    f"ramp chirp failed sweep check: {f_ramp_early:.1f} -> {f_ramp_late:.1f}"
)


f_srev_early = dominant_freq(srev, sr_k, 0.2, 0.4)
f_srev_late = dominant_freq(srev, sr_k, 1.3, 0.4)
assert f_srev_early > f_srev_late * 1.8, f"seek_reversed did not descend: {f_srev_early} -> {f_srev_late}"


# NEW-01 proof: forward seek on already-open MediaCodec produces rising chirp (not wedged silence)
f_sfwd_early = dominant_freq(sfwd, sr_sf, 0.2, 0.3)
f_sfwd_late = dominant_freq(sfwd, sr_sf, 1.0, 0.3)
assert f_sfwd_late > f_sfwd_early * 1.3, f"seek_forward (NEW-01) failed: {f_sfwd_early} -> {f_sfwd_late}"


low_gain_db = 20.0 * math.log10(max(1e-9, goertzel_rms(eq_lufs, sr_el, 120.0)) / max(1e-9, goertzel_rms(eq_flat, sr_ef, 120.0)))
high_gain_db = 20.0 * math.log10(max(1e-9, goertzel_rms(eq_lufs, sr_el, 6000.0)) / max(1e-9, goertzel_rms(eq_flat, sr_ef, 6000.0)))
assert low_gain_db >= 3.5 and high_gain_db <= -3.5, f"EQ check failed: low={low_gain_db:+.2f} dB high={high_gain_db:+.2f} dB"


metrics = json.loads((wav_dir / "task015_metrics.json").read_text(encoding="utf-8"))
assert int(metrics["abi_version"]) == 4, f"abi_version={metrics.get('abi_version')} != 4"
assert float(metrics["seek_reversed_zero_peak"]) > 0.05, "seekToUs(0L) on reversed clip produced silence"
assert float(metrics["seek_forward_peak"]) > 0.05, "seekToUs(1s) on open forward clip wedged (NEW-01)"
ffmpeg_lufs = ebur128_integrated(wav_dir / "eq_lufs.wav")
meter_lufs = float(metrics["eq_lufs_integrated"])
lufs_err = abs(meter_lufs - ffmpeg_lufs)
assert lufs_err <= 0.5, f"LUFS mismatch: meter={meter_lufs:.2f} ffmpeg={ffmpeg_lufs:.2f} err={lufs_err:.2f}"


report = {
    "status": "PASS",
    "abi_version": 4,
    "fwd_hz": [round(f_fwd_start, 1), round(f_fwd_end, 1)],
    "rev_hz": [round(f_rev_start, 1), round(f_rev_end, 1)],
    "ratio_2x": round(ratio_2x, 3),
    "ratio_05x": round(ratio_05x, 3),
    "ramp_hz": [round(f_ramp_early, 1), round(f_ramp_late, 1)],
    "seek_rev_hz": [round(f_srev_early, 1), round(f_srev_late, 1)],
    "seek_fwd_hz": [round(f_sfwd_early, 1), round(f_sfwd_late, 1)],
    "eq_low_120hz_db": round(low_gain_db, 2),
    "eq_high_6khz_db": round(high_gain_db, 2),
    "meter_lufs": round(meter_lufs, 3),
    "ffmpeg_lufs": round(ffmpeg_lufs, 3),
    "lufs_err": round(lufs_err, 3),
}
out_json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
print(json.dumps(report, indent=2))
PY


  trap - EXIT INT TERM
  cleanup_avd
fi


log "VERIFY_TASK_015_AVD_PASS"
