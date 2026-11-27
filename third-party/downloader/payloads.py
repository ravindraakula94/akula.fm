"""Read the fixed Android artifacts as data. Never extract paths or follow archive links."""

import hashlib
import io
import tarfile
import zipfile
from collections import defaultdict


ABIS = {"arm64-v8a": "aarch64", "armeabi-v7a": "arm", "x86": "i686", "x86_64": "x86_64"}
PREFIX = "data/data/com.termux/files/"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def members(archive):
    seen = set()
    for entry in sorted(archive.infolist(), key=lambda e: e.filename):
        if entry.is_dir():
            continue
        if entry.filename in seen:
            raise ValueError(f"Duplicate ZIP member: {entry.filename}")
        seen.add(entry.filename)
        yield entry, archive.read(entry)


def installed_path(name):
    executable = {"libffmpeg.so": "ffmpeg", "libffprobe.so": "ffprobe",
                  "libpython.so": "python3.12", "libqjs.so": "qjs"}
    return "usr/bin/" + executable[name]


def member_kind(data, mode):
    if mode == 0o12:
        return "symlink"
    if data.startswith(b"\x7fELF"):
        return "ELF"
    if data.startswith(b"!<arch>\n"):
        return "ar"
    return "file"


def inventory(paths):
    """Index every non-directory native payload and zipapp member, including symlinks."""
    outer, rows, index = [], [], defaultdict(list)
    for module in ("library", "ffmpeg"):
        with zipfile.ZipFile(paths[module]) as aar:
            for entry in sorted(aar.infolist(), key=lambda e: e.filename):
                name = entry.filename
                if entry.is_dir() or not (name.startswith("jni/") or name == "res/raw/ytdlp"):
                    continue
                data = aar.read(entry)
                blob = hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest()
                outer.append([module, name, sha(data), blob])
                abi = name.split("/")[1] if name.startswith("jni/") else "all"
                if name.endswith(".zip.so") or name == "res/raw/ytdlp":
                    with zipfile.ZipFile(io.BytesIO(data)) as nested:
                        for item, content in members(nested):
                            mode = item.external_attr >> 28
                            kind = member_kind(content, mode)
                            target = content.decode() if kind == "symlink" else ""
                            row = [module, abi, name, item.filename, kind, len(content), sha(content), target]
                            rows.append(row)
                            index[abi, item.filename, kind, row[6]].append(row)
                else:
                    path = installed_path(name.rsplit("/", 1)[1])
                    kind = member_kind(data, 0)
                    row = [module, abi, name, path, kind, len(data), sha(data), ""]
                    rows.append(row)
                    index[abi, path, kind, row[6]].append(row)
    return outer, rows, index


def deb_parts(data):
    if not data.startswith(b"!<arch>\n"):
        raise ValueError("Not a Debian ar archive")
    parts = {}
    offset = 8
    while offset < len(data):
        header = data[offset:offset + 60]
        if len(header) != 60 or header[58:] != b"`\n":
            raise ValueError("Invalid ar header")
        name = header[:16].decode("ascii").rstrip().rstrip("/")
        size = int(header[48:58])
        offset += 60
        if size < 0 or offset + size > len(data) or name in parts:
            raise ValueError("Invalid ar member")
        parts[name] = data[offset:offset + size]
        offset += size + size % 2
    if parts.get("debian-binary") != b"2.0\n":
        raise ValueError("Not a version 2.0 .deb")
    return parts


def deb_info(data, abi, index):
    parts = deb_parts(data)
    matches, notices, control = [], {}, None
    for name, content in parts.items():
        if not name.startswith(("control.tar.", "data.tar.")):
            continue
        with tarfile.open(fileobj=io.BytesIO(content)) as tar:
            for item in tar:
                path = item.name.removeprefix("./")
                if name.startswith("control.tar.") and path == "control" and item.isfile():
                    control = tar.extractfile(item).read()
                if not name.startswith("data.tar.") or not path.startswith(PREFIX):
                    continue
                path = path[len(PREFIX):]
                if item.issym():
                    raw, kind = item.linkname.encode(), "symlink"
                elif item.isfile():
                    raw = tar.extractfile(item).read()
                    kind = member_kind(raw, 0)
                else:
                    continue
                if path.startswith("usr/share/doc/") and any(w in path.lower() for w in
                        ("copyright", "licence", "license", "copying", "notice")):
                    notices[path] = (kind, raw)
                matches.extend(index.get((abi, path, kind, sha(raw)), ()))
    if control is None:
        raise ValueError("Missing .deb control")
    return control, notices, matches
