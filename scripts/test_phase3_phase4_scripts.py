#!/usr/bin/env python3
"""TASK-046 WS-2 unit tests: fuzz-corpus generator + phone harness shell syntax.

Runs on the Oracle a1 build host without a phone or Gradle:
  python3 -m unittest scripts/test_phase3_phase4_scripts.py
"""

from __future__ import annotations

import pathlib
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
GENERATOR = ROOT / "scripts" / "generate_fuzz_corpus.py"
PHASE3 = ROOT / "scripts" / "run_phase3_e2e_cuj_sm_m366b.sh"
PHASE4 = ROOT / "scripts" / "run_phase4_soak_and_fuzz_sm_m366b.sh"
BURST = ROOT / "scripts" / "burst_sm_m366b.sh"


class FuzzCorpusTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls._tmp = tempfile.TemporaryDirectory()
        cls.out = pathlib.Path(cls._tmp.name)
        subprocess.run(
            [sys.executable, str(GENERATOR), "--out-dir", str(cls.out)],
            check=True,
            capture_output=True,
            text=True,
        )

    @classmethod
    def tearDownClass(cls) -> None:
        cls._tmp.cleanup()

    def test_valid_cube_glb_header_and_version(self) -> None:
        data = (self.out / "fixtures" / "valid_cube.glb").read_bytes()
        self.assertTrue(data.startswith(b"glTF"))
        magic, version, length = struct.unpack("<III", data[:12])
        self.assertEqual(0x46546C67, magic)
        self.assertEqual(2, version)
        self.assertEqual(len(data), length)
        json_len, json_type = struct.unpack("<II", data[12:20])
        self.assertEqual(0x4E4F534A, json_type)
        self.assertEqual(0, json_len % 4)
        bin_offset = 20 + json_len
        bin_len, bin_type = struct.unpack("<II", data[bin_offset : bin_offset + 8])
        self.assertEqual(0x004E4942, bin_type)
        self.assertEqual(36, bin_len)
        self.assertEqual(len(data), bin_offset + 8 + bin_len)

    def test_corrupt_zip_set(self) -> None:
        fuzz = self.out / "fuzz"
        names = sorted(p.name for p in fuzz.glob("corrupt_zip_*.kproj.zip"))
        self.assertEqual(6, len(names))
        with zipfile.ZipFile(fuzz / "corrupt_zip_slip.kproj.zip") as archive:
            self.assertIn("../../evil.txt", archive.namelist())
        with zipfile.ZipFile(fuzz / "corrupt_zip_bad_json.kproj.zip") as archive:
            self.assertIn(b"{not_valid_json!!!", archive.read("project.kproj"))
        with zipfile.ZipFile(fuzz / "corrupt_zip_missing_kproj.kproj.zip") as archive:
            self.assertNotIn("project.kproj", archive.namelist())
        with zipfile.ZipFile(fuzz / "corrupt_zip_too_many_entries.kproj.zip") as archive:
            self.assertEqual(257, len(archive.namelist()))
        self.assertEqual(0, (fuzz / "corrupt_zip_zero_byte.kproj.zip").stat().st_size)
        truncated = (fuzz / "corrupt_zip_truncated.kproj.zip").read_bytes()
        self.assertGreater(len(truncated), 0)
        # Truncated at 50%: the central directory is gone, so it must not open.
        with self.assertRaises(zipfile.BadZipFile):
            zipfile.ZipFile(__import__("io").BytesIO(truncated)).namelist()

    def test_malformed_media_set(self) -> None:
        fuzz = self.out / "fuzz"
        names = sorted(p.name for p in fuzz.glob("malformed_media_*.mp4"))
        self.assertEqual(3, len(names))
        self.assertEqual(0, (fuzz / "malformed_media_zero_byte.mp4").stat().st_size)
        truncated = (fuzz / "malformed_media_truncated_moov.mp4").read_bytes()
        self.assertEqual(b"ftyp", truncated[4:8])
        self.assertEqual(24, struct.unpack(">I", truncated[:4])[0])
        self.assertEqual(b"moov", truncated[28:32])
        self.assertGreater(struct.unpack(">I", truncated[24:28])[0], len(truncated) - 24)
        garbage = (fuzz / "malformed_media_garbage.mp4").read_bytes()
        self.assertEqual(4096, len(garbage))
        self.assertNotEqual(b"ftyp", garbage[4:8])

    def test_generator_is_deterministic(self) -> None:
        with tempfile.TemporaryDirectory() as other:
            subprocess.run(
                [sys.executable, str(GENERATOR), "--out-dir", other],
                check=True,
                capture_output=True,
                text=True,
            )
            for rel in ("fixtures/valid_cube.glb", "fuzz/malformed_media_garbage.mp4"):
                self.assertEqual(
                    (self.out / rel).read_bytes(),
                    (pathlib.Path(other) / rel).read_bytes(),
                    rel,
                )


class HarnessShellTest(unittest.TestCase):
    def test_bash_syntax(self) -> None:
        for script in (BURST, PHASE3, PHASE4):
            subprocess.run(["bash", "-n", str(script)], check=True)

    def test_help_exits_zero(self) -> None:
        for script in (BURST, PHASE3, PHASE4):
            result = subprocess.run(["bash", str(script), "--help"], capture_output=True, text=True)
            self.assertEqual(0, result.returncode, f"{script}: {result.stderr}")

    def test_phase4_rejects_out_of_range_duration(self) -> None:
        for minutes in ("14", "31", "abc"):
            result = subprocess.run(
                ["bash", str(PHASE4), "--duration-min", minutes],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(0, result.returncode, minutes)


if __name__ == "__main__":
    unittest.main()
