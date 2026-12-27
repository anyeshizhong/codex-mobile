"""Offline tests. No network, live conversation, microphone, or model request."""
import base64
from unittest.mock import MagicMock
import json
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path
import uuid
from pc.bridge import jobs, shared_thread
import sqlite3
from pc.bridge import sync
from pc.codex import codex_rpc, phone_tools
import time
from concurrent.futures import ThreadPoolExecutor
import io


def fake_mail():
    return dict(id=str(uuid.uuid4()),thread=str(uuid.uuid4()),kind="message",
                text="测试输入 $() & <text> 中文",image=base64.b64encode(b"\xff\xd8\xfftest").decode())


class Tests(unittest.TestCase):
    def test_busy_same_thread_only(self):
        mail=fake_mail()
        rpc=MagicMock()
        rpc.open.side_effect=codex_rpc.InUse()
        with patch.object(jobs,"lookup",return_value="."),patch.object(jobs,"codex_path",return_value="codex"),patch.object(codex_rpc,"connect") as conn,patch.object(shared_thread,"deliver") as deliver:
            conn.return_value.__enter__.return_value=rpc
            self.assertEqual(jobs.submit(mail),(mail["thread"],None))
            rpc.open.assert_called_once_with(".",mail["thread"])
            rpc.turn.assert_not_called()
            deliver.assert_called_once()
            args=deliver.call_args.args
            self.assertEqual(args[2:4],(mail["thread"],mail["id"]))
            self.assertEqual(args[4][1]["url"],"data:image/jpeg;base64,"+mail["image"])
            rpc.open.side_effect=RuntimeError("connection failed")
            with self.assertRaisesRegex(RuntimeError,"connection failed"):
                jobs.submit(mail)
            deliver.assert_called_once()

    def test_native_queue_receipt_and_cancel_race(self):
        for scenario in ("accepted","cancel","claimed","unknown","timeout","duplicate"):
            with self.subTest(scenario=scenario),tempfile.TemporaryDirectory() as folder:
                root=Path(folder)
                tid,mid=str(uuid.uuid4()),str(uuid.uuid4())
                cancel=root/"cancel"
                db=sqlite3.connect(root/"thread_history_1.sqlite")
                db.execute("CREATE TABLE thread_items(thread_id,item_type,item_json)")
                def insert(thread,client):
                    db.execute("INSERT INTO thread_items VALUES(?,'userMessage',?)",(thread,json.dumps({"clientId":client})))
                    db.commit()
                insert("another",mid)
                insert(tid,"other")
                if scenario=="duplicate":insert(tid,mid)
                def call(method,**kw):
                    self.assertEqual(kw["threadId"],tid)
                    if method=="thread/queue/add":
                        if scenario=="unknown":raise RuntimeError("lost receipt")
                        if scenario=="accepted":insert(tid,mid)
                        if scenario in ("cancel","claimed"):cancel.touch()
                        return {"queuedSubmission":{"id":"only-this","clientUserMessageId":mid}}
                    self.assertEqual(method,"thread/queue/delete")
                    self.assertEqual(kw["queuedSubmissionId"],"only-this")
                    if scenario=="claimed":insert(tid,mid)
                    return {"deleted":scenario!="claimed"}
                rpc=MagicMock()
                rpc.call.side_effect=call
                def deliver():
                    shared_thread.deliver(rpc,root,tid,mid,[],cancel,lambda:None,timeout=0)
                try:
                    if scenario in ("accepted","claimed","duplicate"):deliver()
                    else:
                        with self.assertRaisesRegex(RuntimeError,"核对|撤回"):deliver()
                    self.assertEqual(rpc.call.call_count,0 if scenario=="duplicate" else 1 if scenario in ("accepted","unknown") else 2)
                finally:db.close()

    def test_steer_once_to_matching_turn(self):
        with tempfile.TemporaryDirectory() as folder,patch.object(jobs,"QUEUE",Path(folder)):
            mid,sid=str(uuid.uuid4()),str(uuid.uuid4())
            jobs.write(jobs.QUEUE/(mid+".job"),dict(state="running",steerable=True))
            client=codex_rpc.Session(MagicMock())
            client.cancel_path=jobs.QUEUE/(mid+".cancel")
            client.tid="original"
            client.turn_id="active"
            client.write=MagicMock()
            self.assertTrue(jobs.request_steer(mid,sid,"change direction"))
            self.assertTrue(jobs.request_steer(mid,sid,"duplicate"))
            client.send_steers()
            client.send_steers()
            client.write.assert_called_once()
            request=client.write.call_args.args[0]
            self.assertEqual(request["method"],"turn/steer")
            self.assertEqual(request["params"]["input"][0]["text"],"change direction")
            self.assertEqual(request["params"]["expectedTurnId"],"active")
            self.assertEqual(request["params"]["threadId"],"original")
            client.steer_ack(dict(id=request["id"],result={"turnId":"active"}))
            self.assertTrue(jobs.steer_result(mid,sid))
            client.cancel_path.touch()
            self.assertFalse(jobs.request_steer(mid,str(uuid.uuid4()),"stale"))

    def test_no_replay_after_disconnect(self):
        with tempfile.TemporaryDirectory() as folder,patch.object(jobs,"QUEUE",Path(folder)),patch.object(subprocess,"Popen") as proc:
            mail=dict(fake_mail(),probe=True)
            self.assertEqual(jobs.receive(mail,True)["state"],"error")
            proc.assert_not_called()

    def test_cancel_during_generation(self):
        with tempfile.TemporaryDirectory() as folder:
            c=codex_rpc.Session(MagicMock())
            c.cancel_path=Path(folder)/"cancel"
            c.cancel_path.touch()
            c.tid="thread-A";c.turn_id="turn-A"
            c.write=MagicMock()
            c.interrupt_when_requested()
            self.assertEqual(c.write.call_args.args[0]["method"],"turn/interrupt")
            self.assertEqual(c.write.call_args.args[0]["params"],dict(threadId="thread-A",turnId="turn-A"))

    def test_approval(self):
        c=codex_rpc.Session(MagicMock())
        c.mobile_id=str(uuid.uuid4())
        c.tid="thread"
        c.turn_id="turn"
        event=dict(method="item/commandExecution/requestApproval",params=dict(threadId="thread",turnId="turn",command="example",cwd="."))
        with patch.object(phone_tools,"request",return_value={"allowed":True}) as ask:
            self.assertEqual(c.authorize(event),{"decision":"accept"})
            self.assertIn("example",ask.call_args.kwargs["details"])
            event["params"]["turnId"]="another"
            self.assertIsNone(c.authorize(event))
            ask.assert_called_once()
        event["params"]["turnId"]="turn"
        with patch.object(phone_tools,"request",side_effect=RuntimeError("timeout")):
            self.assertEqual(c.authorize(event),{"decision":"decline"})
            event["method"]="mcpServer/elicitation/request"
            event["params"].update(serverName="suixing",mode="form")
            self.assertEqual(c.authorize(event),{"action":"decline"})

    def test_device_intents(self):
        for message,action in [("打开手机摄像头","camera"),("现在可以打开手机摄像头了吗？","camera"),("请打开手机麦克风","microphone"),
                               ("帮我录音","microphone"),("用 Termux 查询电池状态","battery"),
                               ("用Termux:API查询摄像头参数","cameras"),
                               ("查看传感器列表","sensors"),("麦克风状态","mic_status")]:
            self.assertEqual(phone_tools.direct(message),action)
        for message in ("不要打开手机摄像头","打开相机是什么意思？","Termux 执行 echo test","你好"):
            self.assertIsNone(phone_tools.direct(message))
        with self.assertRaises(ValueError):
            phone_tools.dispatch(str(uuid.uuid4()),"tools/call",dict(name="termux_status",arguments=dict(query="shell")))

    def test_phone_request_binding(self):
        with tempfile.TemporaryDirectory() as folder,patch.object(jobs,"QUEUE",Path(folder)),patch.object(jobs,"pack",lambda d:json.dumps(d).encode()),patch.object(jobs,"load",lambda p:json.loads(p.read_bytes())),ThreadPoolExecutor(max_workers=1) as pool:
            for action in ["camera","microphone","battery","sensors","cameras","mic_status"]:
                mail=fake_mail()
                mid=mail["id"]
                task=pool.submit(phone_tools.request,mid,action,3)
                for i in range(100):
                    req=phone_tools.active(mid)
                    if req:break
                    time.sleep(.01)
                self.assertIsNotNone(req)
                self.assertFalse(phone_tools.accept(mid,dict(mid=mid,rid=str(uuid.uuid4()),data="wrong")))
                self.assertFalse(phone_tools.accept(mid,dict(mid=str(uuid.uuid4()),rid=req["rid"],data="wrong")))
                answer=dict(mid=mid,rid=req["rid"])
                if action=="camera":answer["data"]=mail["image"]
                elif action=="microphone":answer["error"]="取消录音"
                else:answer["data"]='{"ok":true}'
                self.assertTrue(phone_tools.accept(mid,answer))
                if action=="microphone":
                    with self.assertRaisesRegex(RuntimeError,"取消录音"):task.result()
                elif action=="camera":self.assertEqual(task.result(),{"image":mail["image"]})
                else:self.assertEqual(task.result(),{"text":answer["data"]})
                self.assertFalse(phone_tools.accept(mid,answer))
                self.assertEqual(list(Path(folder).iterdir()),[])

    def test_submission(self):
        msg=fake_mail()
        def intercept(tid,inputs,update):
            self.assertEqual(tid,msg["thread"])
            self.assertEqual(inputs[0]["text"],msg["text"])
            self.assertEqual(Path(inputs[1]["path"]).read_bytes(),base64.b64decode(msg["image"]))
            return "ok"
        with patch.object(jobs,"lookup",return_value="."),patch.object(jobs,"codex_path",return_value="codex.exe"),patch.object(codex_rpc,"connect") as connect:
            rpc=connect.return_value.__enter__.return_value
            rpc.open.return_value=msg["thread"]
            rpc.turn.side_effect=intercept
            self.assertEqual(jobs.submit(msg),(msg["thread"],"ok"))
            rpc.open.assert_called_once_with(".",msg["thread"])
            msg["kind"]="new"
            jobs.submit(msg)
            rpc.open.assert_called_with(jobs.HOME.parent,None)

    def test_stream(self):
        tid=str(uuid.uuid4())
        def event(method,**kw):
            return dict(method=method,params=dict(threadId=tid,turnId="t",**kw))
        events=[{"id":1,"result":{"thread":{"id":tid}}},
                {"id":2,"result":{"turn":{"id":"t"}}},
                event("item/reasoning/textDelta",delta="excluded"),
                event("item/agentMessage/delta",delta="你",itemId="a"),
                event("item/agentMessage/delta",delta="好",itemId="a"),
                event("item/completed",item={"type":"agentMessage","text":"你好","phase":"final_answer"}),
                event("turn/completed",turn={"id":"t","status":"completed"})]
        child=MagicMock()
        child.stdout=io.BytesIO(b"".join(json.dumps(e).encode()+b"\n" for e in events))
        child.stdin=io.BytesIO()
        c=codex_rpc.Session(child)
        updates=[]
        self.assertEqual(c.open("."),tid)
        self.assertEqual(c.turn(tid,[],lambda _,s:updates.append(s)),"你好")
        self.assertEqual(updates[0],"你")
        self.assertEqual(updates[-1],"你好")
        self.assertNotIn("excluded",str(updates))
        params=json.loads(child.stdin.getvalue().splitlines()[0])["params"]
        self.assertEqual(params["sandbox"],"read-only")

    def test_dedup(self):
        with tempfile.TemporaryDirectory() as folder,patch.object(jobs,"QUEUE",Path(folder)),patch.object(jobs,"pack",lambda d:json.dumps(d).encode()),patch.object(jobs,"load",lambda p:json.loads(p.read_bytes())),patch.object(subprocess,"Popen") as proc,patch.object(jobs,"submit") as submit:
            msg=fake_mail()
            submit.return_value=(msg["thread"],"ok")
            self.assertEqual(jobs.receive(msg,False)["state"],"error")
            proc.assert_not_called()
            for i in range(3):
                self.assertEqual(jobs.receive(msg,True)["state"],"running")
            proc.assert_called_once()
            jobs.worker(msg["id"])
            self.assertEqual(jobs.receive(msg,True)["state"],"done")
            jobs.worker(msg["id"])
            submit.assert_called_once()
            msg["id"]="../other"
            with self.assertRaises(ValueError):
                jobs.receive(msg,True)

    def test_bt_retry(self):
        with patch.object(sync,"bluetooth",side_effect=[ConnectionError(),MagicMock()]) as connect,patch.object(sync.time,"sleep"):
            with sync.connection("bt","test") as s:
                s.settimeout.assert_called_once_with(80)
            self.assertEqual(connect.call_count,2)

    def test_filter(self):
        for kind in ["reasoning","commandExecution","collabAgentToolCall"]:
            self.assertIsNone(sync.message(dict(type=kind,text="hidden"),1))
        self.assertIsNone(sync.message(dict(type="agentMessage",phase="commentary",text="status"),1))
        self.assertEqual(sync.message(dict(type="agentMessage",phase="final_answer",text="你好"),1)["text"],"你好")

    def test_job_lock_retry(self):
        with tempfile.TemporaryDirectory() as folder:
            target=Path(folder)/"sample.job"
            attempts={"read":0,"replace":0}
            def flaky_replace(src,dst):
                attempts["replace"]+=1
                if attempts["replace"]<3:
                    raise PermissionError("locked")
                Path(dst).write_bytes(Path(src).read_bytes())
                Path(src).unlink(missing_ok=True)
            with patch.object(jobs,"pack",lambda d:json.dumps(d).encode()),patch("os.replace",side_effect=flaky_replace),patch.object(jobs.time,"sleep"):
                jobs.write(target,{"state":"done","info":"ok"})
            self.assertEqual(attempts["replace"],3)
            orig_read=Path.read_bytes
            def flaky_read(p):
                if p==target:
                    attempts["read"]+=1
                    if attempts["read"]<3:
                        raise PermissionError("locked")
                return orig_read(p)
            with patch.object(Path,"read_bytes",flaky_read),patch.object(jobs.win32crypt,"CryptUnprotectData",side_effect=lambda b,*a:(None,b)),patch.object(jobs.time,"sleep"):
                self.assertEqual(jobs.load(target)["info"],"ok")
            self.assertEqual(attempts["read"],3)

    def test_cleanup_stale_jobs(self):
        import os
        with tempfile.TemporaryDirectory() as folder,patch.object(jobs,"QUEUE",Path(folder)),patch.object(jobs,"pack",lambda d:json.dumps(d).encode()),patch.object(jobs,"load",lambda p:json.loads(p.read_bytes())):
            old_done=Path(folder)/"a.job"
            old_run=Path(folder)/"b.job"
            fresh_done=Path(folder)/"c.job"
            old_cancel=Path(folder)/"a.cancel"
            jobs.write(old_done,{"state":"done"})
            jobs.write(old_run,{"state":"running"})
            jobs.write(fresh_done,{"state":"done"})
            old_cancel.touch()
            stale=time.time()-10*86400
            for p in (old_done,old_run,old_cancel):
                os.utime(p,(stale,stale))
            jobs.cleanup(max_age_days=7)
            self.assertFalse(old_done.exists())
            self.assertFalse(old_cancel.exists())
            self.assertTrue(old_run.exists())
            self.assertTrue(fresh_done.exists())

    def test_missing_adb(self):
        with patch.object(sync,"ADB","nonexistent_adb_binary_xyz"):
            with self.assertRaisesRegex(RuntimeError,"找不到 adb.exe"):
                sync.adb("devices")

    def test_workspace_phone_tools(self):
        mid=str(uuid.uuid4())
        with patch.object(phone_tools,"request",return_value={"text":"ok"}) as req:
            res=phone_tools.dispatch(mid,"tools/call",{"name":"phone_files","arguments":{"op":"write","path":"/sdcard/CodexWork/a.py","content":"print(1)"}})
            self.assertEqual(res["content"][0]["text"],"ok")
            self.assertEqual(req.call_args.args,(mid,"file_write"))
            self.assertIn("a.py",req.call_args.kwargs["details"])
            res2=phone_tools.dispatch(mid,"tools/call",{"name":"termux_exec","arguments":{"command":"python3 a.py","workdir":"/sdcard/CodexWork"}})
            self.assertEqual(res2["content"][0]["text"],"ok")
            self.assertEqual(req.call_args.args,(mid,"termux_exec"))
            self.assertIn("python3 a.py",req.call_args.kwargs["details"])
        with self.assertRaises(ValueError):
            phone_tools.dispatch(mid,"tools/call",{"name":"phone_files","arguments":{"op":"delete","path":"/sdcard/x"}})

if __name__=="__main__":
    unittest.main()
