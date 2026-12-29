#!/usr/bin/env python3
"""Exact-byte APK delta. Reuse only hash-identical compressed ZIP payloads.
The APK is NOT repacked or resigned; the reconstructed SHA256 must match CI.
Python standard library only. create: old new dir; apply: old new [dir].
"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import sys
import tempfile
import zipfile

BLOCK = 1024 * 1024


def copy_range(source, pos, length, target=None, digest=None):
    source.seek(pos)
    while length:
        data = source.read(min(length, BLOCK))
        if not data:
            raise ValueError("Unexpected end of file")
        if target is not None:
            target.write(data)
        if digest is not None:
            digest.update(data)
        length -= len(data)


def file_sha(path):
    d = hashlib.sha256()
    with open(path, "rb") as f:
        copy_range(f, 0, path.stat().st_size, digest=d)
    return d.hexdigest()


def range_sha(f, pos, size):
    d = hashlib.sha256()
    copy_range(f, pos, size, digest=d)
    return d.digest()


def data_pos(f, info):
    f.seek(info.header_offset)
    header = f.read(30)
    fields = struct.unpack("<IHHHHHIIIHH", header)
    if fields[0] != 0x04034b50:
        raise ValueError("Invalid APK local ZIP header")
    return info.header_offset + 30 + fields[-2] + fields[-1]


def create(old, new, folder):
    folder.mkdir(parents=True, exist_ok=False)
    nsize = new.stat().st_size
    parts, reused = [], 0
    with zipfile.ZipFile(old) as oz, zipfile.ZipFile(new) as nz, old.open("rb") as of, new.open("rb") as nf, (folder / "payload.bin").open("wb") as payload:
        old_entries = {i.filename: i for i in oz.infolist()}
        if len(old_entries) != len(oz.infolist()):
            raise ValueError("Duplicate names in base APK")
        if len({i.filename for i in nz.infolist()}) != len(nz.infolist()):
            raise ValueError("Duplicate names in target APK")
        cursor = 0

        def literal(start, n):
            if n:
                offset = payload.tell()
                copy_range(nf, start, n, target=payload)
                parts.append(["data", offset, n])

        for info in sorted(nz.infolist(), key=lambda e: e.header_offset):
            prior = old_entries.get(info.filename)
            size = info.compress_size
            if not prior or not size or prior.compress_size != size or prior.compress_type != info.compress_type or prior.CRC != info.CRC:
                continue
            op, np = data_pos(of, prior), data_pos(nf, info)
            if np < cursor or np + size > nsize or op + size > old.stat().st_size:
                raise ValueError("Invalid entry boundaries")
            if range_sha(of, op, size) != range_sha(nf, np, size):
                continue
            literal(cursor, np - cursor)
            parts.append(["base", op, size])
            cursor = np + size
            reused += size
        literal(cursor, nsize - cursor)
    manifest = {
        "format": "honor-apk-delta-1", "base_size": old.stat().st_size, "base_sha256": file_sha(old),
        "target_size": nsize, "target_sha256": file_sha(new),
        "payload_size": (folder / "payload.bin").stat().st_size,
        "payload_sha256": file_sha(folder / "payload.bin"), "parts": parts,
    }
    (folder / "manifest.json").write_text(json.dumps(manifest, separators=(",", ":")), encoding="utf-8")
    shutil.copyfile(Path(__file__), folder / "apply_apk_patch.py")
    print(f"Reused {reused:,}/{nsize:,} bytes; literal payload {manifest['payload_size']:,} bytes")
    print(f"Base SHA256: {manifest['base_sha256']}\nTarget SHA256: {manifest['target_sha256']}")


def apply(old, new, folder):
    m = json.loads((folder / "manifest.json").read_text(encoding="utf-8"))
    if m.get("format") != "honor-apk-delta-1":
        raise ValueError("Unsupported patch format")
    if not old.is_file() or old.stat().st_size != m["base_size"] or file_sha(old) != m["base_sha256"]:
        raise ValueError("Base APK does not match the exact 0.7.2 build; do not continue")
    payload = folder / "payload.bin"
    if payload.stat().st_size != m["payload_size"] or file_sha(payload) != m["payload_sha256"]:
        raise ValueError("Invalid patch payload")
    if new.exists():
        if new.is_file() and new.stat().st_size == m["target_size"] and file_sha(new) == m["target_sha256"]:
            print(f"OK: {new} already matches target SHA256")
            return
        raise ValueError(f"Output already exists: {new}. Choose a different path.")
    bounds = {"base": m["base_size"], "data": m["payload_size"]}
    total = 0
    for kind, offset, size in m["parts"]:
        if kind not in bounds or type(offset) != int or type(size) != int or offset < 0 or size <= 0 or offset + size > bounds[kind]:
            raise ValueError("Invalid patch range")
        total += size
    if total != m["target_size"]:
        raise ValueError("Invalid target length")
    digest = hashlib.sha256()
    tmp = None
    try:
        with old.open("rb") as of, payload.open("rb") as pf, tempfile.NamedTemporaryFile(dir=new.parent, prefix=new.name + ".", suffix=".tmp", delete=False) as out:
            tmp = Path(out.name)
            for kind, offset, size in m["parts"]:
                copy_range(of if kind == "base" else pf, offset, size, target=out, digest=digest)
            out.flush()
            os.fsync(out.fileno())
        if digest.hexdigest() != m["target_sha256"] or tmp.stat().st_size != m["target_size"]:
            raise ValueError("Reconstructed APK SHA256 mismatch; not installing")
        if new.exists():
            raise ValueError("Output was created concurrently")
        os.replace(tmp, new)
        tmp = None
        print(f"OK: {new}\nSHA256: {digest.hexdigest()}")
    finally:
        if tmp is not None:
            tmp.unlink(missing_ok=True)


if __name__ == "__main__":
    try:
        if len(sys.argv) == 5 and sys.argv[1] == "create":
            create(*(Path(p) for p in sys.argv[2:]))
        elif len(sys.argv) in (4, 5) and sys.argv[1] == "apply":
            apply(Path(sys.argv[2]), Path(sys.argv[3]), Path(sys.argv[4]) if len(sys.argv) == 5 else Path(__file__).resolve().parent)
        else:
            raise ValueError("Usage: python apply_apk_patch.py apply OLD.apk NEW.apk")
    except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile) as ex:
        print(f"ERROR: {ex}", file=sys.stderr)
        sys.exit(1)
