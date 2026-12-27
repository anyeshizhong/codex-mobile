"""Tests for the unified Python hardware SDK (`suixing`) and DPAPI hardware bridge."""
from pathlib import Path
import io
import json
import os
import socket
import sqlite3
import threading
import time
import unittest
from contextlib import closing, redirect_stdout
from unittest.mock import patch
from tempfile import TemporaryDirectory

from pc.bridge import hardware_bridge, jobs, live, sync
from suixing import Phone
from suixing.__main__ import main as cli_main
from tests.test_device_link import LoopbackPhone


class HardwareBridgeAndSdkTests(unittest.TestCase):
    def test_sdk_namespaces_and_parameters(self):
        calls = []

        def fake_transport(cap, op, params, timeout=15.0):
            calls.append((cap, op, params, timeout))
            if cap == "device" and op == "capabilities":
                return {"model": "K40", "capabilities": ["device", "usb", "sensors", "serial", "storage"]}
            if cap == "usb" and op == "list":
                return {"devices": [{"deviceId": 1001, "vendorId": 0x1A86, "productId": 0x7523}]}
            if cap == "sensors" and op == "list":
                return {"sensors": [{"name": "acc", "type": 1}]}
            if cap == "sensors" and op == "sample":
                return {"sensor": "acc", "count": 2, "samples": [[1000, 0.1, 0.2, 9.8], [2000, 0.1, 0.2, 9.8]]}
            if cap == "serial" and op == "read":
                return {"deviceId": 1001, "baudRate": 115200, "bytes": 10, "text": "SX32-OK 0\n"}
            if cap == "serial" and op == "exchange":
                return {"deviceId": 1001, "baudRate": 115200, "bytes": 3, "text": "OK\n"}
            if cap == "serial" and op == "esp_identify":
                return {"deviceId": 1001, "synced": True, "magicHex": "0x00f01d83"}
            if cap == "storage" and op == "list":
                return {"items": [{"name": "a.bin", "size": 12}]}
            if cap == "storage" and op == "verify":
                return {"name": "a.bin", "size": 12, "sha256": "0" * 64}
            raise AssertionError(f"Unexpected call {(cap, op, params)}")

        phone = Phone.connect(verify=True, transport=fake_transport)
        self.assertEqual(phone.usb.list()[0]["deviceId"], 1001)
        self.assertEqual(phone.sensors.list()[0]["type"], 1)
        sample = phone.sensors.sample("accelerometer", rate=100, duration=1.5)
        self.assertEqual(sample["count"], 2)
        self.assertEqual(phone.serial.read(baudrate=115200, duration=2.0)["text"], "SX32-OK 0\n")
        self.assertEqual(phone.serial.exchange("AT\r\n")["text"], "OK\n")
        self.assertTrue(phone.esp32.identify()["synced"])
        self.assertEqual(phone.storage.list()["items"][0]["name"], "a.bin")
        self.assertEqual(phone.storage.verify("a.bin")["size"], 12)

        self.assertEqual(calls[0][:2], ("device", "capabilities"))
        self.assertEqual(calls[3][2], {"rateHz": 100, "durationMs": 1500, "sensor": "accelerometer"})

    def test_hardware_bridge_roundtrip_and_errors(self):
        with TemporaryDirectory() as tmp:
            hw_dir = Path(tmp) / "hardware"
            with patch.object(hardware_bridge, "HW_DIR", hw_dir):
                dispatched = set()
                stop = threading.Event()

                def responder():
                    deadline = time.monotonic() + 3.0
                    while not stop.is_set() and time.monotonic() < deadline:
                        reqs = hardware_bridge.pending_requests(dispatched)
                        for rid, req in reqs:
                            dispatched.add(rid)
                            if req["op"] == "fail":
                                hardware_bridge.deliver_reply({"id": rid, "ok": False, "error": "串口被占用"})
                            else:
                                hardware_bridge.deliver_reply({
                                    "id": rid,
                                    "ok": True,
                                    "result": {"echo": req["cap"] + "." + req["op"], "params": req["params"]},
                                })
                        stop.wait(0.02)

                t = threading.Thread(target=responder, daemon=True)
                t.start()
                try:
                    res = hardware_bridge.call("serial", "read", {"baudRate": 115200}, timeout=2.0)
                    self.assertEqual(res["echo"], "serial.read")
                    self.assertEqual(res["params"]["baudRate"], 115200)

                    with self.assertRaisesRegex(RuntimeError, "串口被占用"):
                        hardware_bridge.call("serial", "fail", timeout=2.0)

                    self.assertEqual(list(hw_dir.iterdir()), [])
                finally:
                    stop.set()
                    t.join(timeout=1.0)

    def test_e2e_sx3_live_session_and_cli_simulation(self):
        key = os.urandom(32)
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            with closing(sqlite3.connect(root / "state_5.sqlite")) as db:
                db.execute("CREATE TABLE threads(id TEXT,title TEXT,updated_at INT,archived INT)")
                db.commit()
            with closing(sqlite3.connect(root / "thread_history_1.sqlite")) as db:
                db.execute("CREATE TABLE thread_turns(thread_id TEXT,turn_id TEXT,rollout_ordinal INT,status TEXT)")
                db.execute("CREATE TABLE thread_items(thread_id TEXT,turn_id TEXT,rollout_ordinal INT,item_type TEXT,item_json TEXT)")
                db.commit()

            hw_dir = root / "hardware"
            queue_dir = root / "jobs"
            stop = threading.Event()
            allow_flag = True
            handled_calls = []

            srv = socket.create_server(("127.0.0.1", 0))
            port = srv.getsockname()[1]
            pc_sock = socket.create_connection(("127.0.0.1", port), timeout=5)
            phone_sock, _ = srv.accept()
            srv.close()
            pc_sock.settimeout(5)
            phone_sock.settimeout(5)

            def phone_loop():
                phone = LoopbackPhone(phone_sock, key, None)
                while not stop.is_set():
                    try:
                        pkt = phone.receive()
                    except (OSError, TimeoutError):
                        break
                    hw = pkt.get("hardwareCall")
                    if not hw:
                        continue
                    handled_calls.append((hw["cap"], hw["op"], hw.get("params", {})))
                    rid = hw["id"]
                    if not allow_flag:
                        phone.send({"hardwareReply": {"id": rid, "ok": False, "error": "电脑未获手机硬件调用授权"}})
                        continue
                    cap, op, params = hw["cap"], hw["op"], hw.get("params", {})
                    if (cap, op) == ("device", "capabilities"):
                        res = {"model": "Redmi K40", "capabilities": ["device", "usb", "sensors", "serial", "storage"]}
                    elif (cap, op) == ("usb", "list"):
                        res = {"devices": [{"deviceId": 1002, "vendorId": 0x1A86, "productId": 0x7523, "serialSupported": True}]}
                    elif (cap, op) == ("sensors", "sample"):
                        res = {"sensor": "BMI26X Accelerometer", "count": 3, "samples": [[1, 0.0, 0.1, 9.8], [2, 0.0, 0.1, 9.8], [3, 0.0, 0.1, 9.8]]}
                    elif (cap, op) == ("serial", "read"):
                        res = {"deviceId": 1002, "baudRate": params["baudRate"], "bytes": 20, "text": "SX32-OK 0\nSX32-OK 1\n", "truncated": False}
                    elif (cap, op) == ("serial", "esp_identify"):
                        res = {"deviceId": 1002, "synced": True, "magic": 0x00F01D83, "magicHex": "0x00f01d83"}
                    else:
                        phone.send({"hardwareReply": {"id": rid, "ok": False, "error": f"未知操作 {cap}.{op}"}})
                        continue
                    phone.send({"hardwareReply": {"id": rid, "ok": True, "result": res}})

            with (
                patch.object(hardware_bridge, "HW_DIR", hw_dir),
                patch.object(jobs, "QUEUE", queue_dir),
                patch.object(jobs, "CODEX", root),
                patch.object(sync, "CODEX", root),
                patch.object(sync, "snapshot", return_value={"chats": [], "drop": []}),
            ):
                phone_thread = threading.Thread(target=phone_loop, daemon=True)
                live_thread = threading.Thread(
                    target=live.session,
                    args=(pc_sock, key, stop, lambda: allow_flag, lambda _msg: None),
                    daemon=True,
                )
                phone_thread.start()
                live_thread.start()
                try:
                    phone = Phone.connect(timeout=5.0)
                    caps = phone.capabilities()
                    self.assertEqual(caps["model"], "Redmi K40")
                    self.assertEqual(phone.usb.list()[0]["vendorId"], 0x1A86)
                    samples = phone.sensors.sample("accelerometer", rate=100, duration=0.2)
                    self.assertEqual(samples["count"], 3)
                    serial_out = phone.serial.read(baudrate=115200, duration=0.2)
                    self.assertIn("SX32-OK 1", serial_out["text"])
                    esp = phone.esp32.identify(mode="auto")
                    self.assertEqual(esp["magicHex"], "0x00f01d83")

                    buf = io.StringIO()
                    with redirect_stdout(buf):
                        cli_main(["capabilities"])
                    self.assertEqual(json.loads(buf.getvalue())["model"], "Redmi K40")

                    allow_flag = False
                    with self.assertRaisesRegex(RuntimeError, "电脑未获手机硬件调用授权"):
                        phone.serial.read(baudrate=115200, duration=0.2)
                finally:
                    stop.set()
                    for sock in (pc_sock, phone_sock):
                        try:
                            sock.close()
                        except OSError:
                            pass
                    live_thread.join(timeout=2.0)
                    phone_thread.join(timeout=2.0)

            self.assertGreaterEqual(len(handled_calls), 7)


if __name__ == "__main__":
    unittest.main()
