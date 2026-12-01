import hashlib
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

import bundle


class ApkCorrespondenceTest(unittest.TestCase):
    def apk(self, dest, extra):
        with ZipFile(dest, "w") as z:
            z.write(bundle.ROOT / "LICENSE", "assets/licenses/LICENSE")
            for p in bundle.files_under(bundle.ROOT / "licenses"):
                z.write(p, "assets/licenses/" + p.relative_to(bundle.ROOT / "licenses").as_posix())
            for name, data in extra.items():
                z.writestr(name, data)

    def test_substituted_payload_with_correct_name_is_rejected(self):
        with TemporaryDirectory() as d:
            apk = Path(d) / "app.apk"
            path = "lib/arm64-v8a/libffmpeg.so"
            self.apk(apk, {path: b"different binary"})
            expected = {path: hashlib.sha256(b"reviewed binary").hexdigest()}
            with self.assertRaisesRegex(ValueError, "APK payloads and notices mismatch"):
                bundle.verify_apk(apk, {"payloads": expected})

    def test_undeclared_payloads_outside_standard_native_directory_are_rejected(self):
        with TemporaryDirectory() as d:
            apk = Path(d) / "app.apk"
            for payload in (b"\x7fELFhidden", b"#!/usr/bin/env python3\nPK\x03\x04old-engine"):
                with self.subTest(payload=payload):
                    self.apk(apk, {"res/raw/hidden": payload})
                    with self.assertRaisesRegex(ValueError, "Undeclared native file or archive"):
                        bundle.verify_apk(apk, {"payloads": {}})

    def test_apk_may_package_only_some_complete_abis(self):
        tools = ("python", "ffmpeg")
        locked = {f"lib/{abi}/lib{tool}.so": hashlib.sha256(f"{abi} {tool}".encode()).hexdigest()
                  for abi in ("arm64-v8a", "x86_64") for tool in tools}
        with TemporaryDirectory() as d:
            apk = Path(d) / "app.apk"
            self.apk(apk, {f"lib/arm64-v8a/lib{tool}.so": f"arm64-v8a {tool}".encode() for tool in tools})
            self.assertEqual(bundle.verify_apk(apk, {"payloads": locked}), ["arm64-v8a"])
            for files, error in (({"lib/arm64-v8a/libpython.so": b"arm64-v8a python"}, "mismatch: lib/arm64-v8a/libffmpeg.so"),
                                 ({}, "No supported native ABI")):
                with self.subTest(error=error):
                    self.apk(apk, files)
                    with self.assertRaisesRegex(ValueError, error):
                        bundle.verify_apk(apk, {"payloads": locked})


if __name__ == "__main__":
    unittest.main()
