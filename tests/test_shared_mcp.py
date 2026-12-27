"""The desktop MCP may serve only the shared mobile turn which owns the receipt."""
import io
import json
import os
from pathlib import Path
import sqlite3
import tempfile
import time
import unittest
from unittest.mock import Mock,patch
import uuid

from pc.codex import codex_rpc, desktop_mcp, phone_tools
from pc.bridge import jobs, shared_thread


class SharedMobile(unittest.TestCase):
    def test_preview_instructions_do_not_invoke_or_grant_phone_tools(self):
        with patch.object(phone_tools,"request") as request:
            init=desktop_mcp.dispatch("initialize",{})
            self.assertIn("python backend",init["instructions"])
            self.assertIn("window.suixing",init["instructions"])
            self.assertNotIn("phone_run",init["instructions"])
            self.assertEqual(init["capabilities"],{"tools":{}})
            request.assert_not_called()

    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root=Path(temp.name).resolve()
        self.enterContext(patch.multiple(jobs,CODEX=root,QUEUE=root))
        self.tid,self.mid,self.turn=(str(uuid.uuid4()) for _ in range(3))
        self.file=root/(self.mid+".job")
        self.db=sqlite3.connect(root/"thread_history_1.sqlite")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE thread_turns(thread_id,turn_id,status,rollout_ordinal);
            CREATE TABLE thread_items(thread_id,turn_id,item_type,item_json,rollout_ordinal);
        """)
        self.db.execute("INSERT INTO thread_turns VALUES(?,?,'inProgress',1)",(self.tid,self.turn))
        self.db.execute("INSERT INTO thread_items VALUES(?,?,'userMessage',?,1)",
                        (self.tid,self.turn,json.dumps({"clientId":self.mid})))
        self.db.commit()
        self.record=dict(state="running",shared=True,canonical=self.tid,relayTurn=self.turn,info="replying")
        jobs.write(self.file,self.record)
        self.params={"_meta":{"threadId":self.tid},"name":"phone_check","arguments":{"query":"runtime"}}

    def test_only_matching_message_and_turn(self):
        with patch.object(phone_tools,"request",return_value={"text":"3.14"}) as call:
            self.assertEqual(desktop_mcp.dispatch("tools/call",self.params)["content"][0]["text"],"3.14")
            self.assertEqual(call.call_args.args,(self.mid,"phone_check"))
            for meta in (None,{},{"threadId":self.mid},{"threadId":self.tid,"turnId":self.mid}):
                self.assertTrue(desktop_mcp.dispatch("tools/call",dict(self.params,_meta=meta))["isError"])
            for change in (dict(canonical=self.mid),dict(relayTurn=self.mid),dict(state="done"),dict(shared=False)):
                jobs.write(self.file,dict(self.record,**change))
                self.assertTrue(desktop_mcp.dispatch("tools/call",self.params)["isError"])
            self.assertEqual(call.call_count,1)

    def test_app_open_is_bound_to_mobile_receipt(self):
        args={"op":"open","id":"meter","version":1}
        params=dict(self.params,name="phone_apps",arguments=args)
        with patch.object(phone_tools,"request",return_value={"text":"opened"}) as request:
            self.assertEqual(desktop_mcp.dispatch("tools/call",params)["content"][0]["text"],"opened")
            self.assertEqual(request.call_args.args,(self.mid,"phone_apps"))
            self.assertEqual(json.loads(request.call_args.kwargs["details"]),args)
            jobs.write(self.file,dict(self.record,state="done"))
            self.assertTrue(desktop_mcp.dispatch("tools/call",params)["isError"])
            request.assert_called_once()

    def test_cancel_stale_and_newer_turn(self):
        with patch.object(phone_tools,"request") as call:
            stale=time.time()-100
            os.utime(self.file,(stale,stale))
            self.assertTrue(desktop_mcp.dispatch("tools/call",self.params)["isError"])
            self.file.touch()
            cancel=self.file.with_suffix(".cancel")
            cancel.touch()
            self.assertTrue(desktop_mcp.dispatch("tools/call",self.params)["isError"])
            cancel.unlink()
            self.db.execute("INSERT INTO thread_turns VALUES(?,?,'completed',2)",(self.tid,self.mid))
            self.db.commit()
            self.assertTrue(desktop_mcp.dispatch("tools/call",self.params)["isError"])
            call.assert_not_called()

    def test_serialized_tool_requests(self):
        with desktop_mcp.exclusive(self.mid),patch.object(phone_tools,"request") as call:
            self.assertTrue(desktop_mcp.dispatch("tools/call",self.params)["isError"])
            call.assert_not_called()

    def test_queue_handoff_keeps_tools_until_done(self):
        mail=dict(thread=self.tid,id=self.mid,kind="message",text="continue",phoneTools=4)
        jobs.write(self.file,dict(state="running",mail=mail))
        def finish(_):
            r=jobs.load(self.file)
            self.assertEqual((r["state"],r["relayTurn"]),("running",self.turn))
            self.assertEqual(desktop_mcp.resolve(self.params["_meta"]),self.mid)
            self.db.execute("UPDATE thread_turns SET status='completed'")
            self.db.commit()
        with (patch.object(jobs,"lookup",return_value=jobs.CODEX),
              patch.object(jobs,"codex_path",return_value="codex"),
              patch.object(codex_rpc,"connect") as connect,
              patch.object(shared_thread,"deliver") as handoff,
              patch.object(shared_thread.time,"sleep",side_effect=finish)):
            connect.return_value.__enter__.return_value.open.side_effect=codex_rpc.InUse()
            jobs.worker(self.mid)
            handoff.assert_called_once()
            self.assertEqual(handoff.call_args.args[4],[{"type":"text","text":"continue"}])
        r=jobs.receive(mail,True)
        self.assertEqual((r["state"],r["turn"],r["canonical"]),("done",self.turn,self.tid))
        self.assertTrue(desktop_mcp.dispatch("tools/call",self.params)["isError"])

    def test_idle_watchdog_renews_on_tool_activity(self):
        p=Mock()
        p.poll.return_value=None
        p.stdout=io.BytesIO((json.dumps({"method":"item/completed","params":{"threadId":self.tid,
                          "item":{"type":"mcpToolCall"}}})+"\n").encode())
        s=codex_rpc.Session(p)
        s.tid=self.tid
        s.last_activity=0
        stop=Mock()
        stop.wait.side_effect=[False,True,False]
        with patch.object(codex_rpc.time,"monotonic",side_effect=[1500,1501,2401]):
            s.event()
            s.watch_idle(stop)
            p.kill.assert_not_called()
            s.watch_idle(stop)
            p.kill.assert_called_once()
            self.assertTrue(s.idle_timeout)
