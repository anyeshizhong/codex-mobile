"""Offline packaging checks for the ARM64 release. No phone or network required."""
import struct
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from tools import terminal_deps as deps


ROOT = Path(__file__).resolve().parents[1]
APK = ROOT / "Suixing121.apk"


class TermuxBuildTest(unittest.TestCase):
    def test_hardware_builtins(self):
        for path in (APK, ROOT/"Suixing121-portable.apk"):
            with self.subTest(path=path):
                if not path.is_file():
                    self.skipTest("build first")
                with ZipFile(path) as apk:
                    self.assertIn(b"Ch34xSerialDriver;", apk.read("classes.dex"))
                    self.assertIn("assets/usb-serial-LICENSE.txt", apk.namelist())
                    for name in ("external", "serial"):
                        self.assertIn(f"res/raw/{name}.html", apk.namelist())

    def test_reject_wrong_revision_before_extracting(self):
        with tempfile.TemporaryDirectory() as d, patch.object(deps, "CACHE", Path(d)):
            (Path(d) / "upstream").mkdir()
            with patch.object(deps.subprocess, "check_output", return_value="other\n"), \
                    patch.object(deps.subprocess, "run") as run:
                with self.assertRaisesRegex(ValueError, "revision"):
                    deps.dependencies()
                run.assert_not_called()

    @unittest.skipUnless((ROOT/"Suixing121-portable.apk").is_file(), "build portable first")
    def test_portable_has_no_native_dependency(self):
        with ZipFile(ROOT/"Suixing121-portable.apk") as apk:
            self.assertFalse(any(n.startswith("lib/") for n in apk.namelist()))
            self.assertNotIn("assets/runtime.zip", apk.namelist())
            self.assertIn(b"Llocal/suixing/codex/Main;", apk.read("classes.dex"))

    @unittest.skipUnless(APK.is_file(), "build first")
    def test_16k_load_segments(self):
        with ZipFile(APK) as apk, ZipFile(BytesIO(apk.read("assets/runtime.zip"))) as runtime:
            for archive in (apk, runtime):
                for name in archive.namelist():
                    if not name.endswith(".so"):
                        continue
                    data = archive.read(name)
                    self.assertEqual(data[:6], b"\x7fELF\x02\x01")
                    offset = struct.unpack_from("<Q", data, 32)[0]
                    size, count = struct.unpack_from("<HH", data, 54)
                    for pos in range(offset, offset+size*count, size):
                        if struct.unpack_from("<I", data, pos)[0] == 1:
                            self.assertGreaterEqual(struct.unpack_from("<Q", data, pos+48)[0], 16384, name)

    @unittest.skipUnless(APK.is_file(), "build the Android APK first")
    def test_apk_includes_embedded_terminal_without_bootstrap(self):
        with ZipFile(APK) as apk:
            self.assertIn(deps.LIB,apk.namelist())
            lib = apk.read(deps.LIB)
            self.assertIn(b"Java_com_termux_terminal_JNI_createSubprocess", lib)
            self.assertIn(b"GPLv3", apk.read("assets/termux-LICENSE.md"))
            dex = apk.read("classes.dex")
            for name in (b"Lcom/termux/view/TerminalView;", b"Lcom/termux/terminal/TerminalSession;",
                         b"Lcom/termux/terminal/TerminalEmulator;", b"Llocal/suixing/codex/LocalTerminal;"):
                self.assertIn(name, dex)
            self.assertNotIn(b"TerminalSmoke;", dex)


if __name__ == "__main__":
    unittest.main()
