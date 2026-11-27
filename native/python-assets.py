"""Build the source-only stdlib ZIP, sanitize frozen sysconfig, and stage notices."""
import os
import pprint
import re
import runpy
import shutil
import sys
import zipfile
from pathlib import Path


def stdlib(source, dest):
    lib = source / "Lib"
    omit = {"__pycache__", "test", "tests", "idlelib", "tkinter", "turtledemo",
            "ensurepip", "venv", "site-packages"}
    # Stored entries make both ZIP bootstrapping and bytes independent of which
    # zlib the host uses. Android's built-in zlib also accepts deflated app ZIPs.
    with zipfile.ZipFile(dest, "w") as archive:
        for f in sorted(lib.rglob("*")):
            rel = f.relative_to(lib)
            if f.suffix not in {".py", ".css"} or omit.intersection(rel.parts):
                continue
            data = f.read_bytes()
            if rel.as_posix() == "ctypes/__init__.py":
                # This Android CLI exports the Python C API from its PIE, not a shared libpython.
                shared = b'elif _sys.platform in ["android", "cygwin"]:'
                if data.count(shared) != 1:
                    raise ValueError("Review ctypes.pythonapi for this CPython source revision")
                data = data.replace(shared, b'elif _sys.platform == "cygwin":')
            info = zipfile.ZipInfo(rel.as_posix(), (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, data)
    with zipfile.ZipFile(dest) as archive:
        if archive.testzip() or not {
            "encodings/__init__.py", "ssl.py", "urllib/request.py", "asyncio/__init__.py",
            "bz2.py", "lzma.py", "ctypes/__init__.py", "sqlite3/__init__.py", "_android_support.py",
        }.issubset(archive.namelist()):
            raise ValueError("incomplete stdlib ZIP")


def config(source, output, base, ndk):
    variables = runpy.run_path(str(source))["build_time_vars"]
    for key, value in variables.items():
        if isinstance(value, str):
            variables[key] = value.replace(str(base), "/usr/src/python-build").replace(
                str(ndk), "/opt/android-ndk-r28c")
    output.write_text("build_time_vars = " + pprint.pformat(variables, sort_dicts=True) + "\n")


def notices(src, out, ndk):
    cp = src / "Python-3.13.18"
    out.mkdir(parents=True, exist_ok=True)
    for f, name in [
        (cp / "LICENSE", "CPython-LICENSE.txt"),
        (cp / "Doc/license.rst", "CPython-incorporated-licenses.txt"),
        (cp / "Modules/expat/COPYING", "CPython-expat.txt"),
        (cp / "Lib/ctypes/macholib/README.ctypes", "CPython-ctypes-macholib.txt"),
        (src / "openssl-3.5.9/LICENSE.txt", "OpenSSL-LICENSE.txt"),
        (src / "openssl-3.5.9/ACKNOWLEDGEMENTS.md", "OpenSSL-acknowledgements.txt"),
        (src / "openssl-3.5.9/AUTHORS.md", "OpenSSL-authors.txt"),
        (src / "libffi-3.8.2/LICENSE", "libffi-LICENSE.txt"),
        (src / "xz-5.8.4/COPYING", "XZ-components.txt"),
        (src / "xz-5.8.4/COPYING.0BSD", "liblzma-0BSD.txt"),
        (src / "bzip2-1.0.8/LICENSE", "bzip2-LICENSE.txt"),
        (src / "zlib-1.4/LICENSE", "zlib-LICENSE.txt"),
        (ndk / "NOTICE", "NDK-NOTICE.txt"),
        (ndk / "NOTICE.toolchain", "NDK-NOTICE-toolchain.txt"),
        (Path(__file__).with_name("python-NOTICE.txt"), "NOTICE.txt"),
    ]:
        shutil.copyfile(f, out / name)

    def comments(files, destination):
        seen = set()
        with (out / destination).open("w", encoding="utf-8") as result:
            for f in sorted(files):
                for block in re.findall(r"/\*.*?\*/", f.read_text(errors="replace"), re.S):
                    if block not in seen and re.search(
                            r"copyright|permission is hereby granted|public domain|SPDX-License", block, re.I):
                        seen.add(block)
                        result.write(f"{f.relative_to(src)}\n{block}\n\n")
            if not seen:
                raise ValueError(f"no notices found in {destination}")

    comments([f for directory in ("Modules/_hacl", "Modules/_blake2", "Modules/_decimal/libmpdec")
              for f in (cp / directory).rglob("*") if f.suffix in (".c", ".h")]
             + [cp / "Python/dtoa.c", cp / "Modules/mathmodule.c"], "CPython-source-notices.txt")
    ffi = src / "libffi-3.8.2/src"
    comments([f for d in (ffi, ffi / "aarch64", ffi / "arm", ffi / "x86")
              for f in d.glob("*") if f.suffix in (".c", ".S", ".h")], "libffi-source-notices.txt")
    header = (src / "sqlite-amalgamation-3540100/sqlite3.h").read_text()
    (out / "SQLite-dedication.txt").write_text(header[:header.index("*/") + 2] + "\n")


if __name__ == "__main__":
    {"stdlib": stdlib, "config": config, "notices": notices}[sys.argv[1]](
        *(Path(arg) for arg in sys.argv[2:]))
