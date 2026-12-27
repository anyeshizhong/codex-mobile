"""Loopback test with a synthetic camera payload. No real devices, credentials, or Codex."""
import base64
import gzip
import json
import os
import socket
import struct
import tempfile
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from pc.bridge import jobs, live, sync
from pc.codex import phone_tools
from tests.test_bridge import fake_mail


class LoopbackPhone:
    def __init__(self,s,key,mail,mailbox=None):
        self.s=s
        self.crypto=AESGCM(key)
        challenge=os.urandom(32)
        s.sendall(challenge)
        hello=self.read(challenge+b"\x00")
        assert hello[:3]==b"SX3"
        self.prefix=challenge+hello[3:]
        self.rx,self.tx=0,1
        self.send({"versions":{},"mail":mail,"mailbox":mailbox or []})

    def read(self,aad):
        n,=struct.unpack(">I",sync.get_bytes(self.s,4))
        raw=sync.get_bytes(self.s,n)
        return self.crypto.decrypt(raw[:12],raw[12:],aad)

    def receive(self):
        data=self.read(self.prefix+struct.pack(">Q",self.rx))
        self.rx+=2
        return json.loads(gzip.decompress(data))

    def send(self,packet):
        nonce=os.urandom(12)
        wire=nonce+self.crypto.encrypt(nonce,json.dumps(packet).encode(),self.prefix+struct.pack(">Q",self.tx))
        self.tx+=2
        self.s.sendall(struct.pack(">I",len(wire))+wire)


class DeviceLinkTest(unittest.TestCase):
    def test_saved_bluetooth_label_before_device_enumeration(self):
        address = "AA:BB:CC:DD:EE:FF"
        self.assertEqual(sync.bluetooth_address("手机 · 测试 · " + address), address)
        self.assertEqual(sync.bluetooth_address(" " + address + " "), address)
        self.assertEqual(sync.bluetooth_address(""), "")


    def test_disconnect_after_accept_reconnect_without_duplicate_execution(self):
        mail = fake_mail()
        probe = {k: mail[k] for k in ("thread", "id", "kind")}
        key = os.urandom(32)
        with (
            tempfile.TemporaryDirectory() as folder,
            patch.object(jobs,"QUEUE",Path(folder)),
            patch.object(jobs,"pack",lambda d:json.dumps(d).encode()),
            patch.object(jobs,"load",lambda p:json.loads(p.read_bytes())),
            patch.object(jobs.subprocess,"Popen") as launch,
            patch.object(live,"watch",return_value=lambda:1),
            patch.object(sync,"snapshot",return_value={"chats":[],"drop":[]}),
            ThreadPoolExecutor(1) as pool
        ):
            stop=threading.Event()
            s,p=socket.socketpair()
            with s,p:
                s.settimeout(4)
                p.settimeout(4)
                worker=pool.submit(live.session,s,key,stop,lambda:True,lambda _:None)
                phone=LoopbackPhone(p,key,mail)
                self.assertEqual(phone.receive()["answer"]["state"],"running")
                # No ACK. Let the original worker finish while the radio is off.
                p.close()
                with self.assertRaises(OSError):
                    worker.result(timeout=5)
            path=jobs.QUEUE/(mail["id"]+".job")
            jobs.write(path,dict(state="done",canonical=mail["thread"],info="ok",stream="once"))
            for payload,mailbox in ((None,[probe]),(mail,[])):
                stop=threading.Event()
                s,p=socket.socketpair()
                with s,p:
                    s.settimeout(4)
                    p.settimeout(4)
                    worker=pool.submit(live.session,s,key,stop,lambda:True,lambda _:None)
                    phone=LoopbackPhone(p,key,payload,mailbox)
                    answer=phone.receive()["answer"]
                    self.assertEqual((answer["id"],answer["state"],answer["replace"]),
                                     (mail["id"],"done","once"))
                    stop.set()
                    phone.send({"ack":1})
                    worker.result(timeout=5)
            launch.assert_called_once()

    def test_switch_chats_and_cancel_only_a(self):
        a,b=fake_mail(),fake_mail()
        with tempfile.TemporaryDirectory() as folder,patch.object(jobs,"QUEUE",Path(folder)),patch.object(jobs,"pack",lambda d:json.dumps(d).encode()),patch.object(jobs,"load",lambda p:json.loads(p.read_bytes())),patch.object(live,"watch",return_value=lambda:1),patch.object(sync,"snapshot",return_value={"chats":[],"drop":[]}),ThreadPoolExecutor(1) as pool:
            for m in (a,b):
                jobs.write(jobs.QUEUE/(m["id"]+".job"),dict(state="running",info="active",stream=m["thread"]))
            key=os.urandom(32)
            s,p=socket.socketpair()
            s.settimeout(3);p.settimeout(3)
            stop=threading.Event()
            with s,p:
                worker=pool.submit(live.session,s,key,stop,lambda:True,lambda s:None)
                phone=LoopbackPhone(p,key,a)
                self.assertEqual(phone.receive()["answer"]["replace"],a["thread"])
                phone.send({"mail":b})
                self.assertEqual(phone.receive()["answer"]["replace"],b["thread"])
                phone.send({"cancelWait":a["id"]})
                self.assertEqual(phone.receive()["cancelAck"],a["id"])
                self.assertTrue((jobs.QUEUE/(a["id"]+".cancel")).exists())
                self.assertFalse((jobs.QUEUE/(b["id"]+".cancel")).exists())
                jobs.write(jobs.QUEUE/(b["id"]+".job"),dict(state="done",info="ok",stream=b["thread"]+"B"))
                event=phone.receive()["answer"]
                self.assertEqual((event["id"],event["append"]),(b["id"],"B"))
                jobs.write(jobs.QUEUE/(a["id"]+".job"),dict(state="error",info="canceled"))
                self.assertEqual(phone.receive()["answer"]["id"],a["id"])
                stop.set();phone.send({"ack":1})
                worker.result(timeout=3)

    def test_reconnect_while_in_camera(self):
        mail=fake_mail()
        mail.update(phoneTools=1,image="",text="打开手机摄像头")
        mid=mail["id"]
        key=os.urandom(32)
        image=base64.b64encode(b"\xff\xd8\xff"+os.urandom(999997)).decode()
        with tempfile.TemporaryDirectory() as folder,patch.object(jobs,"QUEUE",Path(folder)),patch.object(jobs,"pack",lambda d:json.dumps(d).encode()),patch.object(jobs,"load",lambda p:json.loads(p.read_bytes())),patch.object(live,"watch",return_value=lambda:1),patch.object(sync,"snapshot",return_value={"chats":[],"drop":[]}),ThreadPoolExecutor(3) as pool:
            jobs.write(jobs.QUEUE/(mid+".job"),{"state":"running","info":"等待设备"})
            task=pool.submit(phone_tools.request,mid,"camera",6)
            for _ in range(100):
                if phone_tools.active(mid):break
                time.sleep(.01)
            rid=phone_tools.active(mid)["rid"]
            for attempt in (1,2):
                s,p=socket.socketpair()
                s.settimeout(3);p.settimeout(3)
                stop=threading.Event()
                with s,p:
                    worker=pool.submit(live.session,s,key,stop,lambda:True,lambda s:None)
                    phone=LoopbackPhone(p,key,mail)
                    self.assertEqual(phone.receive()["answer"]["device"]["rid"],rid)
                    if attempt==2:
                        phone.send({"deviceReply":{"rid":rid,"mid":mid,"data":image}})
                        self.assertEqual(phone.receive()["deviceAck"],rid)
                        self.assertEqual(task.result()["image"],image)
                    stop.set()
                    phone.send({"ack":2})
                    worker.result(timeout=3)


if __name__=="__main__":
    unittest.main()
