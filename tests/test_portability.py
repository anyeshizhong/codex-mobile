import subprocess
import unittest
from unittest.mock import call, patch

import sync


class PortabilityTest(unittest.TestCase):
    def test_profile_paths(self):
        self.assertEqual(sync.phone_folder(""), sync.ROOT / "private")
        self.assertEqual(sync.phone_folder("New1"), sync.ROOT / "private/phone-new1")
        for name in ("../private", "/x", "x:y", "a"*33):
            with self.assertRaises(ValueError):
                sync.phone_folder(name)

    def test_explicit_target(self):
        with patch.object(sync, "SERIAL", "second"), patch.object(sync, "_adb") as run:
            sync.adb("shell", "id")
            run.assert_called_once_with("-s", "second", "shell", "id")

    def test_forward_stays_on_same_device(self):
        with patch.object(sync, "SERIAL", ""), patch.object(sync, "_adb",
                side_effect=["phoneA", "34567", ""]) as run, patch.object(sync.socket, "create_connection"):
            with sync.connection("usb", ""):
                pass
            self.assertEqual(run.call_args_list, [
                call("-d", "get-serialno"),
                call("-s", "phoneA", "forward", "tcp:0", f"tcp:{sync.PORT}"),
                call("-s", "phoneA", "forward", "--remove", "tcp:34567")])

    def test_no_guess_when_usb_ambiguous_or_not_authorized(self):
        for error, hint in [(b"more than one device", "多台"), (b"device unauthorized", "解锁")]:
            failure = subprocess.CompletedProcess([], 1, b"", error)
            with patch.object(sync, "SERIAL", ""), patch.object(sync.subprocess, "run", return_value=failure) as run:
                with self.assertRaisesRegex(RuntimeError, hint):
                    sync.adb("shell", "id")
                self.assertEqual(run.call_count, 1)
