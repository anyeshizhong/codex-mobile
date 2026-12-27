"""Mobile device checks. Only synthetic data and temporary jobs, no live model."""
import json
import os
from pathlib import Path
import socket
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
import unittest
from unittest.mock import patch

from pc.codex import codex_rpc, phone_tools
from pc.bridge import jobs, live, sync
from tests.test_bridge import fake_mail
from tests.test_device_link import LoopbackPhone


class PhoneChecks(unittest.TestCase):
    def test_version_gate(self):
        mid=fake_mail()["id"]
        for enabled in (False,True):
            _,args=phone_tools.command(mid,enabled)
            self.assertEqual("--phone-checks" in args,enabled)
            names={t["name"] for t in phone_tools.dispatch(mid,"tools/list",{},enabled)["tools"]}
            self.assertEqual({"phone_check","phone_verify"}<=names,enabled)
        with self.assertRaises(ValueError):
            phone_tools.dispatch(mid,"tools/call",{"name":"phone_check","arguments":{"query":"usb"}})

    def test_argument_boundaries(self):
        for q in ("battery","storage","sensors","usb","workspace"):
            self.assertEqual(phone_tools.check_details("phone_check",dict(query=q)),dict(query=q))
        for args in (None,{},dict(query="verify"),dict(query="shell"),dict(query="usb",path="/"),dict(query=[])):
            with self.assertRaises(ValueError):
                phone_tools.check_details("phone_check",args)
        ok={"name":"固件.bin","expected_sha256":"A1"*32}
        self.assertEqual(phone_tools.check_details("phone_verify",ok),dict(query="verify",**ok))
        for name in ("","..",".hidden","x/y","y\\x","x:b","x\nb","a\u202eb","x"*161," a",False):
            with self.assertRaises(ValueError):
                phone_tools.check_details("phone_verify",{"name":name})
        for args in (dict(expected_sha256="x"*64),dict(expected_sha256=""),dict(op="write")):
            with self.assertRaises(ValueError):
                phone_tools.check_details("phone_verify",dict(name="x",**args))

    def test_approval_is_scoped(self):
        s=codex_rpc.Session(None)
        s.tid,s.turn_id,s.mobile_id="chat","turn","msg"
        meta=dict(codex_approval_kind="mcp_tool_call",tool_name="phone_check",tool_params={"query":"usb"})
        def approve(**overrides):
            params=dict(threadId=s.tid,turnId=s.turn_id,mode="form",serverName="suixing",_meta=meta)
            params.update(overrides)
            return s.authorize(dict(method="mcpServer/elicitation/request",params=params))
        with patch.object(phone_tools,"request",return_value={"allowed":False}) as ask:
            self.assertEqual(approve()["action"],"decline")
            s.native_checks=True
            self.assertEqual(approve()["action"],"accept")
            self.assertEqual(approve(_meta=dict(meta,tool_name="phone_verify",tool_params={"name":"test.bin"}))["action"],"accept")
            self.assertIsNone(approve(turnId="other"))
            self.assertIsNone(approve(threadId="other"))
            for change in (dict(serverName="other"),dict(mode="url"),dict(mode=None),
                           dict(_meta=dict(meta,tool_params={"query":"shell"}))):
                self.assertEqual(approve(**change)["action"],"decline")
            ask.assert_not_called()
            self.assertEqual(approve(_meta=dict(meta,tool_name="termux_exec"))["action"],"decline")
            self.assertEqual(ask.call_args.args,("msg","approval"))
            self.assertEqual(s.authorize(dict(method="item/commandExecution/requestApproval",
                params=dict(threadId="chat",turnId="turn",command="pwd")))["decision"],"decline")
            self.assertEqual(ask.call_count,2)

    def test_no_termux_shortcut_and_completed_turn(self):
        mail=dict(fake_mail(),kind="new",text="检查手机电量",phoneTools=3,image="")
        with (patch.object(codex_rpc,"connect") as connect,patch.object(jobs,"codex_path",return_value="exe"),
              patch.object(phone_tools,"request") as request):
            rpc=connect.return_value.__enter__.return_value
            rpc.turn.return_value="ok"
            rpc.turn_id="turn"
            result={}
            jobs.submit(mail,completed=result)
            request.assert_not_called()
            self.assertTrue(connect.call_args.kwargs["native_checks"])
            self.assertEqual(result,{"turn":"turn"})
            request.return_value={"text":"test"}
            jobs.submit(dict(mail,phoneTools=2))
            request.assert_called_once_with(mail["id"],"battery")

    def test_tool_errors_stay_in_chat(self):
        with patch.object(phone_tools,"request",side_effect=RuntimeError("本机检查已关闭")):
            response=phone_tools.dispatch("msg","tools/call",dict(name="phone_check",arguments={"query":"battery"}),True)
            self.assertTrue(response["isError"])
            self.assertIn("已关闭",response["content"][0]["text"])

    def test_two_checks_reconnect_and_isolated_replies(self):
        key=os.urandom(32)
        mails=[dict(fake_mail(),phoneTools=3,probe=True) for _ in range(2)]
        with (tempfile.TemporaryDirectory() as folder,patch.object(jobs,"QUEUE",Path(folder)),
              patch.object(live,"watch",return_value=lambda:1),
              patch.object(sync,"snapshot",return_value={"chats":[],"drop":[]}),
              ThreadPoolExecutor(3) as pool):
            tasks={}
            for m,q in zip(mails,("battery","usb")):
                mid=m["id"]
                jobs.write(jobs.QUEUE/(mid+".job"),dict(state="running",info="active"))
                tasks[mid]=pool.submit(phone_tools.request,mid,"phone_check",8,json.dumps({"query":q}))
            for _ in range(200):
                if all(phone_tools.active(mid) for mid in tasks):break
                time.sleep(.01)
            for m in mails:
                self.assertNotIn("device",jobs.receive(m,False))
                self.assertNotIn("device",jobs.receive(dict(m,phoneTools=2),True))
            saved={}
            for attempt in range(2):
                stop=threading.Event()
                s,p=socket.socketpair()
                s.settimeout(4)
                p.settimeout(4)
                with s,p:
                    worker=pool.submit(live.session,s,key,stop,lambda:True,lambda _:None)
                    phone=LoopbackPhone(p,key,None,mails)
                    for _ in mails:
                        answer=phone.receive()["answer"]
                        self.assertIn("正在",answer["info"])
                        req=answer["device"]
                        self.assertEqual(req["mid"],answer["id"])
                        self.assertEqual(saved.setdefault(req["mid"],req["rid"]),req["rid"])
                    if attempt:
                        a,b=tasks
                        self.assertFalse(phone_tools.accept(a,dict(mid=a,rid=saved[b],data="wrong")))
                        self.assertFalse(phone_tools.accept(a,dict(mid=b,rid=saved[a],data="wrong")))
                        for mid in (b,a):
                            phone.send({"deviceReply":dict(mid=mid,rid=saved[mid],data=mid)})
                            self.assertEqual(phone.receive()["deviceAck"],saved[mid])
                        for mid,task in tasks.items():
                            self.assertEqual(task.result(timeout=3),{"text":mid})
                    stop.set()
                    phone.send({"ack":2})
                    worker.result(timeout=4)

    def test_receipt_cleanup_while_poller_has_file_open(self):
        path=Path("mock.ask")
        busy=PermissionError("sharing violation")
        busy.winerror=32
        with patch.object(Path,"unlink",side_effect=[busy,None]) as remove:
            phone_tools._remove_receipt(path)
            self.assertEqual(remove.call_count,2)
        with patch.object(Path,"unlink",side_effect=PermissionError("access denied")) as remove:
            with self.assertRaises(PermissionError):
                phone_tools._remove_receipt(path)
            remove.assert_called_once()

    def test_bad_details_and_cancel(self):
        m=dict(fake_mail(),phoneTools=3)
        mid=m["id"]
        with tempfile.TemporaryDirectory() as d,patch.object(jobs,"QUEUE",Path(d)):
            jobs.write(jobs.QUEUE/(mid+".job"),dict(state="running",info="busy"))
            with patch.object(phone_tools,"active",return_value=dict(action="phone_check",details="invalid")):
                self.assertNotIn("device",jobs.receive(m,True))
            jobs.cancel_wait(mid)
            with self.assertRaisesRegex(RuntimeError,"取消"):
                phone_tools.request(mid,"phone_check",1)
            self.assertIsNone(phone_tools.active(mid))
