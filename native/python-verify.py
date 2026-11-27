"""Inspect an Android PIE with only the pinned NDK; do not execute target code on Linux."""
import re
import subprocess
import sys
from pathlib import Path


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def verify(abi, elf, tools):
    bits, machine = {
        "arm64-v8a": (64, "AArch64"), "armeabi-v7a": (32, "ARM"),
        "x86_64": (64, "Advanced Micro Devices X86-64"), "x86": (32, "Intel 80386"),
    }[abi]
    def read(flag):
        return subprocess.check_output([tools / "llvm-readelf", "-W", flag, elf], text=True)

    header, phdr, dynamic = map(read, ("-h", "-l", "-d"))
    for pattern in (rf"Class:\s+ELF{bits}$", rf"Machine:\s+{machine}$", r"Type:\s+DYN "):
        require(re.search(pattern, header, re.M), f"{elf}: unexpected ELF header ({pattern})")
    linker = "/system/bin/linker" + ("64" if bits == 64 else "")
    require(f"[Requesting program interpreter: {linker}]" in phdr, f"{elf}: not an Android executable")
    require(re.search(r"\(FLAGS_1\).*PIE\b", dynamic), f"{elf}: missing PIE flag")
    require(not re.search(r"TEXTREL|\(RPATH\)|\(RUNPATH\)", dynamic), f"{elf}: unsafe dynamic flags")
    loads = [line.split() for line in phdr.splitlines() if line.lstrip().startswith("LOAD ")]
    require(loads and all(int(row[-1], 16) >= 16384 and (int(row[2], 16) - int(row[1], 16)) % 16384 == 0
                          for row in loads), f"{elf}: not 16 KiB compatible")
    deps = set(re.findall(r"\(NEEDED\).*?\[(.*?)\]", dynamic))
    require("libc.so" in deps and deps <= {"libc.so", "libm.so", "libdl.so", "liblog.so"},
            f"{elf}: unexpected DT_NEEDED {sorted(deps)}")
    # Compiled built-ins, not .so files to extract into a writable directory.
    symbols = subprocess.check_output([tools / "llvm-nm", "-D", "--defined-only", elf], text=True)
    required = ("_ssl _hashlib _socket select _struct math array binascii zlib _bz2 _lzma _ctypes "
                "_sqlite3 _posixsubprocess fcntl _asyncio _decimal _json _csv _pickle unicodedata "
                "_multibytecodec _codecs_jp pyexpat _elementtree _blake2").split()
    defined = {line.split()[-1] for line in symbols.splitlines() if line.strip()}
    absent = [mod for mod in required if f"PyInit_{mod}" not in defined]
    require(not absent, f"{elf}: missing native initializers: {absent}")
    print(f"{abi}: Android ELF{bits} PIE; {len(loads)} aligned LOADs; NEEDED={','.join(sorted(deps))}; "
          f"{len(required)} required module initializers present.")


if __name__ == "__main__":
    verify(sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3]))
