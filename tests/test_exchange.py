"""File exchange and consent tests. Only temporary directories and synthetic data."""
import base64
import hashlib
import os
from pathlib import Path
import socket
import tempfile
import threading
from concurrent.futures import ThreadPoolExecutor
import unittest
from unittest.mock import patch
import uuid

from pc.codex import codex_rpc, phone_tools
from pc.bridge import exchange, jobs, live, sync
from tests.test_device_link import LoopbackPhone


class ExchangeTest(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root=patch.object(exchange,"ROOT",Path(tmp.name).resolve()/"Exchange")
        root.start()
        self.addCleanup(root.stop)
        self.rid=str(uuid.uuid4())

    def request(self,op,name="test.bin",data=b"",**extra):
        p=dict(id=self.rid,op=op,name=name,data=base64.b64encode(data).decode(),
               sha256=hashlib.sha256(data).hexdigest())
        p.update(extra)
        return p

    def test_roundtrip_limit_and_collision(self):
        data=os.urandom(exchange.LIMIT)
        req=self.request("put","固件.bin",data)
        self.assertEqual(exchange.handle(req,True)["sha256"],req["sha256"])
        self.assertIn("error",exchange.handle(self.request("put","固件.bin",b"changed"),True))
        received=exchange.handle(self.request("get","固件.bin"),True)
        self.assertEqual(base64.b64decode(received["data"]),data)
        self.assertEqual(exchange.handle(self.request("list"),True)["names"],["固件.bin"])

    def test_reject_path_and_invalid_data(self):
        for name in ("../a",r"..\a","CON.txt","C:abc","x:y","file.",".hidden","a/b","a\\b","test\n"):
            self.assertIn("error",exchange.handle(self.request("put",name),True))
        for msg in [self.request("put",data=b"x"*(exchange.LIMIT+1)),
                    self.request("put",sha256="wrong"),self.request("put",id=""),
                    self.request("invalid")]:
            self.assertIn("error",exchange.handle(msg,True))
        self.assertEqual(list(exchange.folder().iterdir()),[])

    def test_disabled_blocks_reads_and_writes(self):
        for op in ("list","put","get"):
            self.assertIn("error",exchange.handle(self.request(op),False))
        self.assertFalse(exchange.ROOT.exists())

    def test_reject_hardlink(self):
        src=exchange.folder().parent/"outside.bin"
        src.write_bytes(b"outside")
        os.link(src,exchange.ROOT/"test.bin")
        self.assertIn("error",exchange.handle(self.request("get"),True))

    def test_live_exchange_after_bad_request(self):
        key=os.urandom(32)
        s,p=socket.socketpair()
        s.settimeout(4)
        p.settimeout(4)
        stop=threading.Event()
        with (patch.object(jobs,"QUEUE",exchange.ROOT.parent/"jobs"),
              patch.object(live,"watch",return_value=lambda:1),
              patch.object(sync,"snapshot",return_value={"chats":[],"drop":[]}),
              ThreadPoolExecutor(1) as pool,s,p):
            worker=pool.submit(live.session,s,key,stop,lambda:True,lambda _:None)
            phone=LoopbackPhone(p,key,None)
            self.assertTrue(phone.receive()["allow"])
            phone.send({"exchange":self.request("put",sha256="bad")})
            self.assertIn("error",phone.receive()["exchange"])
            data=os.urandom(16384)
            phone.send({"exchange":self.request("put",data=data)})
            self.assertEqual(phone.receive()["exchange"]["id"],self.rid)
            phone.send({"exchange":self.request("get")})
            self.assertEqual(base64.b64decode(phone.receive()["exchange"]["data"]),data)
            stop.set()
            phone.send({"ack":1})
            worker.result(timeout=5)


class ConsentTest(unittest.TestCase):
    def setUp(self):
        self.client=codex_rpc.Session(None)
        self.client.tid=str(uuid.uuid4())
        self.client.mobile_id=str(uuid.uuid4())
        self.args=dict(op="write",path="/sdcard/CodexWork/main.py",content="print(42)\n")
        self.meta=dict(codex_approval_kind="mcp_tool_call",tool_name="phone_files",tool_params=self.args)
        self.params=dict(threadId=self.client.tid,serverName="suixing",mode="form",_meta=self.meta)
        self.event=dict(method="mcpServer/elicitation/request",params=self.params)

    def test_approval_and_dispatched_parameters_match(self):
        with patch.object(phone_tools,"request",return_value={"allowed":True,"text":"ok"}) as ask:
            self.assertEqual(self.client.authorize(self.event)["action"],"accept")
            binding=ask.call_args.kwargs["file_consent"]
            self.assertIn(self.args["content"],ask.call_args.kwargs["details"])
            phone_tools.dispatch(self.client.mobile_id,"tools/call",dict(name="phone_files",arguments=self.args))
            self.assertEqual(binding,ask.call_args.kwargs["details"])
            for change in (dict(op="read"),dict(path="/sdcard/other"),dict(content="print(43)")):
                self.assertNotEqual(binding,phone_tools.file_details(dict(self.args,**change)))

    def test_no_grant_for_other_servers_or_commands(self):
        with patch.object(phone_tools,"request",return_value={"allowed":True}) as ask:
            self.params["serverName"]="other"
            self.assertEqual(self.client.authorize(self.event)["action"],"decline")
            ask.assert_not_called()
            self.params["serverName"]="suixing"
            self.meta.update(tool_name="termux_exec",tool_params={"command":"python -V"})
            self.client.authorize(self.event)
            self.assertNotIn("file_consent",ask.call_args.kwargs)

    def test_no_truncation_or_partial_file(self):
        self.args["content"]="汉"*8001
        with patch.object(phone_tools,"request") as ask:
            self.assertEqual(self.client.authorize(self.event)["action"],"decline")
            result=phone_tools.dispatch(self.client.mobile_id,"tools/call",dict(name="phone_files",arguments=self.args))
            self.assertTrue(result["isError"])
            self.assertIn("8000",result["content"][0]["text"])
            ask.assert_not_called()

    def test_phone_runtime_uses_only_embedded_tools(self):
        names={t["name"] for t in phone_tools.runtime_tools()}
        self.assertEqual(names,{"phone_check","phone_verify","phone_run","phone_apps",
                                "phone_photo","phone_record","phone_files"})


if __name__=="__main__":
    unittest.main()
