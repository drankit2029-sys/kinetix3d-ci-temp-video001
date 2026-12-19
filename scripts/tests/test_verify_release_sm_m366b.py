#!/usr/bin/env python3
"""TASK-047 WS-2: stdlib unittest suite for scripts/verify_release_sm_m366b.sh.

Runs on Oracle a1 without a phone: Gradle, verify_release_aab.py, dexdump, aapt2
and adb are mocked inside a temp worktree so every fail-closed branch is exercised.
"""

import os
import pathlib
import shutil
import subprocess
import tempfile
import textwrap
import unittest
import zipfile

REPO_ROOT = pathlib.Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "verify_release_sm_m366b.sh"

DEXDUMP_POSITIVE = textwrap.dedent(
    """\
    Processing 'classes.dex'...
    Opened 'classes.dex', DEX version '035'
    Class #0            -
      Class descriptor  : 'Lcom/kinetix3d/media/KinetixAudioNative;'
      Access flags      : 0x0001 (PUBLIC)
      Superclass        : 'Ljava/lang/Object;'
      #0              : (in Lcom/kinetix3d/media/KinetixAudioNative;)
        name          : 'abiVersion'
        type          : '()I'
        access        : 0x0101 (PUBLIC NATIVE)
        code          -
    Class #1            -
      Class descriptor  : 'Lcom/google/android/filament/Engine;'
      Access flags      : 0x0001 (PUBLIC)
    Class #2            -
      Class descriptor  : 'Lcom/kinetix3d/model/ProjectState$$serializer;'
      Access flags      : 0x0001 (PUBLIC)
    Class #3            -
      Class descriptor  : 'Lcom/kinetix3d/studio/ExportForegroundService;'
      Access flags      : 0x0001 (PUBLIC)
    Class #4            -
      Class descriptor  : 'Landroidx/media3/extractor/Extractor;'
      Access flags      : 0x0001 (PUBLIC)
    """
)

AAPT2_POSITIVE = textwrap.dedent(
    """\
    Package name=com.kinetix3d.studio id=0x7f
      type string id=0x7f0d
        resource 0x7f0d0001 string/export_notification_title: t=0x03 d=0x00000000 (s=0 r=0)
          (string8) "Kinetix3D Studio export"
    """
)

ADB_MOCK = textwrap.dedent(
    """\
    #!/usr/bin/env bash
    echo "$*" >> "$ADB_LOG"
    case "$*" in
      *"get-state"*) echo device ;;
      *"devices"*) printf 'List of devices attached\\nRZCY61Z8TPD\\tdevice\\n\\n' ;;
      *"getprop ro.product.model"*) echo SM-M366B ;;
      *"getprop ro.build.version.sdk"*) echo 37 ;;
      *"dumpsys power"*) echo "mWakefulness=Awake" ;;
      *"dumpsys window policy"*) echo "mShowingLockscreen=false" ;;
      *"dumpsys thermalservice"*) echo "Thermal Status: 0" ;;
      *"dumpsys battery"*) echo "temperature: 300" ;;
      *"install -r -d"*) echo "Success" ;;
      *"dumpsys package"*) echo "Package [com.kinetix3d.studio] (abc):" ;;
      *"pidof"*) echo 4242 ;;
      *"logcat -d"*) cat "${ADB_LOGCAT_FIXTURE:-/dev/null}" ;;
      *"dumpsys meminfo"*) echo "TOTAL PSS: 123456  TOTAL RSS: 200000" ;;
      *"am start"*) echo "Status: ok" ;;
      *"pm list packages"*) : ;;
      *) : ;;
    esac
    """
)


class VerifyReleaseSmM366bTest(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp(prefix="verify_release_sm_"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        (self.tmp / "scripts").mkdir(parents=True)
        self.script = self.tmp / "scripts" / "verify_release_sm_m366b.sh"
        shutil.copy2(SCRIPT, self.script)
        self.script.chmod(0o755)
        (self.tmp / "local.properties").write_text(
            f"sdk.dir={(self.tmp / 'android-sdk').as_posix()}\n", encoding="utf-8"
        )
        self.bt = self.tmp / "android-sdk" / "build-tools" / "99.0.0"
        self.bt.mkdir(parents=True)
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        self.fixtures = self.tmp / "fixtures"
        self.fixtures.mkdir()
        self.dexdump_d = self.fixtures / "dexdump_d.txt"
        self.dexdump_d.write_text(DEXDUMP_POSITIVE, encoding="utf-8")
        self.dexdump_f = self.fixtures / "dexdump_f.txt"
        self.dexdump_f.write_text("Opened 'classes.dex', DEX version '035'\n", encoding="utf-8")
        self.aapt2_out = self.fixtures / "aapt2.txt"
        self.aapt2_out.write_text(AAPT2_POSITIVE, encoding="utf-8")
        self.adb_log = self.tmp / "adb.log"
        self.adb_log.touch()
        self._write_exec(
            self.bin / "adb",
            ADB_MOCK,
        )
        self._write_exec(self.tmp / "gradlew", self._gradlew_mock())
        self._write_exec(
            self.tmp / "scripts" / "verify_release_aab.py",
            "#!/usr/bin/env python3\n"
            "import os\n"
            "import sys\n"
            "with open(os.environ['VERIFY_AAB_LOG'], 'a', encoding='utf-8') as fh:\n"
            "    fh.write(' '.join(sys.argv[1:]) + '\\n')\n"
            "raise SystemExit(0)\n",
        )
        self._write_exec(
            self.bt / "dexdump",
            "#!/usr/bin/env bash\ncase \"$1\" in\n  -d) cat \"$DEXDUMP_D_FIXTURE\" ;;\n  -f) cat \"$DEXDUMP_F_FIXTURE\" ;;\nesac\n",
        )
        self._write_exec(self.bt / "aapt2", "#!/usr/bin/env bash\ncat \"$AAPT2_FIXTURE\"\n")
        # Pre-built artifacts consumed by Stage 2 (the mocked Gradle does not build).
        apk = self.tmp / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
        apk.parent.mkdir(parents=True)
        with zipfile.ZipFile(apk, "w") as zf:
            zf.writestr("classes.dex", b"dex\n035\x00fake")
        aab = self.tmp / "app" / "build" / "outputs" / "bundle" / "release" / "app-release.aab"
        aab.parent.mkdir(parents=True)
        aab.write_bytes(b"fake-aab")
        mapping = self.tmp / "app" / "build" / "outputs" / "mapping" / "release" / "mapping.txt"
        mapping.parent.mkdir(parents=True)
        mapping.write_text("# r8 mapping\n" + "x" * 2048, encoding="utf-8")
        self.verify_aab_log = self.tmp / "verify_aab.log"
        self.gradle_log = self.tmp / "gradle.log"

    def _write_exec(self, path, content):
        path.write_text(content, encoding="utf-8")
        path.chmod(0o755)

    def _gradlew_mock(self):
        return "#!/usr/bin/env bash\necho \"$*\" >> \"$GRADLE_LOG\"\nexit 0\n"

    def env(self):
        env = dict(os.environ)
        for key in (
            "ANDROID_HOME",
            "ANDROID_SDK_ROOT",
            "ANDROID_NDK_HOME",
            "ANDROID_SERIAL",
            "KINETIX_KEYSTORE_PATH",
            "KINETIX_KEYSTORE_PASSWORD",
            "KINETIX_KEY_ALIAS",
            "KINETIX_KEY_PASSWORD",
            "SM_M366B_LOCK_HELD",
            "PRIMARY_SERIAL",
        ):
            env.pop(key, None)
        env.update(
            {
                "PATH": f"{self.bin}:{env.get('PATH', '')}",
                "GRADLE_LOG": str(self.gradle_log),
                "VERIFY_AAB_LOG": str(self.verify_aab_log),
                "DEXDUMP_D_FIXTURE": str(self.dexdump_d),
                "DEXDUMP_F_FIXTURE": str(self.dexdump_f),
                "AAPT2_FIXTURE": str(self.aapt2_out),
                "ADB_LOG": str(self.adb_log),
                "SM_M366B_LOCK_FILE": str(self.tmp / "phone.lease"),
                "KINETIX_GRADLE_LOCK": str(self.tmp / "gradle.lock"),
                "HOME": str(self.tmp / "home"),
            }
        )
        return env

    def run_script(self, *args, timeout=120):
        return subprocess.run(
            ["bash", str(self.script), *args],
            cwd=self.tmp,
            env=self.env(),
            capture_output=True,
            text=True,
            timeout=timeout,
        )

    # -- basic contract ---------------------------------------------------
    def test_shell_syntax(self):
        proc = subprocess.run(["bash", "-n", str(SCRIPT)], capture_output=True, text=True)
        self.assertEqual(proc.returncode, 0, proc.stderr)

    def test_help_documents_flags(self):
        proc = subprocess.run(["bash", str(SCRIPT), "--help"], capture_output=True, text=True)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        for flag in ("--play-release", "--allow-debug-sign", "--skip-device", "--keep-installed"):
            self.assertIn(flag, proc.stdout)

    # -- fail-closed modes -----------------------------------------------
    def test_play_release_without_signing_fails_closed(self):
        proc = self.run_script("--play-release", "--version-code", "2", "--version-name", "1.0.0")
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("FAIL", proc.stdout + proc.stderr)

    def test_play_release_missing_version_code_fails_closed(self):
        proc = self.run_script("--play-release", "--version-name", "1.0.0")
        self.assertNotEqual(proc.returncode, 0)

    def test_play_release_missing_version_name_fails_closed(self):
        proc = self.run_script("--play-release", "--version-code", "2")
        self.assertNotEqual(proc.returncode, 0)

    # -- static R8 verification ------------------------------------------
    def test_debug_sign_skip_device_passes_with_mocks(self):
        proc = self.run_script("--allow-debug-sign", "--skip-device")
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertIn("LOCAL_R8_SMOKE_ONLY", proc.stdout)
        self.assertIn("R8_LOG_STRIPPING_PASS", proc.stdout)
        self.assertIn("R8_ENTRY_POINTS_PASS", proc.stdout)
        self.assertIn("AAPT2_NOTIFICATION_STRINGS_PASS", proc.stdout)
        report = self.tmp / "build" / "verify_release_sm_m366b" / "release_smoke_report.json"
        self.assertTrue(report.is_file())
        self.assertIn('"status": "PASS"', report.read_text(encoding="utf-8"))
        gradle_args = self.gradle_log.read_text(encoding="utf-8")
        self.assertIn(":app:assembleRelease", gradle_args)
        self.assertIn(":app:bundleRelease", gradle_args)
        self.assertIn(":app:processDebugManifest", gradle_args)
        self.assertIn("-PkinetixAllowDebugSign=true", gradle_args)
        self.assertIn("-PversionCode=1", gradle_args)
        self.assertIn("-PversionName=1.0.0-r8smoke", gradle_args)
        self.assertIn("--json-out", self.verify_aab_log.read_text(encoding="utf-8"))

    def test_fails_closed_when_dexdump_missing(self):
        (self.bt / "dexdump").unlink()
        proc = self.run_script("--allow-debug-sign", "--skip-device")
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("dexdump", proc.stdout + proc.stderr)

    def test_fails_closed_when_aapt2_missing(self):
        (self.bt / "aapt2").unlink()
        proc = self.run_script("--allow-debug-sign", "--skip-device")
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("aapt2", proc.stdout + proc.stderr)

    def test_fails_on_r8_log_vd_call_site(self):
        self.dexdump_d.write_text(
            DEXDUMP_POSITIVE
            + "      0010: invoke-static {}, Landroid/util/Log;.d:(Ljava/lang/String;Ljava/lang/String;)I // method@1234\n",
            encoding="utf-8",
        )
        proc = self.run_script("--allow-debug-sign", "--skip-device")
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("Log.v/Log.d call site", proc.stdout)

    def test_fails_when_r8_entry_point_missing(self):
        self.dexdump_d.write_text(
            DEXDUMP_POSITIVE.replace("'Landroidx/media3/extractor/Extractor;'", "'Lcom/example/Stripped;'"),
            encoding="utf-8",
        )
        proc = self.run_script("--allow-debug-sign", "--skip-device")
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("Landroidx/media3/extractor/Extractor;", proc.stdout)

    def test_fails_when_notification_strings_shrunk_away(self):
        self.aapt2_out.write_text("Package name=com.kinetix3d.studio id=0x7f\n", encoding="utf-8")
        proc = self.run_script("--allow-debug-sign", "--skip-device")
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("export_notification_title", proc.stdout)

    # -- on-device Stage 3A with mocked adb -------------------------------
    def test_device_stage_orders_uninstall_install_and_cleans_up(self):
        proc = self.run_script("--allow-debug-sign")
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        calls = [line for line in self.adb_log.read_text(encoding="utf-8").splitlines() if line.strip()]

        def index_of(predicate):
            for index, line in enumerate(calls):
                if predicate(line):
                    return index
            return -1

        first_uninstall = index_of(lambda line: "uninstall com.kinetix3d.studio" in line)
        install = index_of(lambda line: "install -r -d" in line)
        cold_start = index_of(lambda line: "am start -W -n com.kinetix3d.studio/.MainActivity" in line)
        deep_link = index_of(lambda line: "https://kx3d.app/p/smoke" in line)
        force_stop = index_of(lambda line: "am force-stop com.kinetix3d.studio" in line)
        gate_e_pm = index_of(lambda line: "pm list packages com.kinetix3d.studio" in line)
        self.assertGreaterEqual(first_uninstall, 0)
        self.assertGreater(install, first_uninstall, calls)
        self.assertGreater(cold_start, install, calls)
        self.assertGreater(deep_link, cold_start, calls)
        self.assertGreater(force_stop, deep_link, calls)
        self.assertGreater(gate_e_pm, force_stop, calls)
        report = self.tmp / "build" / "verify_release_sm_m366b" / "release_smoke_report.json"
        self.assertIn('"status": "PASS"', report.read_text(encoding="utf-8"))
        self.assertIn('"pss_kb": 123456', report.read_text(encoding="utf-8"))

    def test_device_stage_keep_installed_skips_gate_e_uninstall(self):
        proc = self.run_script("--allow-debug-sign", "--keep-installed")
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        calls = [line for line in self.adb_log.read_text(encoding="utf-8").splitlines() if line.strip()]
        uninstalls = [line for line in calls if "uninstall com.kinetix3d.studio" in line]
        self.assertEqual(1, len(uninstalls), calls)
        self.assertFalse(any("pm list packages" in line for line in calls), calls)
        self.assertTrue(any("GATE_E_KEEP_INSTALLED" in line for line in proc.stdout.splitlines()))


if __name__ == "__main__":
    unittest.main()
