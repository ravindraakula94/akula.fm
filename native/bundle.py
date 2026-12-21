"""Record a reviewed build, bundle its corresponding source, or verify an APK offline."""
import argparse
import hashlib
import json
import os
import re
import shutil
import struct
import sys
import tempfile
from pathlib import Path
from zipfile import BadZipFile, ZIP_DEFLATED, ZIP_STORED, ZipFile, ZipInfo

from engine import HTTP_NOTICES, check_engine

NATIVE = Path(__file__).resolve().parent
ROOT = NATIVE.parent
LOCK = NATIVE / "runtime-lock.json"
ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
ELFS = {f"lib/{abi}/lib{tool}.so" for abi in ABIS for tool in ("python", "ffmpeg", "ffprobe", "quickjs")}
ARCHIVES = {"assets/runtime/python.zip", "assets/runtime/yt-dlp.zip"}
LEGAL = "assets/licenses/native/"


def sha(stream):
    return hashlib.file_digest(stream, "sha256").hexdigest()


def file_hash(path):
    with path.open("rb") as stream:
        return sha(stream)


def same(label, actual, expected):
    if actual != expected:
        keys = set(actual) | set(expected)
        bad = sorted(k for k in keys if actual.get(k) != expected.get(k))
        raise ValueError(f"{label} mismatch: {', '.join(bad[:12])}")


def files_under(directory):
    for path in sorted(directory.rglob("*")):
        if path.is_symlink():
            raise ValueError(f"Unexpected symlink in distributable files: {path}")
        if path.is_file():
            yield path


def recipes():
    return {p.relative_to(ROOT).as_posix(): p for p in files_under(NATIVE)
            if p != LOCK and "__pycache__" not in p.parts and not p.name.startswith(".")}


def source_pins():
    pins = {}
    for lock in sorted(NATIVE.glob("*.tsv")):
        for line in lock.read_text(encoding="utf-8").splitlines():
            if not line or line.startswith("#"):
                continue
            digest, name, url = line.split("\t")
            if (not re.fullmatch("[a-f0-9]{64}", digest) or not re.fullmatch(r"[a-zA-Z0-9._+-]+", name)
                    or name in (".", "..") or not url.startswith("https://")):
                raise ValueError(f"Invalid source pin in {lock.name}: {name}")
            if lock.name != "ndk.tsv" and pins.setdefault(name, digest) != digest:
                raise ValueError(f"Conflicting source pins for {name}")
    return pins


def unique_entries(archive):
    infos = archive.infolist()
    names = [i.filename for i in infos]
    if len(set(names)) != len(names):
        raise ValueError(f"Duplicate path in {archive.filename}")
    return {i.filename: i for i in infos if not i.is_dir()}


def check_shape(payloads):
    same("native executable and runtime archive inventory",
         {k: True for k in payloads if not k.startswith(LEGAL)}, dict.fromkeys(ELFS | ARCHIVES, True))
    for component in ("python", "ffmpeg", "yt-dlp", "ndk"):
        if not any(p.startswith(f"{LEGAL}{component}/") for p in payloads):
            raise ValueError(f"No notices for {component}")
    required = {LEGAL + name for name in (
        "quickjs/LICENSE", "quickjs/source-notices.txt", "quickjs/Unicode-17.txt",
        "ejs/LICENSE", "ejs/meriyah-LICENSE.md", "ejs/astring-LICENSE",
        "ejs/Unicode-16.txt", "ejs/NOTICE.txt", "ndk/NOTICE",
    )}
    if missing := required - payloads.keys():
        raise ValueError(f"Missing JS runtime notices: {sorted(missing)}")
    if missing := {f"{LEGAL}http/{name}" for name in HTTP_NOTICES} - payloads.keys():
        raise ValueError(f"Missing HTTP transport notices: {sorted(missing)}")


def check_elf(path, abi):
    with path.open("rb") as raw:
        data = raw.read(64)
        bits, machine = ABIS[abi]
        if (data[:6] != b"\x7fELF" + bytes((bits, 1))
                or struct.unpack_from("<HH", data, 16) != (3, machine)):
            raise ValueError(f"Not an Android {abi} PIE: {path}")
        phoff, = struct.unpack_from("<Q" if bits == 2 else "<I", data, 32 if bits == 2 else 28)
        size, count = struct.unpack_from("<HH", data, 54 if bits == 2 else 42)
        loads = []
        linker = None
        for n in range(count):
            raw.seek(phoff + n * size)
            fields = struct.unpack("<IIQQQQQQ" if bits == 2 else "<IIIIIIII", raw.read(size))
            if fields[0] == 1:
                loads.append(fields[-1])
                offset, vaddr = fields[2:4] if bits == 2 else fields[1:3]
                if (vaddr - offset) % 16384:
                    raise ValueError(f"Incongruent Android load segment: {path}")
            elif fields[0] == 3:
                raw.seek(fields[2 if bits == 2 else 1])
                linker = raw.read(fields[5 if bits == 2 else 4]).rstrip(b"\0")
        if not loads or min(loads) < 16384 or linker != (b"/system/bin/linker64" if bits == 2 else b"/system/bin/linker"):
            raise ValueError(f"Invalid Android linker or segment alignment: {path}")


def inventory(runtime):
    paths = {dest + "/" + p.relative_to(runtime / src).as_posix(): p
             for src, dest in (("jni", "lib"), ("assets", "assets")) for p in files_under(runtime / src)}
    check_shape(paths)
    for name in ELFS:
        check_elf(paths[name], name.split("/")[1])
    for name, required in (("python.zip", {"encodings/__init__.py", "ssl.py"}),
                           ("yt-dlp.zip", {"yt_dlp/__main__.py", "yt_dlp/YoutubeDL.py"})):
        with ZipFile(paths[f"assets/runtime/{name}"]) as z:
            entries = unique_entries(z)
            if name == "yt-dlp.zip":
                check_engine(z)
            if not required.issubset(entries):
                raise ValueError(f"Incomplete {name}: missing {required - entries.keys()}")
            for entry in entries:
                with z.open(entry) as stream:
                    if stream.read(4) in (b"\x7fELF", b"PK\x03\x04") or entry.endswith((".so", ".dll", ".exe")):
                        raise ValueError(f"Unexpected binary or nested archive in {name}: {entry}")
    return paths


def snapshot(runtime):
    return {"schema": 1, "recipes": {k: file_hash(p) for k, p in recipes().items()},
            "sources": source_pins(), "payloads": {k: file_hash(p) for k, p in inventory(runtime).items()}}


def reviewed():
    if not LOCK.is_file():
        raise ValueError("No reviewed native/runtime-lock.json; release is blocked.")
    data = json.loads(LOCK.read_text(encoding="utf-8"))
    if data["schema"] != 1:
        raise ValueError("Unsupported runtime lock")
    same("build recipes", {k: file_hash(p) for k, p in recipes().items()}, data["recipes"])
    same("source inputs", source_pins(), data["sources"])
    check_shape(data["payloads"])
    return data


def source_entries(data):
    return {**data["recipes"], **{"sources/" + k: v for k, v in data["sources"].items()},
            **{"notices/" + k[len(LEGAL):]: v for k, v in data["payloads"].items() if k.startswith(LEGAL)},
            "native/runtime-lock.json": file_hash(LOCK), "LICENSE": file_hash(ROOT / "LICENSE")}


def verify_sources(bundle, data):
    with ZipFile(bundle) as z:
        expected, entries = source_entries(data), unique_entries(z)
        same("source bundle contents", dict.fromkeys(entries, True), dict.fromkeys(expected, True))
        for k, digest in expected.items():
            with z.open(k) as stream:
                if sha(stream) != digest:
                    raise ValueError(f"Incorrect source bundle member: {k}")


def package(runtime, sources, output, data):
    paths = inventory(runtime)
    same("built payloads", {k: file_hash(p) for k, p in paths.items()}, data["payloads"])
    inputs = {**recipes(), **{"sources/" + name: sources / name for name in data["sources"]},
              **{"notices/" + k[len(LEGAL):]: p for k, p in paths.items() if k.startswith(LEGAL)},
              "native/runtime-lock.json": LOCK, "LICENSE": ROOT / "LICENSE"}
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=output.parent, prefix="native-source-", suffix=".tmp", delete=False) as tmp:
        stage = Path(tmp.name)
    try:
        with ZipFile(stage, "w") as z:
            for key, path in sorted(inputs.items()):
                info = ZipInfo(key, (2025, 11, 12, 0, 0, 0))
                info.external_attr = (0o100755 if key.endswith(".sh") else 0o100644) << 16
                info.compress_type = ZIP_STORED if key.startswith("sources/") else ZIP_DEFLATED
                with path.open("rb") as src, z.open(info, "w") as dst:
                    shutil.copyfileobj(src, dst)
        verify_sources(stage, data)
        os.replace(stage, output)
    finally:
        stage.unlink(missing_ok=True)


def verify_apk(apk, data):
    """Return the ABIs packaged in the APK; each must be complete and match the lock."""
    app_licenses = {"assets/licenses/" + p.relative_to(ROOT / "licenses").as_posix(): file_hash(p)
                    for p in files_under(ROOT / "licenses")}
    with ZipFile(apk) as z:
        entries = unique_entries(z)
        actual = {}
        for entry in entries:
            with z.open(entry) as stream:
                if entry.startswith(("lib/", "assets/runtime/", "assets/licenses/")):
                    actual[entry] = sha(stream)
                else:
                    header = stream.read(128)
                    if (entry.lower().endswith(".so") or header.startswith((b"\x7fELF", b"PK\x03\x04"))
                            or header.startswith(b"#!") and b"PK\x03\x04" in header):
                        raise ValueError(f"Undeclared native file or archive inside APK: {entry}")
    abis = sorted({e.split("/")[1] for e in actual if e.startswith("lib/") and e.count("/") == 2} & ABIS.keys())
    if not abis:
        raise ValueError("No supported native ABI inside APK")
    payloads = {k: v for k, v in data["payloads"].items() if not k.startswith("lib/") or k.split("/")[1] in abis}
    expected = {**payloads, **app_licenses, "assets/licenses/LICENSE": file_hash(ROOT / "LICENSE")}
    same("APK payloads and notices", actual, expected)
    return abis


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    commands = cli.add_subparsers(dest="action", required=True)
    for name in ("check", "candidate", "bundle"):
        cmd = commands.add_parser(name)
        cmd.add_argument("--runtime", type=Path, default=ROOT / "build/source-runtime")
        if name != "check":
            cmd.add_argument("--output", type=Path, required=True)
            cmd.add_argument("--sources", type=Path, required=True)
    verify = commands.add_parser("verify")
    verify.add_argument("--bundle", type=Path, required=True)
    verify.add_argument("--apk", type=Path)
    args = cli.parse_args()
    if args.action == "candidate":
        if args.output.resolve() == LOCK.resolve():
            raise ValueError("Review the new candidate separately before replacing the release lock.")
        data = snapshot(args.runtime)
        same("cached upstream sources", {n: file_hash(args.sources / n) for n in data["sources"]}, data["sources"])
        args.output.write_bytes((json.dumps(data, indent=2, sort_keys=True) + "\n").encode())
        return
    data = reviewed()
    if args.action == "check":
        same("built payloads", {k: file_hash(p) for k, p in inventory(args.runtime).items()}, data["payloads"])
    elif args.action == "bundle":
        package(args.runtime, args.sources, args.output, data)
    else:
        verify_sources(args.bundle, data)
        if args.apk:
            print(f"Verified APK native ABIs: {', '.join(verify_apk(args.apk, data))}")
    print(f"Verified {args.action}: {len(ELFS)} executables, {len(ARCHIVES)} Python archives, "
          f"{len(data['sources'])} locked source inputs.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, BadZipFile, KeyError, struct.error) as error:
        sys.exit(f"Native release check failed: {error}")
