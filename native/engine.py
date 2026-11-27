"""Build the pure-Python engine from the locked sdist, without optional binary/JS plugins."""
import sys
import tarfile
from pathlib import Path, PurePosixPath
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


def build(source: Path, assets: Path) -> None:
    out = assets / "runtime"
    notices = assets / "licenses/native/yt-dlp"
    out.mkdir(parents=True, exist_ok=True)
    notices.mkdir(parents=True, exist_ok=True)
    with tarfile.open(source) as archive, ZipFile(out / "yt-dlp.zip", "w") as engine:
        for member in sorted(archive, key=lambda entry: entry.name):
            if not member.isfile():
                continue
            name = PurePosixPath(member.name).relative_to(source.name.removesuffix(".tar.gz"))
            if name.as_posix() in ("LICENSE", "AUTHORS"):
                (notices / name.name).write_bytes(archive.extractfile(member).read())
            if name.parts[0] == "yt_dlp" and name.suffix == ".py":
                entry = ZipInfo(name.as_posix(), (2025, 11, 12, 0, 0, 0))
                entry.external_attr = 0o100644 << 16
                engine.writestr(entry, archive.extractfile(member).read(), ZIP_DEFLATED, compresslevel=9)
        if "yt_dlp/__main__.py" not in engine.namelist() or not (notices / "LICENSE").is_file():
            raise ValueError("Unexpected yt-dlp source layout")


if __name__ == "__main__":
    build(*map(Path, sys.argv[1:]))
