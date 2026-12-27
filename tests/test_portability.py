import subprocess
import unittest
from unittest.mock import call, patch

from pc.bridge import live, sync
from pc.app import install_phone
from unittest.mock import MagicMock
from contextlib import nullcontext
from pathlib import Path
from tempfile import TemporaryDirectory


class PortabilityTest(unittest.TestCase):
    def test_setup_checks_device_without_installing(self):
        for api, abi, installed, expected in [
                ("27","arm64-v8a,armeabi-v7a","versionCode=20 minSdk=26",20),
                ("33","armeabi-v7a","Unable to find package",0)]:
            replies=["Example phone","Android",api,abi,installed]
            with patch.object(sync, "usb_serial", return_value="selected"), patch.object(sync,"adb",side_effect=replies) as adb:
                info=install_phone.inspect_phone()
            self.assertEqual(info[-1],expected)
            self.assertTrue(all(c.kwargs["serial"]=="selected" and c.args[0]=="shell" for c in adb.call_args_list))

    def test_install_failure_does_not_uninstall_or_retry(self):
        with TemporaryDirectory() as temp, patch.object(sync,"ROOT",Path(temp)):
            apk="Suixing121.apk"
            (Path(temp)/apk).touch()
            failure=subprocess.CompletedProcess([],1,b"",b"Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]")
            with patch.object(sync.subprocess,"run",return_value=failure) as run:
                with self.assertRaisesRegex(RuntimeError,"INSTALL_FAILED_UPDATE_INCOMPATIBLE"):
                    install_phone.install("selected",apk)
                self.assertEqual(run.call_count,1)
                self.assertEqual(run.call_args.args[0][1:5],["-s","selected","install","-r"])

    def test_restricted_usb_explains_local_install(self):
        with TemporaryDirectory() as temp, patch.object(sync, "ROOT", Path(temp)):
            apk = "Suixing121.apk"
            (Path(temp)/apk).touch()
            failure = subprocess.CompletedProcess([], 1, b"", b"Failure [INSTALL_FAILED_USER_RESTRICTED]")
            with patch.object(sync.subprocess, "run", return_value=failure) as run:
                with self.assertRaisesRegex(RuntimeError, "Suixing121.apk.*Download"):
                    install_phone.install("selected", apk)
                run.assert_called_once()

    def test_select_apk(self):
        self.assertEqual(install_phone.select_apk(27, "arm64-v8a,armeabi-v7a"), "Suixing121.apk")
        for abi in ("armeabi-v7a", "x86_64,x86"):
            self.assertEqual(install_phone.select_apk(33, abi), "Suixing121-portable.apk")
        with self.assertRaises(ValueError):
            install_phone.select_apk(25, "arm64-v8a")

    def test_new_phone_profile_survives_install(self):
        with TemporaryDirectory() as temp, patch.object(sync, "ROOT", Path(temp)), patch.object(sync, "PROFILE", ""):
            default = Path(temp)/"private/link.dpapi"
            default.parent.mkdir()
            default.touch()
            with patch.object(sync, "SECRET", default):
                self.assertEqual(install_phone.profile_for("old", 20), "")
                profile = install_phone.profile_for("new", 0)
                self.assertTrue(profile.startswith("usb-"))
                sync.phone_folder(profile).mkdir()
                self.assertEqual(install_phone.profile_for("new", 22), profile)

    def test_disconnect_uses_verified_wifi_before_saved_bluetooth(self):
        stop = MagicMock()
        stop.is_set.return_value = False
        connection = [nullcontext(MagicMock()), sync.UsbError("unplugged"), nullcontext(MagicMock())]
        def session(sock, key, event, allowed, report, online):
            if channel.call_count == 1:
                online({"wifi":"192.168.1.80"})
                raise ConnectionError()
            event.is_set.return_value = True
        with patch.object(sync, "connection", side_effect=connection) as conn, patch.object(live, "session", side_effect=session) as channel:
            live.automatic(b"", {"wifi":"", "bt":"saved"}, stop, lambda:True, lambda msg:None)
        self.assertEqual(conn.call_args_list, [call("usb",""),call("usb",""),call("wifi","192.168.1.80")])

    def test_automatic_skips_invalid_address_then_uses_selected_bt(self):
        stop = MagicMock()
        stop.is_set.return_value = False
        def stop_after_connect(*args):
            stop.is_set.return_value = True
        with patch.object(sync, "connection", side_effect=[sync.UsbError("none"),ValueError(),nullcontext(MagicMock())]) as conn, patch.object(live, "session", side_effect=stop_after_connect):
            live.automatic(b"", {"wifi":"invalid","bt":"saved"}, stop, lambda:True, lambda msg:None)
        self.assertEqual(conn.call_args_list[-1],call("bt","saved"))

    def test_launcher_only_switches_to_known_phone(self):
        with TemporaryDirectory() as temp, patch.object(sync, "ROOT", Path(temp)), patch.object(sync, "PROFILE", ""), patch.object(sync, "SERIAL", ""), patch.object(sync, "SECRET", Path(temp)/"private/link.dpapi"):
            default = sync.SECRET
            paired = sync.phone_folder(sync.usb_profile("new")) / "link.dpapi"
            paired.parent.mkdir(parents=True)
            paired.touch()
            with patch.object(sync, "usb_serial", return_value="old"):
                self.assertFalse(sync.detect_paired_usb())
                self.assertEqual(sync.SECRET, default)
            with patch.object(sync, "usb_serial", return_value="new"):
                self.assertTrue(sync.detect_paired_usb())
                self.assertEqual(sync.SECRET, paired)
                self.assertEqual(sync.SERIAL, "new")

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
