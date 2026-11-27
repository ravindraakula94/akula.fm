"""Make a private, checksum-verified evidence directory; there is no distribution mode."""

import argparse
import csv
import fnmatch
import hashlib
import io
import json
import re
import shutil
import sys
import tarfile
import uuid
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.error import URLError
from urllib.parse import quote, urlsplit
from urllib.request import urlopen

from payloads import ABIS, deb_info, inventory, members, sha


HERE = Path(__file__).resolve().parent
NOTICE = HERE.parents[1] / "licenses" / "Downloader-0.18.1.txt"
BLOCKED = "INCOMPLETE - NOT CORRESPONDING SOURCE FOR PUBLIC DISTRIBUTION"
RECIPE_ROOT = "termux-packages-8ddd9a7fc8e06330545487d81bb7591cb40f1aa6/packages/"


def require(ok, message):
    if not ok:
        raise ValueError(message)


def table(name):
    with (HERE / name).open(encoding="utf-8", newline="") as file:
        return list(csv.DictReader(file, delimiter="\t"))


def save_table(path, header, rows):
    with path.open("x", encoding="utf-8", newline="") as file:
        writer = csv.writer(file, delimiter="\t", lineterminator="\n")
        writer.writerow(header)
        writer.writerows(rows)


def digest(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def obtain(cache, name, url, expected, offline):
    require(re.fullmatch(r"[A-Za-z0-9_+.-]+", name) and name not in (".", ".."), "Invalid cache name")
    require(re.fullmatch("[0-9a-f]{64}", expected) and url.startswith("https://"), f"Unpinned input: {name}")
    path = cache / name
    if path.is_file():
        require(digest(path) == expected, f"SHA-256 mismatch in cache: {path}")
        return path
    if offline:
        raise FileNotFoundError(f"Missing pinned input in offline cache: {path}")
    cache.mkdir(parents=True, exist_ok=True)
    part = cache / f".{name}.{uuid.uuid4().hex}.partial"
    urls = [url]
    if urlsplit(url).hostname == "files.pythonhosted.org":
        urls.append("https://pypi.tuna.tsinghua.edu.cn" + urlsplit(url).path)
    try:
        for attempt, mirror in enumerate(urls):
            try:
                with urlopen(mirror, timeout=90) as response, part.open("wb") as file:
                    require(response.geturl().startswith("https://"), f"Non-HTTPS redirect: {name}")
                    shutil.copyfileobj(response, file)
                break
            except (URLError, TimeoutError):
                if attempt + 1 == len(urls):
                    raise
        require(digest(part) == expected, f"Downloaded SHA-256 mismatch: {name}")
        part.replace(path)
    finally:
        part.unlink(missing_ok=True)
    return path


def selected_tar(path, keep):
    result = {}
    with tarfile.open(path, "r|*") as archive:
        for member in archive:
            if member.isfile() and keep(member.name):
                require(member.name not in result, f"Duplicate member in {path.name}: {member.name}")
                result[member.name] = archive.extractfile(member).read()
    return result


def write_bytes(directory, name, data):
    # Only fixed names or ordinary basenames from the already hash-checked archives.
    require(re.fullmatch(r"[A-Za-z0-9_+.-]+", name) and name not in (".", ".."), f"Unsafe name: {name}")
    directory.mkdir(exist_ok=True, parents=True)
    path = directory / name
    if path.exists():
        require(path.read_bytes() == data, f"Conflicting input for {path}")
    else:
        path.write_bytes(data)


def source_evidence(files, out):
    source = {}
    notices = out / "notices"
    source_sets = [
        ("yt-dlp.tar.gz", "yt-dlp/", lambda n: n.startswith("yt_dlp/") or n in {"yt-dlp", "Makefile"}),
        ("mutagen-1.47.0.tar.gz", "mutagen-1.47.0/", lambda n: n.startswith("mutagen/") and n.endswith(".py")),
        ("pycryptodomex-3.23.0.tar.gz", "pycryptodomex-3.23.0/", lambda n: n.startswith("lib/Cryptodome/") and n.endswith(".py")),
        ("Python-3.12.11.tar.xz", "Python-3.12.11/", lambda n: n.startswith("Lib/") and n.endswith(".py") or n == "Doc/license.rst"),
        ("ffmpeg-7.1.1.tar.xz", "ffmpeg-7.1.1/", lambda n: False),
        ("quickjs-2025-04-26.tar.xz", "quickjs-2025-04-26/", lambda n: False),
        ("yt_dlp_ejs-0.3.1.tar.gz", "yt_dlp_ejs-0.3.1/", lambda n: n == "deno.lock"),
    ]
    for name, prefix, keep in source_sets:
        def is_notice(n):
            return "/" not in n and re.fullmatch(r"(?:COPYING|LICENSE|AUTHORS|CREDITS|CONTRIBUTORS)(?:\..+)?", n)

        chosen = selected_tar(files[name], lambda n: n.startswith(prefix) and
                              (keep(n[len(prefix):]) or is_notice(n[len(prefix):])))
        for key, data in chosen.items():
            rel = key[len(prefix):]
            if is_notice(rel) or rel == "Doc/license.rst":
                write_bytes(notices / name, rel.replace("/", "-"), data)
            source[name, rel] = sha(data)
            if rel == "Makefile":
                require(digest(files["yt_dlp_ejs-0.3.1-py3-none-any.whl"]).encode() in data,
                        "EJS build input does not match yt-dlp Makefile")
            if rel == "deno.lock":
                lock = json.loads(data)
                require({"astring@1.9.0", "meriyah@6.1.4"} <= lock["npm"].keys(), "Unexpected EJS lockfile")
        require((notices / name).is_dir(), f"No source notices for {name}")

    with zipfile.ZipFile(files["yt_dlp_ejs-0.3.1-py3-none-any.whl"]) as wheel:
        for entry, data in members(wheel):
            if entry.filename.startswith("yt_dlp_ejs/"):
                source["EJS wheel", entry.filename] = sha(data)
            if entry.filename.endswith("/lib.min.js"):
                end = data.find(b"*/")
                require(data.startswith(b"/*!") and b"Name: meriyah" in data[:end] and b"Name: astring" in data[:end],
                        "Missing EJS bundled dependency notices")
                write_bytes(notices, "EJS-bundled-dependencies.txt", data[:end + 2] + b"\n")
    write_bytes(notices, "youtubedl-android-GPL-3.0.txt", files["wrapper-LICENSE"].read_bytes())
    return source


def source_match(component, path, kind, actual, source, cert):
    prefix = "usr/lib/python3.12/"
    if component == "yt-dlp":
        key = ("yt-dlp.tar.gz", "yt_dlp/__main__.py" if path == "__main__.py" else path)
    elif component == "yt-dlp-ejs":
        key = ("EJS wheel", path)
    elif component == "Mutagen":
        key = ("mutagen-1.47.0.tar.gz", path.split("site-packages/", 1)[1])
    elif component == "PyCryptodomex" and path.endswith(".py"):
        key = ("pycryptodomex-3.23.0.tar.gz", "lib/" + path.split("site-packages/", 1)[1])
    elif component == "CA certificates":
        require(actual == cert, "Embedded cert.pem differs from the dated CA bundle")
        return "cacert-2025-09-09.pem"
    elif component == "CPython" and kind == "file" and path.startswith(prefix) and path.endswith(".py"):
        key = ("Python-3.12.11.tar.xz", "Lib/" + path[len(prefix):])
        if source.get(key) != actual:
            return ""
    else:
        return ""
    require(source.get(key) == actual, f"Shipped {path} differs from {key}")
    return "!".join(key)


def deb_jobs():
    for row in table("debs.tsv"):
        pkg, version = row["package"], row["version"]
        group = pkg[:4] if pkg.startswith("lib") else pkg[0]
        for abi, arch in ABIS.items():
            name = f"{pkg}_{version}_{arch}.deb"
            url = f"https://packages.termux.dev/apt/termux-main/pool/main/{group}/{pkg}/{quote(name)}"
            yield pkg, version, abi, name.replace(":", "_"), url, row[arch]


def verify_witnesses(jobs, deb_files, index, out, shared_texts):
    result = {}
    links = []
    for (pkg, version, abi, name, _, _), path in zip(jobs, deb_files, strict=True):
        control, docs, matches = deb_info(path.read_bytes(), abi, index)
        fields = dict(line.split(": ", 1) for line in control.decode().splitlines() if ": " in line and not line.startswith(" "))
        require((fields["Package"], fields["Version"], fields["Architecture"]) == (pkg, version, ABIS[abi]),
                f"Wrong .deb control: {name}")
        require(any(r[4] in ("ELF", "ar") for r in matches), f"No identical native member in {name}")
        write_bytes(out / "deb-control" / abi, name + ".txt", control)
        require(docs, f"No notice or declared license link in {name}")
        for doc, (kind, content) in docs.items():
            rel = doc.removeprefix("usr/share/doc/").replace("/", "--")
            if kind == "symlink":
                target = content.decode()
                match = re.fullmatch(r"\.\./\.\./LICENSES/([A-Za-z0-9.-]+\.txt)", target)
                require(match and match[1] in shared_texts, f"Unresolved license target in {name}: {target}")
                links.append([name, doc, target, "packages/termux-licenses/LICENSES/" + match[1]])
                content = shared_texts[match[1]]
            write_bytes(out / "notices" / "deb" / abi / pkg, rel, content)
        for row in matches:
            result[tuple(row)] = name
    save_table(out / "deb-notice-links.tsv", ["deb", "member", "linkTarget", "textFromRecipeTree"], links)
    return result


def collect(cache, out, offline):
    inputs = table("inputs.tsv")
    jobs = list(deb_jobs())
    with ThreadPoolExecutor(max_workers=4) as pool:
        files = dict(zip([row["file"] for row in inputs], pool.map(
            lambda r: obtain(cache, r["file"], r["url"], r["sha256"], offline), inputs), strict=True))
        deb_files = list(pool.map(lambda j: obtain(cache / "deb", j[3], j[4], j[5], offline), jobs))
    write_bytes(out, "INCOMPLETE.txt", (BLOCKED + "\nSee README.md and inventory.tsv.\n").encode())
    for name in ("README.md", "inputs.tsv", "debs.tsv", "components.tsv", "payloads.tsv"):
        shutil.copyfile(HERE / name, out / name)
    write_bytes(out / "notices", NOTICE.name, NOTICE.read_bytes())
    for row in inputs:
        if row["kind"] != "binary":
            folder = out / row["kind"]
            folder.mkdir(exist_ok=True)
            shutil.copyfile(files[row["file"]], folder / row["file"])

    for mod in ("library", "ffmpeg", "common"):
        meta = json.loads(files[mod + ".module"].read_bytes())
        published = {f["name"]: f["sha256"] for variant in meta["variants"] for f in variant.get("files", [])}
        for suffix in (".aar", "-sources.jar"):
            require(published[mod + "-0.18.1" + suffix] == digest(files[mod + suffix]), "Maven metadata mismatch")
    with zipfile.ZipFile(files["common.aar"]) as common:
        require(not any(s.startswith(("jni/", "res/raw/")) for s in common.namelist()), "Unexpected common payload")
    outer, rows, index = inventory({mod: files[mod + ".aar"] for mod in ("library", "ffmpeg")})
    require(outer == [list(r.values()) for r in table("payloads.tsv")], "AAR payloads differ from wrapper blob lock")
    sums = {n: h for h, n in (line.split() for line in files["SHA2-256SUMS"].read_text().splitlines())}
    zipped = next(r[2] for r in outer if r[1] == "res/raw/ytdlp")
    require(zipped == sums["yt-dlp"] and digest(files["yt-dlp.tar.gz"]) == sums["yt-dlp.tar.gz"], "yt-dlp SUMS mismatch")
    source = source_evidence(files, out)
    require(source["yt-dlp.tar.gz", "yt-dlp"] == zipped, "Official source archive embeds a different zipapp")
    shared_prefix = RECIPE_ROOT + "termux-licenses/LICENSES/"
    shared_texts = {n[len(shared_prefix):]: b for n, b in selected_tar(
        files["termux-recipes.tar.gz"], lambda n: n.startswith(shared_prefix) and n.endswith(".txt")).items()}
    write_bytes(out / "notices" / "ca-certificates", "MPL-2.0-from-Termux.txt", shared_texts["MPL-2.0.txt"])
    deb_matches = verify_witnesses(jobs, deb_files, index, out, shared_texts)

    rules = table("components.tsv")
    recipe_files = {RECIPE_ROOT + r["recipe"] + "/build.sh" for r in rules if r["recipe"] != "-"}
    recipes = selected_tar(files["termux-recipes.tar.gz"], recipe_files.__contains__)
    require(recipe_files == recipes.keys(), "Missing candidate Termux recipe")
    for pkg, name in (("python", "Python-3.12.11.tar.xz"), ("quickjs", "quickjs-2025-04-26.tar.xz"),
                      ("ffmpeg", "ffmpeg-7.1.1.tar.xz"), ("python-pycryptodomex", "pycryptodome-3.23.0x.tar.gz"),
                      ("ca-certificates", "cacert-2025-09-09.pem")):
        require(digest(files[name]).encode() in recipes[RECIPE_ROOT + pkg + "/build.sh"], f"Recipe digest mismatch: {pkg}")
    header = ["module", "abi", "aarPath", "memberOrInstalledPath", "kind", "size", "sha256", "linkTarget",
              "component", "candidateRecipe", "identicalDebMember", "identicalSourceOrBuildInput"]
    reviewed = []
    cert = digest(files["cacert-2025-09-09.pem"])
    for r in rows:
        rule = next((rule for rule in rules if any(fnmatch.fnmatchcase(r[3], pat)
                     for pat in rule["installedPathGlobs"].split(";"))), None)
        require(rule is not None, f"Unclassified payload: {r[3]}")
        match = source_match(rule["component"], r[3], r[4], r[6], source, cert)
        reviewed.append(r + [rule["component"], rule["recipe"], deb_matches.get(tuple(r), ""), match])
    save_table(out / "inventory.tsv", header, reviewed)

    for abi in ABIS:
        for mod, archive, member in (("library", "python", "usr/lib/python3.12/_sysconfigdata__linux_.py"),
                                     ("ffmpeg", "ffmpeg", "usr/lib/libavutil.so.59.39.100")):
            with zipfile.ZipFile(files[mod + ".aar"]) as aar:
                blob = aar.read(f"jni/{abi}/lib{archive}.zip.so")
            with zipfile.ZipFile(io.BytesIO(blob)) as nested:
                content = nested.read(member)
            if mod == "ffmpeg":
                configs = [s for s in re.findall(rb"[ -~]{80,}", content) if b"--enable-gpl " in s and b"--enable-version3 " in s]
                require(len(configs) == 1, f"Unexpected FFmpeg configuration: {abi}")
                content = configs[0] + b"\n"
            write_bytes(out / "build-evidence" / abi, mod + "-configuration.txt", content)
    entries = sorted(p for p in out.rglob("*") if p.is_file())
    (out / "SHA256SUMS").write_text("".join(f"{digest(p)}  {p.relative_to(out).as_posix()}\n" for p in entries),
                                    encoding="utf-8", newline="\n")
    return len(outer), len(rows), len(jobs)


def main():
    parser = argparse.ArgumentParser(description=BLOCKED)
    parser.add_argument("--cache", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    cache, out = args.cache.resolve(), args.out.resolve()
    require(sys.version_info >= (3, 11), "Python 3.11+ is required")
    require(not out.exists() and out.suffix.lower() != ".zip", "Evidence output must be a NEW directory, not a ZIP")
    require(not cache.is_relative_to(out) and not out.is_relative_to(cache), "Cache and evidence output must be separate")
    out.parent.mkdir(parents=True, exist_ok=True)
    stage = out.parent / (".downloader-evidence-" + uuid.uuid4().hex)
    stage.mkdir()
    try:
        counts = collect(cache, stage, args.offline)
        stage.rename(out)
    finally:
        if stage.exists():
            shutil.rmtree(stage)
    print(f"{BLOCKED}\n{out}\n{counts[0]} payloads; {counts[1]} inventoried members/files; {counts[2]} checked .debs.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, tarfile.TarError) as error:
        sys.exit(f"Evidence collection FAILED: {error}")
