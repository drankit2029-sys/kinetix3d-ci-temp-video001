#!/usr/bin/env python3
"""Deterministic fuzz-corpus generator for TASK-046 Phase 4 soak/fuzz.

Pure Python 3 stdlib only (argparse, json, pathlib, struct, zipfile, zlib, os).

Outputs under <out-dir>:
  fixtures/valid_cube.glb        valid glTF 2.0 binary cube (POSITION VEC3 FLOAT x3)
  fuzz/corrupt_zip_*.kproj.zip    6 corrupt portable-project archives
  fuzz/malformed_media_*.mp4     3 malformed media payloads
"""

from __future__ import annotations

import argparse
import json
import pathlib
import struct
import zipfile
import zlib


def _pad4(data: bytes, fill: bytes) -> bytes:
    remainder = len(data) % 4
    return data if remainder == 0 else data + fill * (4 - remainder)


def build_valid_cube_glb() -> bytes:
    """Minimal glTF 2.0 binary: scene -> node -> mesh with one POSITION accessor."""
    vertices = struct.pack("<9f", 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0)
    assert len(vertices) == 36
    doc = {
        "asset": {"version": "2.0", "generator": "kinetix3d-fuzz-corpus"},
        "scene": 0,
        "scenes": [{"nodes": [0]}],
        "nodes": [{"mesh": 0}],
        "meshes": [{"primitives": [{"attributes": {"POSITION": 0}}]}],
        "accessors": [
            {
                "bufferView": 0,
                "componentType": 5126,  # FLOAT
                "count": 3,
                "type": "VEC3",
                "min": [0.0, 0.0, 0.0],
                "max": [1.0, 1.0, 0.0],
            }
        ],
        "bufferViews": [{"buffer": 0, "byteOffset": 0, "byteLength": len(vertices)}],
        "buffers": [{"byteLength": len(vertices)}],
    }
    json_chunk = _pad4(json.dumps(doc, separators=(",", ":")).encode("utf-8"), b" ")
    bin_chunk = _pad4(vertices, b"\x00")
    total = 12 + 8 + len(json_chunk) + 8 + len(bin_chunk)
    header = struct.pack("<III", 0x46546C67, 2, total)
    json_header = struct.pack("<II", len(json_chunk), 0x4E4F534A)
    bin_header = struct.pack("<II", len(bin_chunk), 0x004E4942)
    return header + json_header + json_chunk + bin_header + bin_chunk


def _zip_bytes(entries: list[tuple[str, bytes]]) -> bytes:
    import io

    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, payload in entries:
            archive.writestr(name, payload)
    return buf.getvalue()


def _deterministic_garbage(size: int, seed: int) -> bytes:
    """LCG-based deterministic pseudo-random non-MP4 payload (no random module)."""
    state = seed & 0x7FFFFFFF
    out = bytearray(size)
    for index in range(size):
        state = (state * 1103515245 + 12345) & 0x7FFFFFFF
        out[index] = (state >> 16) & 0xFF
    # Guarantee it is not parseable as an MP4 box header.
    out[0:4] = b"JUNK"
    out[4:8] = b"garb"
    return bytes(out)


def build_corrupt_zips() -> dict[str, bytes]:
    dummy_kproj = b'{"projectId":"fuzz","formatVersion":1}'
    valid_zip = _zip_bytes([("project.kproj", dummy_kproj)])
    return {
        "corrupt_zip_slip.kproj.zip": _zip_bytes(
            [("../../evil.txt", b"zip-slip"), ("project.kproj", dummy_kproj)]
        ),
        "corrupt_zip_bad_json.kproj.zip": _zip_bytes([("project.kproj", b"{not_valid_json!!!")]),
        "corrupt_zip_missing_kproj.kproj.zip": _zip_bytes([("readme.txt", b"no project here")]),
        "corrupt_zip_too_many_entries.kproj.zip": _zip_bytes(
            [(f"entry_{index:03d}.txt", b"x") for index in range(257)]
        ),
        "corrupt_zip_truncated.kproj.zip": valid_zip[: len(valid_zip) // 2],
        "corrupt_zip_zero_byte.kproj.zip": b"",
    }


def build_malformed_media(seed: int) -> dict[str, bytes]:
    ftyp = struct.pack(">I", 24) + b"ftyp" + b"isom" + b"\x00\x00\x02\x00" + b"isommp41"
    assert len(ftyp) == 24
    moov_header = struct.pack(">I", 0x1000) + b"moov" + b"\x00" * 8
    return {
        "malformed_media_zero_byte.mp4": b"",
        "malformed_media_truncated_moov.mp4": ftyp + moov_header,
        "malformed_media_garbage.mp4": _deterministic_garbage(4096, seed),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out-dir", required=True, help="directory to write the corpus into")
    parser.add_argument("--seed", type=int, default=46, help="deterministic payload seed (default 46)")
    args = parser.parse_args()

    out_dir = pathlib.Path(args.out_dir)
    fixtures_dir = out_dir / "fixtures"
    fuzz_dir = out_dir / "fuzz"
    fixtures_dir.mkdir(parents=True, exist_ok=True)
    fuzz_dir.mkdir(parents=True, exist_ok=True)

    glb = build_valid_cube_glb()
    assert glb[:4] == b"glTF" and struct.unpack("<I", glb[4:8])[0] == 2
    (fixtures_dir / "valid_cube.glb").write_bytes(glb)
    print(f"WROTE fixtures/valid_cube.glb bytes={len(glb)} crc32={zlib.crc32(glb)}")

    for name, payload in build_corrupt_zips().items():
        (fuzz_dir / name).write_bytes(payload)
        print(f"WROTE fuzz/{name} bytes={len(payload)}")

    for name, payload in build_malformed_media(args.seed).items():
        (fuzz_dir / name).write_bytes(payload)
        print(f"WROTE fuzz/{name} bytes={len(payload)}")

    print(f"CORPUS_READY dir={out_dir} seed={args.seed}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
