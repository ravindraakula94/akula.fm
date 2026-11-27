import io
import shutil
import tarfile
import unittest
import uuid
from pathlib import Path
from unittest.mock import patch

from collect import obtain, source_match
from payloads import deb_info, sha


def make_tar(entries):
    stream = io.BytesIO()
    with tarfile.open(fileobj=stream, mode="w:gz") as archive:
        for name, value, symlink in entries:
            item = tarfile.TarInfo(name)
            if symlink:
                item.type, item.linkname = tarfile.SYMTYPE, value.decode()
                archive.addfile(item)
            else:
                item.size = len(value)
                archive.addfile(item, io.BytesIO(value))
    return stream.getvalue()


def make_deb(payload, docs=()):
    root = "./data/data/com.termux/files/usr/lib/"
    data = make_tar([(root + k, v, link) for k, v, link in payload] +
                    [("./data/data/com.termux/files/usr/share/doc/demo/" + k, v, link) for k, v, link in docs])
    control = make_tar([("./control", b"Package: demo\nArchitecture: aarch64\nVersion: 1\n", False)])
    result = bytearray(b"!<arch>\n")
    for name, content in (("debian-binary", b"2.0\n"), ("control.tar.gz", control), ("data.tar.gz", data)):
        result.extend(f"{name:<16}{0:<12}{0:<6}{0:<6}{'100644':<8}{len(content):<10}`\n".encode())
        result.extend(content + b"\n" * (len(content) % 2))
    return bytes(result)


class EvidenceTests(unittest.TestCase):
    def test_cached_input_is_still_checked_and_offline_never_fetches(self):
        folder = Path(__file__).resolve().parents[2] / "build" / ("downloader-test-" + uuid.uuid4().hex)
        folder.mkdir(parents=True)
        self.addCleanup(shutil.rmtree, folder)
        path = folder / "input"
        url, expected = "https://example.invalid/input", sha(b"expected")
        with patch("collect.urlopen", side_effect=AssertionError("unexpected network request")):
            with self.assertRaises(FileNotFoundError):
                obtain(folder, path.name, url, expected, True)
            path.write_bytes(b"corrupt")
            with self.assertRaisesRegex(ValueError, "mismatch"):
                obtain(folder, path.name, url, expected, True)
            self.assertEqual(path.read_bytes(), b"corrupt")

    def test_deb_requires_path_type_and_bytes_for_each_witness(self):
        elf = b"\x7fELFsample"
        deb = make_deb([("actual.so", elf, False), ("alias.so", b"actual.so", True)])
        prefix = ("arm64-v8a", "usr/lib/")
        index = {(prefix[0], prefix[1] + name, kind, sha(data)): [label]
                 for name, kind, data, label in [("actual.so", "ELF", elf, "binary"),
                                                ("other.so", "ELF", elf, "wrong path"),
                                                ("alias.so", "file", b"actual.so", "plain file"),
                                                ("alias.so", "symlink", b"wrong.so", "wrong link"),
                                                ("alias.so", "symlink", b"actual.so", "link")]}
        _, _, matches = deb_info(deb, "arm64-v8a", index)
        self.assertCountEqual(matches, ["binary", "link"])
        self.assertEqual(deb_info(deb, "x86", index)[2], [])

    def test_deb_notice_links_are_data_and_british_licence_spelling_is_kept(self):
        target = b"../../LICENSES/LGPL-2.1.txt"
        deb = make_deb([], [("copyright", target, True), ("LICENCE", b"project exceptions", False)])
        _, docs, _ = deb_info(deb, "arm64-v8a", {})
        self.assertEqual(docs["usr/share/doc/demo/copyright"], ("symlink", target))
        self.assertEqual(docs["usr/share/doc/demo/LICENCE"], ("file", b"project exceptions"))

    def test_source_match_rejects_changed_python_but_never_credits_compiled_crypto(self):
        path = "usr/lib/python3.12/site-packages/Cryptodome/"
        source = {("pycryptodomex-3.23.0.tar.gz", "lib/Cryptodome/util.py"): sha(b"original")}
        with self.assertRaisesRegex(ValueError, "differs"):
            source_match("PyCryptodomex", path + "util.py", "file", sha(b"edited"), source, "")
        self.assertEqual(source_match("PyCryptodomex", path + "util.so", "ELF", sha(b"original"), source, ""), "")


if __name__ == "__main__":
    unittest.main()
