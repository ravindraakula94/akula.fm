"""Package stock yt-dlp, the pooled HTTP transport and the two approved local EJS resources."""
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

HTTP_PACKAGES = {
    "requests": ("2.34.2", "src/", ("LICENSE", "NOTICE")),
    "urllib3": ("2.8.1", "src/", ("LICENSE.txt",)),
    "charset_normalizer": ("3.5.3", "src/", ("LICENSE",)),
    "idna": ("3.22", "", ("LICENSE.md",)),
}
HTTP_NOTICES = {"NOTICE.txt"} | {
    f"{name}-{file}" for name, (_, _, licenses) in HTTP_PACKAGES.items() for file in licenses
}


def check_engine(engine):
    entries = set(engine.namelist())
    required = {f"{name}/__init__.py" for name in HTTP_PACKAGES} | {
        "yt_dlp/__main__.py", "yt_dlp/networking/_requests.py", "requests/certs.py", "urllib3/poolmanager.py",
    }
    if missing := required - entries:
        raise ValueError(f"Incomplete yt-dlp transport: {sorted(missing)}")
    packages = {"yt_dlp", *HTTP_PACKAGES}
    resources = {p for p in entries if not p.endswith(".py") or p.partition("/")[0] not in packages}
    if resources != SCRIPTS.keys():
        raise ValueError(f"Incorrect yt-dlp resources: {sorted(resources ^ SCRIPTS.keys())}")
    for name, expected in SCRIPTS.items():
        if hashlib.sha3_512(engine.read(name)).hexdigest() != expected:
            raise ValueError(f"Unrecognized local EJS resource: {name}")


def write_entry(archive, name, data):
    entry = ZipInfo(name, (2025, 11, 12, 0, 0, 0))
    entry.create_system = 3
    entry.external_attr = 0o100644 << 16
    archive.writestr(entry, data, ZIP_DEFLATED, compresslevel=9)


def add_http(engine, sources, notices):
    notices.mkdir(parents=True, exist_ok=True)
    for package, (version, layout, licenses) in HTTP_PACKAGES.items():
        release = f"{package}-{version}"
        prefix = f"{release}/{layout}"
        with tarfile.open(sources / f"{release}.tar.gz") as archive:
            for file in licenses:
                (notices / f"{package}-{file}").write_bytes(archive.extractfile(f"{release}/{file}").read())
            for member in sorted(archive, key=lambda entry: entry.name):
                if not (member.isfile() and member.name.startswith(prefix + package + "/")
                        and member.name.endswith(".py")):
                    continue
                name = member.name.removeprefix(prefix)
                data = archive.extractfile(member).read()
                if name == "requests/certs.py":
                    # Requests explicitly supports redirecting where() in managed distributions.
                    default = b"from certifi import where"
                    if data.count(default) != 1:
                        raise ValueError("Review Requests CA bundle selection for this source revision")
                    data = data.replace(default, b'''# Modified by akula.fm to use the app's Android trust anchors.
import os


def where() -> str:
    return os.environ.get("SSL_CERT_FILE", "")
''')
                write_entry(engine, name, data)
    (notices / "NOTICE.txt").write_bytes(Path(__file__).with_name("http-NOTICE.txt").read_bytes())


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
            add_http(engine, source.parent, notices.parent / "http")
        with ZipFile(stage) as engine:
            check_engine(engine)
            if not (notices / "LICENSE").is_file():
                raise ValueError("Unexpected yt-dlp source layout")
        stage.replace(out / "yt-dlp.zip")
    finally:
        stage.unlink(missing_ok=True)


if __name__ == "__main__":
    build(*map(Path, sys.argv[1:]))
