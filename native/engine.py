"""Package stock yt-dlp and the two digest-approved, fully local EJS resources."""
import base64
import hashlib
import json
import sys
import tarfile
from pathlib import Path, PurePosixPath
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

VENDOR = "yt_dlp/extractor/youtube/jsc/_builtin/vendor/"
# Unminified variants from the pinned yt-dlp vendor/_info.py. Never include
# the separate Deno/Bun dynamic-import stubs or relax upstream's hash check.
SCRIPTS = {
    VENDOR + "yt.solver.core.js": "c163a6f376db6ce3da47d516a28a8f2a0554ae95c58dc766f0a6e2b3894f2ce"
                                  "f1ee07fa84beb442fa471aac4f300985added1657c7c94c4d1cfefe68920ab599",
    VENDOR + "yt.solver.lib.js": "1ee3753a8222fc855f5c39db30a9ccbb7967dbe1fb810e86dc9a89aa073a0907f"
                                 "294c720e9b65427d560a35aa1ce6af19ef854d9126a05ca00afe03f72047733",
}


def check_scripts(engine):
    names = {p for p in engine.namelist() if p.endswith((".js", ".mjs", ".cjs"))}
    if names != SCRIPTS.keys():
        raise ValueError(f"Incorrect local EJS resources: {sorted(names ^ SCRIPTS.keys())}")
    for name, expected in SCRIPTS.items():
        if hashlib.sha3_512(engine.read(name)).hexdigest() != expected:
            raise ValueError(f"Unrecognized local EJS resource: {name}")


def write_entry(archive, name, data):
    entry = ZipInfo(name, (2025, 11, 12, 0, 0, 0))
    entry.create_system = 3
    entry.external_attr = 0o100644 << 16
    archive.writestr(entry, data, ZIP_DEFLATED, compresslevel=9)


def ejs_notices(sources, notices):
    notices.mkdir(parents=True, exist_ok=True)
    with tarfile.open(sources / "yt_dlp_ejs-0.8.0.tar.gz") as ejs:
        pkg = "yt_dlp_ejs-0.8.0/"
        (notices / "LICENSE").write_bytes(ejs.extractfile(pkg + "LICENSE").read())
        packages = json.load(ejs.extractfile(pkg + "package-lock.json"))["packages"]
        if packages[""]["dependencies"] != {"astring": "1.9.0", "meriyah": "6.1.4"}:
            raise ValueError("Review EJS dependencies and corresponding source")
    for name, commit, license_name in (
        ("astring", "96dfb2b347fc7e4f359b26579198097b9f0b1256", "LICENSE"),
        ("meriyah", "abbbfe0c4e4d52649716028a4416bd0fe6644e57", "LICENSE.md"),
    ):
        info = packages["node_modules/" + name]
        package = f"{name}-{info['version']}"
        tarball = sources / (package + ".tgz")
        integrity = "sha512-" + base64.b64encode(hashlib.sha512(tarball.read_bytes()).digest()).decode()
        if integrity != info["integrity"]:
            raise ValueError(f"Not the {name} package from the EJS lockfile")
        with tarfile.open(sources / (package + "-source.tar.gz")) as src, tarfile.open(tarball) as npm:
            root = f"{name}-{commit}/"
            license_text = src.extractfile(root + license_name).read()
            if (json.load(src.extractfile(root + "package.json"))["version"] != info["version"]
                    or license_text != npm.extractfile("package/" + license_name).read()):
                raise ValueError(f"Incorrect {name} source revision or license")
            (notices / (name + "-" + license_name)).write_bytes(license_text)
    unicode_data = (sources / "DerivedCoreProperties-16.0.0.txt").read_bytes()
    (notices / "Unicode-16.txt").write_bytes(unicode_data.split(b"# =====", 1)[0])
    (notices / "NOTICE.txt").write_bytes(Path(__file__).with_name("js-NOTICE.txt").read_bytes())


def build(source: Path, assets: Path) -> None:
    out = assets / "runtime"
    notices = assets / "licenses/native/yt-dlp"
    out.mkdir(parents=True, exist_ok=True)
    notices.mkdir(parents=True, exist_ok=True)
    ejs_notices(source.parent, notices.parent / "ejs")
    stage = out / "yt-dlp.zip.new"
    try:
        with tarfile.open(source) as archive, ZipFile(stage, "w") as engine:
            for member in sorted(archive, key=lambda entry: entry.name):
                if not member.isfile():
                    continue
                name = PurePosixPath(member.name).relative_to(source.name.removesuffix(".tar.gz"))
                if name.as_posix() in ("LICENSE", "AUTHORS"):
                    (notices / name.name).write_bytes(archive.extractfile(member).read())
                if name.parts[0] == "yt_dlp" and (name.suffix == ".py" or name.as_posix() in SCRIPTS):
                    write_entry(engine, name.as_posix(), archive.extractfile(member).read())
            write_entry(engine, VENDOR + "yt.solver.lib.js", (source.parent / "yt.solver.lib.js").read_bytes())
        with ZipFile(stage) as engine:
            check_scripts(engine)
            if "yt_dlp/__main__.py" not in engine.namelist() or not (notices / "LICENSE").is_file():
                raise ValueError("Unexpected yt-dlp source layout")
        stage.replace(out / "yt-dlp.zip")
    finally:
        stage.unlink(missing_ok=True)


if __name__ == "__main__":
    build(*map(Path, sys.argv[1:]))
