# Play Console Internal Testing & 7-Day Dogfooding Runbook

TASK-047 · Launch Pipeline v7.0 Phases 5 & 6 · Kinetix3D Studio (`com.kinetix3d.studio`)

This runbook is grounded in the verified repository state: `app/src/main/AndroidManifest.xml`
(zero `INTERNET`, `dataExtractionRules`/`fullBackupContent`, deep links at `AndroidManifest.xml:60-68`),
`app/build.gradle.kts` (signing, versioning, ABI gating), and `scripts/verify_release_aab.py`
(16 KB ELF alignment, size budgets, forbidden permissions, `OSS_NOTICES.txt`, R8 mapping).

Items marked **[OWNER]** need human action in Google Play Console or external hosting; they cannot be
done from the repository. The repo-side preparation is complete when `scripts/verify_release_sm_m366b.sh
--allow-debug-sign` passes on `SM-M366B` and `scripts/verify_wave.sh --wave 047` is green.

---

## 1. Upload Keystore & Play App Signing Key Distinction

### 1.1 Create the upload keystore (once, on a secure host)

```bash
keytool -genkeypair -v \
  -keystore "$HOME/.kinetix3d/upload-keystore.jks" \
  -alias kinetix-upload \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storepass "$(read -s -p 'store password: '; echo "$REPLY")"
```

Store the keystore **outside git** (the repo `.gitignore` already covers `*.keystore` and
`keystore.properties`) and back it up in two physically separate secure locations. Losing the
upload key is recoverable via Play Console key reset; leaking it is not.

### 1.2 Provide credentials to the release build

Either environment variables (preferred on CI/build hosts):

```bash
export KINETIX_KEYSTORE_PATH=/absolute/path/upload-keystore.jks
export KINETIX_KEYSTORE_PASSWORD=...
export KINETIX_KEY_ALIAS=kinetix-upload
export KINETIX_KEY_PASSWORD=...
```

or a gitignored repo-root `keystore.properties` (resolved against the `:app` project dir):

```properties
storeFile=../upload-keystore.jks
storePassword=...
keyAlias=kinetix-upload
keyPassword=...
```

`app/build.gradle.kts:18-35` reads env vars first, then `keystore.properties`, and
`verify_release_sm_m366b.sh --play-release` fails closed (`exit 2`) when neither is present.

### 1.3 Upload Key vs. Play App Signing Key

| Key | Who holds it | What it signs |
| --- | --- | --- |
| **Upload Key** | You (keystore above) | The AAB you upload to Play Console |
| **Play App Signing Key** | Google Play | The APKs/App Bundles delivered to users |

`https://kx3d.app/.well-known/assetlinks.json` **must** contain the **Play App Signing**
SHA-256 certificate fingerprint (Play Console → *App integrity → App signing*), **not** the upload
key fingerprint. Using the upload key fingerprint silently breaks App Links verification.

---

## 2. Versioning, Host Architecture & R8 Deobfuscation

### 2.1 Versioning scheme

- `-PversionCode=<N>`: monotonically increasing integer. Every upload (internal → closed → open →
  production) must be higher than the last. `1` is allowed only for the very first internal-track
  upload and only with `--allow-version-1`.
- `-PversionName=<X.Y.Z>`: SemVer user-visible name.

```bash
./scripts/verify_release_sm_m366b.sh --play-release --version-code 2 --version-name 1.0.0
```

### 2.2 Production AAB host requirement (`aarch64` vs `x86_64`)

`app/build.gradle.kts:50-51` gates the `armeabi-v7a` ABI on `isX86_64Host`, and
`app/build.gradle.kts:107-110` gates `debugSymbolLevel = "SYMBOL_TABLE"` on the same check.
Passing `-PkinetixReleaseAbis` on `aarch64` (`a1`) does **not** enable native debug symbols and does
**not** produce `native-debug-symbols.zip` under `BUNDLE-METADATA/com.android.tools.build.debugsymbols/`.

> **The production Play Console upload AAB MUST be built on an `x86_64` host** (unless
> `app/build.gradle.kts` is changed in a separate release-config wave). The `a1` build is for
> R8/static/on-device smoke verification only.

### 2.3 R8 `mapping.txt` / AAB deobfuscation

- Confirm the AAB embeds the mapping:
  `unzip -l app/build/outputs/bundle/release/app-release.aab | grep proguard.map`
  (expected: `BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map`).
- If Play needs an explicit upload, add `app/build/outputs/mapping/release/mapping.txt` in Play
  Console (*App bundle explorer → Downloads / Deobfuscation files*). Keep every mapping.txt per
  versionCode: R8 stack traces/ANRs from dogfooding are unreadable without the matching file.

### 2.4 v1.0.0 locale & copy scope

v1.0.0 Internal Testing targets **English (`en`) only**; full multi-locale string extraction in
`:ui-studio` is a post-v1.0 localization track. Remaining bare `"Kinetix3D Preset"` /
`"Kinetix3D preset link"` strings in `ui-studio/src/main/kotlin/com/kinetix3d/ui/PresetShareCardSheet.kt`
(lines 502, 508, 556) are intentionally deferred to a post-v1.0.0 copy-polish pass (outside the
TASK-047 `WAVE_MANIFEST`).

---

## 3. Internal Testing Opt-In & Tester Propagation [OWNER]

1. Play Console → *Testing → Internal testing* → **Create new release**.
2. Upload the production AAB (built on `x86_64`, §2.2), enter release notes.
3. Add tester lists under *Testers* (email lists or Google Groups), e.g. `dogfood@<domain>`.
4. Save → **Review release** → **Start rollout to Internal testing**.
5. Copy the **opt-in URL** and share it with testers; each tester must open it and accept.
6. Wait for tester-list propagation (can take minutes to hours) before starting the 7-day run
   (§8). Check the *Testers* tab shows the expected count.

---

## 4. `FOREGROUND_SERVICE_MEDIA_PROCESSING` Declaration [OWNER]

The manifest declares the foreground export service with
`android:foregroundServiceType="mediaProcessing"` (API 35+; masked below on older APIs), which Play
asks you to justify with a 30–60 s screen-recording demo.

Justification text (adapt as needed):

> Kinetix3D Studio renders video/3D exports entirely on-device. The `mediaProcessing`
> foreground service shows progress, a cancel action and a completion notification while the user
> keeps the app backgrounded. No media is uploaded; the app has no INTERNET permission.

Demo script (record on `SM-M366B`, ≤ 60 s):

1. Open Kinetix3D Studio, tap a project, select a clip via the System File Picker.
2. Tap **Export**, then press Home (background the app) within ~5 s.
3. Pull down the notification shade: show the persistent progress notification with **Cancel**.
4. Wait for completion: show the "Export complete · N frames" notification.
5. Open Gallery and show the exported MP4.

---

## 5. Data Safety, Privacy Policy & App Content Declarations [OWNER]

The release manifest has **zero `INTERNET`** permission (`FORBIDDEN_PERMISSIONS` in
`scripts/verify_release_aab.py`), so processing is 100% on-device.

- **Privacy policy URL**: host a public HTTPS page describing zero-network, on-device-only
  processing, local project/media storage, and the diagnostic-bundle/backup exclusions
  (`exports/`, `wal/`, `device_profile.pb`, `device_profile.key` are never backed up or
  transferred). Enter it in Play Console.
- **Data safety form**: *No data collected*; *No data shared with third parties*; all processing
  on-device.
- **App content declarations** (mandatory before Internal Testing release):
  - **IARC Content Rating** questionnaire.
  - **Target Audience** age-group selection.
  - **Ads Declaration**: "No ads".

---

## 6. Store Listing Graphics & Optional App Links [OWNER]

- `512×512` PNG app icon, `1024×500` feature graphic, phone/tablet screenshots (Play requires at
  least 2 phone screenshots).
- Optional future App Links verification: host
  `https://kx3d.app/.well-known/assetlinks.json` (Play App Signing SHA-256, §1.3) and add
  `android:autoVerify="true"` to the deep-link intent filter in `AndroidManifest.xml:60-68`.
  `AndroidManifest.xml` is a Protected-6 file: this requires explicit owner sign-off in a separate
  release-config wave.

---

## 7. Multi-Form-Factor & Pre-Launch Verification Matrix

| Surface / Device Class | Key Checks |
| --- | --- |
| **Compact Phone (`360dp` width, Portrait + Landscape)** | Bottom sheets, `PermissionGuideOverlay` scrollability (`1.3x+` font scale), no clipped controls |
| **Foldable (Unfolded + Tabletop / Hinge)** | Adaptive layout transitions, viewport continuity on posture change |
| **Tablet (`>= 600dp` / `>= 840dp`)** | Multi-pane studio workspace, inspector & timeline spacing, touch/stylus targets |
| **Desktop / Windowed (`Freeform` / ChromeOS / Android Desktop)** | Resizable window bounds, keyboard shortcuts, mouse/trackpad scroll & hover |
| **8 GB RAM Budget Phone (`SM-M366B`, SDK 37)** | `TOTAL PSS < 380 MB`, `battery_temp < 40.0°C`, Interactive Gate 3B (`libkinetix_audio.so`, `libfilament-jni.so`, `ProjectFileCodec.decode`, `ExportForegroundService`) |
| **Play Console Pre-Launch Report** | Zero crashes/ANRs across Firebase Test Lab robo-crawl devices, accessibility & layout warnings triaged |

---

## 8. 7-Day Real-World Dogfooding Pack on `SM-M366B`

Prereqs per day: phone at Display-0 Awake, keyguard unlocked, `battery_temp < 40.0°C`, thermal
status `0|1|NONE|LIGHT`, and the release APK installed from the internal track (R8-minified,
`--keep-installed` if installed by `verify_release_sm_m366b.sh`).

Each day record: `adb -s RZCY61Z8TPD shell dumpsys meminfo com.kinetix3d.studio | tr -d '\r' | awk
'/TOTAL PSS:/ {print $3; exit}'`, `adb -s RZCY61Z8TPD shell dumpsys thermalservice`, and
`adb -s RZCY61Z8TPD logcat -d > dayN_logcat.txt`.

| Day | Focus | Mandatory checks |
| --- | --- | --- |
| 1 | Baselines | Cold start; `TOTAL PSS < 380 MB`; import via System File Picker; create + save a project |
| 2 | Audio | Multi-clip audio import, waveform + DSP playback (`libkinetix_audio.so`, no `UnsatisfiedLinkError`) |
| 3 | 3D | Open/manipulate a GLB scene (`libfilament-jni.so`/gltfio), 60 fps viewport |
| 4 | Editing | Timeline trims, FX stack, text/inspector edits; thermal + PSS samples during edits |
| 5 | Persistence | Save → force-stop → relaunch → reload (`ProjectFileCodec.decode` protobuf round-trip) |
| 6 | Export | Backgrounded foreground export: notification title/channel/progress/cancel, completion notification, MP4 in Gallery (`ExportForegroundService`, Media3 `Extractor`) |
| 7 | Stress | Long export + repeated save/reload; final full PSS/thermal/logcat audit |

### Go/No-Go exit criteria (all must hold before promoting to Closed/Open Testing)

- `0` fatal crashes (`FATAL EXCEPTION`) across the 7 days' logcats.
- `0` ANRs (`ANR in com.kinetix3d.studio`).
- `0` data-loss or corrupt-archive events (project save/reload round-trip always intact).
- `TOTAL PSS < 380 MB` on every sample during normal use.
- `battery_temp < 40.0°C` (thermal status never `2+`/`MODERATE+` sustained).
- `100%` export completion for every export started (or graceful cancel only when user-initiated).

Any failure: file it, attach `mapping.txt` for the exact versionCode, retest, and do not promote.
