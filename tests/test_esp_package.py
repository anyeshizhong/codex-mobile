import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import uuid

from pc.esp import esp_package
from pc.bridge import exchange
from pc.codex import phone_tools


class Firmware(unittest.TestCase):
    def test_exchange_and_app_arguments(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(exchange, "ROOT", Path(tmp).resolve()):
            table = Path(tmp)/"partitions.bin"
            table.write_bytes(b"\xaa\x50"+bytes(3070))
            image = Path(tmp)/"app.bin"
            body = bytearray(128*1024)
            body[0], body[23] = 0xe9, 1
            body[32:36] = bytes.fromhex("3254cdab")
            image.write_bytes(body+hashlib.sha256(body).digest())
            meta = esp_package.prepare(table, image)
            self.assertEqual(meta, esp_package.prepare(table, image))
            self.assertEqual((Path(tmp)/meta["name"]).read_bytes(), table.read_bytes()+image.read_bytes())
            reply = exchange.handle(dict(id=str(uuid.uuid4()), op="get", name=meta["name"]), True)
            self.assertEqual(reply["sha256"], meta["sha256"])

            def validate(data):
                return json.loads(phone_tools.app_details(dict(op="call", id="serial", version=1, input=data)))
            for op in ("espCheck", "espFlash"):
                data = dict(meta, op=op)
                self.assertEqual(validate(data)["input"], data)
                if op=="espCheck":
                    self.assertEqual(validate(dict(data,mode="manual"))["input"]["mode"],"manual")
                else:
                    with self.assertRaises(ValueError):
                        validate(dict(data,mode="manual"))
                for change in (dict(name="../firmware.bin"), dict(size=True), dict(size=1048576),
                               dict(sha256="0"*64), dict(address=0), dict(baudRate=9600)):
                    with self.assertRaises(ValueError):
                        validate(dict(data, **change))
            image.write_bytes(body+bytes(32))
            with self.assertRaises(ValueError):
                esp_package.prepare(table, image)
            image.write_bytes(bytes(1048576))
            with self.assertRaises(ValueError):
                esp_package.prepare(table, image)
