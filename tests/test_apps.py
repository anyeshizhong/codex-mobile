"""App MCP uses a paired phone receipt, validates input and rejects obsolete versions."""
import json
from pathlib import Path
import tempfile
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from unittest.mock import patch

from pc.codex import codex_rpc, phone_tools
from pc.bridge import jobs
from tests.test_bridge import fake_mail


class AppTools(unittest.TestCase):
    def test_serial_actions(self):
        def validate(**payload):
            return phone_tools.app_details(dict(op="call",id="serial",version=1,input=payload))
        self.assertIn("espSync",validate(op="espSync"))
        self.assertIn("espBoot",validate(op="espBoot"))
        for op in ("espSync","espIdentify"):
            for mode in ("auto","manual"):
                self.assertIn(mode,validate(op=op,mode=mode))
        self.assertIn("PING",validate(op="exchange",text="PING\r\n"))
        for bad in (dict(op="espSync",baudRate=9600),dict(op="exchange",text="A\nB"),
                    dict(op="espSync",mode=None),dict(op="espIdentify",mode="other"),
                    dict(op="espBoot",mode="auto"),dict(op="espBoot",baudRate=9600),
                    dict(op="espIdentify",address=0),dict(op="espProbe",mode="auto"),
                    dict(op="exchange",text="X"*129),dict(op="exchange",text=""),
                    dict(op="read",text="PING"),dict(op="exchange",text="A",dtr=True),dict(op="flash")):
            with self.assertRaises(ValueError):
                validate(**bad)

    def test_hardware_only_permits_bounded_reads(self):
        for app, payload in [("serial",{}),("serial",{"baudRate":115200}),
                             ("external",{"op":"list"}),("external",{"op":"read","path":"数据/log.txt"})]:
            args=dict(op="call",id=app,version=1,input=payload)
            self.assertEqual(json.loads(phone_tools.app_details(args)),args)
        for app, payload in [("serial",{"write":"PING"}),("serial",{"baudRate":True}),
                             ("external",{"op":"write","path":"a"}),("external",{"op":"read"}),
                             ("external",{"op":"read","path":"../secret"}),("external",{"op":"list","path":"/storage"})]:
            with self.assertRaises(ValueError):
                phone_tools.app_details(dict(op="call",id=app,version=1,input=payload))
        self.assertIn("独立 APK",codex_rpc.MOBILE_CONTEXT)
        self.assertIn("独立 APK",codex_rpc.APP_CONTEXT)
        for context in (codex_rpc.MOBILE_CONTEXT, codex_rpc.APP_CONTEXT):
            self.assertIn('{"op":"list","path":""}', context)
            self.assertIn("不要求授权整张卡", context)

    def test_metadata_only_request(self):
        self.assertEqual(json.loads(phone_tools.app_details({"op":"list"})),{"op":"list"})
        self.assertNotIn("phone_apps",{x["name"] for x in phone_tools.NATIVE_TOOLS})
        with self.assertRaises(ValueError):
            phone_tools.dispatch("x","tools/call",dict(name="phone_apps",arguments={"op":"list"}))

    def test_app_discovery_on_mobile_and_shared_turns(self):
        from pc.codex import desktop_mcp
        for init,listing in (
            (phone_tools.dispatch(None,"initialize",{},runtime=True),
             phone_tools.dispatch(None,"tools/list",{},runtime=True)),
            (desktop_mcp.dispatch("initialize",{}),desktop_mcp.dispatch("tools/list",{}))
        ):
            self.assertIn(codex_rpc.APP_CONTEXT,init["instructions"])
            self.assertIn("phone_apps",{t["name"] for t in listing["tools"]})
        self.assertTrue(codex_rpc.RUNTIME_CONTEXT.startswith(codex_rpc.APP_CONTEXT))

    def test_versioned_action_arguments(self):
        key=fake_mail()["id"]
        call=dict(op="call",id=key,version=2,input={"rpm":100})
        for args in (call,dict(op="open",id=key,version=1),
                     dict(call,id="pendulum",input={"cm":120})):
            self.assertEqual(json.loads(phone_tools.app_details(args)),args)
        for bad in (None,{},{"op":"delete"},{"op":"list","input":{}},dict(call,id="meter"),
                    dict(call,version=True),dict(call,version=0),dict(call,id="external.app"),
                    dict(call,input={"n":"量"*1400}),dict(call,op="open"),dict(call,code="print(1)"),
                    dict(call,id="pendulum",input={"cm":300}),dict(call,input={"x":float("nan")})):
            with self.assertRaises(ValueError):
                phone_tools.app_details(bad)

    def test_permission_scope(self):
        client=codex_rpc.Session(None)
        client.tid,client.turn_id,client.mobile_id="chat","turn","msg"
        meta=dict(codex_approval_kind="mcp_tool_call",tool_name="phone_apps",tool_params={"op":"list"})
        def approve(**overrides):
            params=dict(threadId=client.tid,turnId=client.turn_id,mode="form",serverName="suixing",_meta=meta)
            params.update(overrides)
            return client.authorize(dict(method="mcpServer/elicitation/request",params=params))
        self.assertEqual(approve()["action"],"decline")
        client.runtime=True
        self.assertEqual(approve()["action"],"accept")
        self.assertIsNone(approve(turnId="old"))
        self.assertEqual(approve(mode="url")["action"],"decline")
        self.assertEqual(approve(_meta=dict(meta,tool_params={"op":"remove"}))["action"],"decline")

    def test_matching_round_trip_and_legacy_peer(self):
        with tempfile.TemporaryDirectory() as folder,patch.object(jobs,"QUEUE",Path(folder)),ThreadPoolExecutor(1) as pool:
            for version in (0,1):
                mail=dict(fake_mail(),probe=True,phoneTools=4,appApi=version)
                mid=mail["id"]
                jobs.write(jobs.QUEUE/(mid+".job"),dict(state="running",info="active"))
                args=dict(op="call",id="pendulum",version=1,input={"cm":120})
                task=pool.submit(phone_tools.dispatch,mid,"tools/call",dict(name="phone_apps",arguments=args),True,True)
                try:
                    for _ in range(150):
                        if phone_tools.active(mid):break
                        time.sleep(.02)
                    self.assertNotIn("device",jobs.receive(mail,False))
                    reply=jobs.receive(mail,True)
                    if not version:
                        self.assertNotIn("device",reply)
                        self.assertTrue(task.result(timeout=3)["isError"])
                        continue
                    req=reply["device"]
                    self.assertEqual(json.loads(req["details"]),args)
                    self.assertEqual(req["rid"],jobs.receive(mail,True)["device"]["rid"])
                    self.assertFalse(phone_tools.accept(mid,dict(mid=mid,rid="old",data="wrong")))
                    self.assertTrue(phone_tools.accept(mid,dict(mid=mid,rid=req["rid"],data='{"seconds":2.274}')))
                    self.assertEqual(json.loads(task.result(timeout=3)["content"][0]["text"]),{"seconds":2.274})
                finally:
                    jobs.cancel_wait(mid)
