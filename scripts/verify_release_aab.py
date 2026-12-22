#!/usr/bin/env python3
"""Fail-closed Release AAB & APK compliance verifier for Kinetix3D Studio (TASK-011A).

Stdlib Python 3 only. Verifies:
  - Release APK size < 35 MB and AAB arm64-v8a base payload < 30 MB
  - Per-archive >= 4 64-bit ELF .so binaries in BOTH APK and AAB with PT_LOAD p_align >= 16384,
    (p_align % 16384) == 0, and pt_load_count >= 1
  - Required native libraries libkinetix_audio.so and libfilament-jni.so present in BOTH APK and AAB
  - zipalign -c -P 16 4 on app-release.apk
  - Zero forbidden permissions (including uses-permission-sdk-23) in merged debug & release manifests
  - GLES 3.0 required, hardwareAccelerated=true, !largeHeap, android:debuggable != true on release
  - app/src/main/assets/OSS_NOTICES.txt packaged in BOTH APK and AAB with size >= 1024 bytes and
    required vendor attribution headers
  - Non-empty R8 mapping.txt present
"""

import argparse
import json
import os
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path


ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
MAX_APK_BYTES = 35 * 1024 * 1024
MAX_AAB_ARM64_BASE_BYTES = 30 * 1024 * 1024
MIN_ARCHIVE_ELF64_COUNT = 4
MIN_OSS_NOTICES_BYTES = 1024

REQUIRED_NATIVE_LIBS = (
    "libkinetix_audio.so",
    "libfilament-jni.so",
)

REQUIRED_OSS_TOKENS = (
    "Filament",
    "AndroidX",
    "Compose",
    "Media3",
    "kotlinx",
    "jni-sys-macros",
    "Apache License",
    "MIT License",
)

FORBIDDEN_PERMISSIONS = {
    # LAN-only P2P (TASK-062B, approved 2026-12-22): INTERNET and
    # ACCESS_NETWORK_STATE are permitted for local sockets/NSD; everything
    # else here stays strictly forbidden.
    "android.permission.CAMERA",
    "android.permission.RECORD_AUDIO",
    "android.permission.READ_EXTERNAL_STORAGE",
    "android.permission.READ_MEDIA_IMAGES",
    "android.permission.READ_MEDIA_VIDEO",
    "android.permission.READ_MEDIA_AUDIO",
    "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
    "android.permission.MANAGE_EXTERNAL_STORAGE",
}


def inspect_elf64_alignment(data: bytes) -> tuple[bool, int, int]:
    """Return (is_64bit_elf, pt_load_count, min_p_align)."""
    if len(data) < 64 or data[:4] != b"\x7fELF":
        return (False, 0, 0)
    ei_class = data[4]
    if ei_class != 2:  # ELFCLASS64
        return (False, 0, 0)
    e_phoff = struct.unpack_from("<Q", data, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 54)
    pt_load_count = 0
    min_align = None
    for idx in range(e_phnum):
        off = e_phoff + idx * e_phentsize
        if off + 56 > len(data):
            break
        p_type = struct.unpack_from("<I", data, off)[0]
        if p_type == 1:  # PT_LOAD
            pt_load_count += 1
            p_align = struct.unpack_from("<Q", data, off + 48)[0]
            min_align = p_align if min_align is None else min(min_align, p_align)
    return (True, pt_load_count, min_align or 0)


def check_archive_elfs(
    archive_path: Path,
    lib_prefix: str,
    require_stored: bool = False,
) -> tuple[int, list[str]]:
    errors: list[str] = []
    elf64_count = 0
    found_basenames: set[str] = set()
    with zipfile.ZipFile(archive_path, "r") as zf:
        for info in zf.infolist():
            name = info.filename
            if not (name.startswith(lib_prefix) and name.endswith(".so")):
                continue
            if require_stored and info.compress_type != zipfile.ZIP_STORED:
                errors.append(
                    f"{archive_path.name}:{name}: compress_type={info.compress_type} != ZIP_STORED "
                    "(uncompressed .so required for 16 KB page alignment)"
                )
            is64, pt_loads, min_align = inspect_elf64_alignment(zf.read(name))
            if not is64:
                continue
            elf64_count += 1
            found_basenames.add(Path(name).name)
            if pt_loads < 1:
                errors.append(f"{archive_path.name}:{name}: pt_load_count={pt_loads} < 1")
            if min_align < 16384 or (min_align % 16384) != 0:
                errors.append(
                    f"{archive_path.name}:{name}: p_align={min_align} must be >= 16384 and a multiple of 16384"
                )
    if elf64_count < MIN_ARCHIVE_ELF64_COUNT:
        errors.append(
            f"{archive_path.name}: expected >= {MIN_ARCHIVE_ELF64_COUNT} verified 64-bit .so files, got {elf64_count}"
        )
    for req_lib in REQUIRED_NATIVE_LIBS:
        if req_lib not in found_basenames:
            errors.append(f"{archive_path.name}: missing required 64-bit native library '{req_lib}'")
    return elf64_count, errors


def check_oss_notices(zf: zipfile.ZipFile, entry_name: str, archive_label: str) -> list[str]:
    errors: list[str] = []
    if entry_name not in zf.namelist():
        return [f"{archive_label} missing {entry_name}"]
    raw = zf.read(entry_name)
    if len(raw) < MIN_OSS_NOTICES_BYTES:
        errors.append(
            f"{archive_label} {entry_name} too small ({len(raw)} bytes < {MIN_OSS_NOTICES_BYTES})"
        )
    text = raw.decode("utf-8", errors="replace")
    missing_tokens = [tok for tok in REQUIRED_OSS_TOKENS if tok.lower() not in text.lower()]
    if missing_tokens:
        errors.append(f"{archive_label} {entry_name} missing required vendor attributions: {missing_tokens}")
    return errors


def check_manifest_xml(manifest_path: Path, is_release: bool) -> list[str]:
    errors: list[str] = []
    if not manifest_path.is_file():
        return [f"Missing merged manifest: {manifest_path}"]
    tree = ET.parse(manifest_path)
    root = tree.getroot()

    for tag in ("uses-permission", "uses-permission-sdk-23"):
        for elem in root.findall(tag):
            perm = elem.attrib.get(f"{ANDROID_NS}name", "")
            if perm in FORBIDDEN_PERMISSIONS:
                errors.append(f"{manifest_path.name}: forbidden {tag} '{perm}'")

    gles_ok = False
    for feat in root.findall("uses-feature"):
        ver = feat.attrib.get(f"{ANDROID_NS}glEsVersion", "").lower()
        req = feat.attrib.get(f"{ANDROID_NS}required", "true").lower()
        if ver == "0x00030000" and req == "true":
            gles_ok = True
    if not gles_ok:
        errors.append(f"{manifest_path.name}: missing required glEsVersion=0x00030000")

    app = root.find("application")
    if app is None:
        errors.append(f"{manifest_path.name}: missing <application>")
        return errors

    if app.attrib.get(f"{ANDROID_NS}hardwareAccelerated", "").lower() != "true":
        errors.append(f"{manifest_path.name}: android:hardwareAccelerated must be true")
    if app.attrib.get(f"{ANDROID_NS}largeHeap", "false").lower() == "true":
        errors.append(f"{manifest_path.name}: android:largeHeap must not be true")
    if is_release and app.attrib.get(f"{ANDROID_NS}debuggable", "false").lower() == "true":
        errors.append(f"{manifest_path.name}: release manifest must not be android:debuggable=true")
    if app.attrib.get(f"{ANDROID_NS}fullBackupContent", "") != "@xml/backup_rules":
        errors.append(f"{manifest_path.name}: missing android:fullBackupContent=@xml/backup_rules")
    if app.attrib.get(f"{ANDROID_NS}dataExtractionRules", "") != "@xml/data_extraction_rules":
        errors.append(f"{manifest_path.name}: missing android:dataExtractionRules=@xml/data_extraction_rules")

    return errors


def find_zipalign() -> str | None:
    found = shutil.which("zipalign")
    if found:
        return found
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        sdk_raw = os.environ.get(env_key, "").strip()
        if not sdk_raw:
            continue
        for candidate in sorted((Path(sdk_raw) / "build-tools").glob("*/zipalign"), reverse=True):
            if candidate.is_file():
                return str(candidate)
    return None


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Kinetix3D Studio release AAB and APK.")
    parser.add_argument("--apk", default="app/build/outputs/apk/release/app-release.apk")
    parser.add_argument("--aab", default="app/build/outputs/bundle/release/app-release.aab")
    parser.add_argument("--mapping", default="app/build/outputs/mapping/release/mapping.txt")
    parser.add_argument(
        "--debug-manifest",
        default="app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml",
    )
    parser.add_argument(
        "--release-manifest",
        default="app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml",
    )
    parser.add_argument("--json-out", default="")
    args = parser.parse_args()

    apk_path = Path(args.apk)
    aab_path = Path(args.aab)
    mapping_path = Path(args.mapping)
    errors: list[str] = []

    for label, p in (("APK", apk_path), ("AAB", aab_path), ("R8 mapping.txt", mapping_path)):
        if not p.is_file():
            errors.append(f"Missing {label}: {p}")

    apk_bytes = apk_path.stat().st_size if apk_path.is_file() else 0
    aab_bytes = aab_path.stat().st_size if aab_path.is_file() else 0
    mapping_bytes = mapping_path.stat().st_size if mapping_path.is_file() else 0
    aab_arm64_base_bytes = 0
    apk_elf64 = 0
    aab_elf64 = 0

    if apk_path.is_file():
        if apk_bytes >= MAX_APK_BYTES:
            errors.append(f"Release APK size {apk_bytes} >= {MAX_APK_BYTES} (35 MB budget)")
        with zipfile.ZipFile(apk_path, "r") as zf:
            errors.extend(check_oss_notices(zf, "assets/OSS_NOTICES.txt", "Release APK"))
        apk_elf64, elf_errs = check_archive_elfs(apk_path, "lib/", require_stored=True)
        errors.extend(elf_errs)
        zipalign_bin = find_zipalign()
        if not zipalign_bin:
            errors.append("zipalign not found on PATH or $ANDROID_HOME/build-tools/37.0.0")
        else:
            proc = subprocess.run(
                [zipalign_bin, "-c", "-P", "16", "4", str(apk_path)],
                capture_output=True,
                text=True,
                check=False,
            )
            if proc.returncode != 0:
                errors.append(f"zipalign -c -P 16 4 failed: {(proc.stdout + proc.stderr).strip()}")

    if aab_path.is_file():
        with zipfile.ZipFile(aab_path, "r") as zf:
            names = set(zf.namelist())
            if "base/manifest/AndroidManifest.xml" not in names:
                errors.append("Release AAB missing base/manifest/AndroidManifest.xml")
            errors.extend(check_oss_notices(zf, "base/assets/OSS_NOTICES.txt", "Release AAB"))
            for info in zf.infolist():
                fn = info.filename
                if fn.startswith("base/lib/") and not fn.startswith("base/lib/arm64-v8a/"):
                    continue
                if fn.startswith("BUNDLE-METADATA/com.android.tools.build.debugsymbols/"):
                    continue
                aab_arm64_base_bytes += info.compress_size
        if aab_arm64_base_bytes >= MAX_AAB_ARM64_BASE_BYTES:
            errors.append(
                f"AAB arm64-v8a base download estimate {aab_arm64_base_bytes} >= {MAX_AAB_ARM64_BASE_BYTES} (30 MB budget)"
            )
        aab_elf64, elf_errs = check_archive_elfs(aab_path, "base/lib/")
        errors.extend(elf_errs)

    if mapping_path.is_file() and mapping_bytes < 1024:
        errors.append(f"R8 mapping.txt suspiciously small ({mapping_bytes} bytes)")

    errors.extend(check_manifest_xml(Path(args.debug_manifest), is_release=False))
    errors.extend(check_manifest_xml(Path(args.release_manifest), is_release=True))

    report = {
        "status": "PASS" if not errors else "FAIL",
        "apk_bytes": apk_bytes,
        "aab_bytes": aab_bytes,
        "aab_arm64_base_bytes": aab_arm64_base_bytes,
        "apk_elf64_count": apk_elf64,
        "aab_elf64_count": aab_elf64,
        "mapping_bytes": mapping_bytes,
        "error_count": len(errors),
        "errors": errors,
    }
    if args.json_out:
        Path(args.json_out).parent.mkdir(parents=True, exist_ok=True)
        Path(args.json_out).write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, indent=2))
    return 0 if not errors else 1


if __name__ == "__main__":
    raise SystemExit(main())
