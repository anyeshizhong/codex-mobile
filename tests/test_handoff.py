"""7.0 input handoff tests. All data stays inside isolated temp directories."""
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import socket
import sqlite3
import tempfile
import threading
import time
import tkinter as tk
import unittest
from unittest.mock import patch
import uuid

from pc.bridge import handoff, jobs, live, sync
from pc.app import mirror
from tests.test_device_link import LoopbackPhone


def uid():
    return str(uuid.uuid4())


class Handoff(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root=Path(tmp.name)
        self.enterContext(patch.object(jobs,"QUEUE",self.root))
        self.tid,self.mid=uid(),uid()
        self.mail=dict(id=self.mid,thread=self.tid,kind="message",text="hello",phoneTools=4)

    def row(self):
        return handoff.snapshot(self.root)[self.tid]

    def test_view_and_denied_or_voice_do_not_claim(self):
        jobs.receive(self.mail,False)
        jobs.receive(dict(self.mail,probe=True),True)
        with patch.object(jobs.subprocess,"Popen"):
            jobs.receive(dict(self.mail,kind="voice"),True)
        self.assertEqual(handoff.snapshot(self.root),{})

    def test_claim_once_and_manual_take_survives_reconnect(self):
        with patch.object(jobs.subprocess,"Popen") as process:
            jobs.receive(self.mail,True)
            self.assertEqual(self.row()["owner"],"phone")
            self.assertTrue(handoff.take(self.root,self.tid,self.mid))
            jobs.receive(dict(self.mail,probe=True),True)
            jobs.receive(self.mail,True)
            process.assert_called_once()
        self.assertEqual(self.row()["owner"],"desktop")
        self.assertEqual(self.row()["running"],self.mid)
        self.assertFalse((self.root/(self.mid+".cancel")).exists())
        self.assertFalse(handoff.can_steer(self.root,self.mid))
        handoff.finish(self.root,self.mid,True)
        self.assertEqual(self.row()["owner"],"desktop")

    def test_heartbeat_then_three_minutes_of_idle(self):
        with patch.object(handoff.time,"time",return_value=1000) as clock:
            handoff.claim(self.root,self.tid,self.mid)
            for i in range(1,31):
                clock.return_value=1000+i*15
                with handoff.database(self.root,True) as db:
                    db.execute("UPDATE work SET beat=?",(clock.return_value,))
                self.assertEqual(self.row()["owner"],"phone")
            handoff.finish(self.root,self.mid,True)
            clock.return_value+=179
            self.assertEqual(self.row()["owner"],"phone")
            clock.return_value+=1
            self.assertEqual(self.row()["owner"],"desktop")

    def test_crash_and_failure_release(self):
        with patch.object(handoff.time,"time",return_value=1000) as clock:
            handoff.claim(self.root,self.tid,self.mid)
            clock.return_value=1181
            self.assertEqual(self.row()["owner"],"desktop")
            self.assertIsNone(self.row()["running"])
            mid=uid()
            handoff.claim(self.root,self.tid,mid)
            handoff.finish(self.root,mid,False)
            self.assertEqual(self.row()["owner"],"desktop")

    def test_new_chat_migration_and_stale_take(self):
        temp=uid()
        handoff.claim(self.root,temp,self.mid)
        handoff.migrate(self.root,self.mid,self.tid)
        self.assertNotIn(temp,handoff.snapshot(self.root))
        handoff.finish(self.root,self.mid,True)
        second=uid()
        handoff.claim(self.root,self.tid,second)
        self.assertFalse(handoff.take(self.root,self.tid,self.mid))
        handoff.finish(self.root,self.mid,False)
        self.assertEqual(self.row()["owner"],"phone")
        self.assertEqual(self.row()["running"],second)

    def test_simultaneous_send_single_winner_per_thread(self):
        def claim(mid):
            try:
                handoff.claim(self.root,self.tid,mid)
                return True
            except RuntimeError:
                return False
        with ThreadPoolExecutor(6) as pool:
            self.assertEqual(sum(pool.map(claim,[uid() for _ in range(6)])),1)
        other=uid()
        handoff.claim(self.root,other,uid(),True)
        self.assertEqual(handoff.snapshot(self.root)[other]["owner"],"desktop")
        self.assertEqual(self.row()["owner"],"phone")
        with self.assertRaisesRegex(RuntimeError,"接管"):
            jobs.desktop_send(self.tid,"wait")
        self.assertEqual(self.row()["owner"],"phone")

    def test_desktop_does_not_inherit_mobile_grants(self):
        with patch.object(jobs.subprocess,"Popen"):
            mid=jobs.desktop_send(self.tid,"hi")
        job=jobs.load(self.root/(mid+".job"))
        self.assertTrue(job["local"])
        self.assertNotIn("fullPC",job["mail"])
        self.assertNotIn("phoneTools",job["mail"])
        with patch.object(jobs,"submit",return_value=(self.tid,"ok")) as submit:
            jobs.worker(mid)
            self.assertTrue(submit.call_args.kwargs["desktop"])
        self.assertEqual(self.row()["owner"],"desktop")

    def test_manual_take_serializes_next_send_without_interrupt(self):
        handoff.claim(self.root,self.tid,self.mid)
        handoff.take(self.root,self.tid,self.mid)
        next_id=uid()
        handoff.claim(self.root,self.tid,next_id,True)
        queued=threading.Event()
        def run():
            with handoff.worker(self.root,next_id,self.root/"cancel",queued.set):
                return self.row()["running"]
        with ThreadPoolExecutor(1) as pool:
            task=pool.submit(run)
            try:
                self.assertTrue(queued.wait(2))
                self.assertFalse(task.done())
                self.assertEqual(self.row()["running"],self.mid)
            finally:
                handoff.finish(self.root,self.mid,True)
            self.assertEqual(task.result(timeout=3),next_id)

    def test_phone_wait_can_be_cancelled(self):
        other=uid()
        handoff.claim(self.root,self.tid,other,True)
        handoff.claim(self.root,self.tid,self.mid)
        cancel=self.root/"cancel"
        with self.assertRaisesRegex(RuntimeError,"取消"):
            with handoff.worker(self.root,self.mid,cancel,cancel.touch):
                self.fail("cancelled task started")
        handoff.finish(self.root,self.mid,False)
        self.assertEqual(self.row()["running"],other)
        self.assertEqual(self.row()["owner"],"desktop")

    def test_native_mirror_filters_private_items(self):
        db=sqlite3.connect(self.root/"thread_history_1.sqlite")
        db.execute("CREATE TABLE thread_items(thread_id,item_type,item_json,rollout_ordinal)")
        for i,kind in enumerate(["agentMessage","reasoning","commandExecution","userMessage"]):
            db.execute("INSERT INTO thread_items VALUES(?,?,?,?)",
                       (self.tid,kind,json.dumps(dict(type=kind,text=kind)),i))
        db.commit()
        db.close()
        with patch.object(sync,"CODEX",self.root):
            self.assertEqual(mirror.transcript(self.tid),[("Codex","agentMessage")])

    def test_real_tk_draft_and_readonly(self):
        root=tk.Tk()
        root.withdraw()
        self.addCleanup(root.destroy)
        handoff.claim(self.root,self.tid,self.mid)
        handoff.finish(self.root,self.mid,True)
        with (patch.object(mirror,"title",return_value="test"),
              patch.object(mirror,"transcript",return_value=[("Codex","hi")])):
            m=mirror.Mirror(root)
            m.open(self.tid)
            m.window.withdraw()
            self.assertEqual(str(m.entry["state"]),"disabled")
            m.reclaim.invoke()
            self.assertEqual(str(m.entry["state"]),"normal")
            m.entry.insert("1.0","unsent")
            other=uid()
            handoff.claim(self.root,other,uid())
            m.select(other)
            self.assertEqual(m.entry.get("1.0","end-1c"),"")
            m.select(self.tid)
            self.assertEqual(m.entry.get("1.0","end-1c"),"unsent")
            m.close()

    def test_encrypted_owner_change_without_history_change(self):
        handoff.claim(self.root,self.tid,self.mid)
        key=b"x"*32
        stop=threading.Event()
        a,b=socket.socketpair()
        a.settimeout(3)
        b.settimeout(3)
        with (patch.object(live,"watch",return_value=lambda:1),
              patch.object(sync,"snapshot",return_value={"chats":[],"drop":[]}),
              ThreadPoolExecutor(1) as pool,a,b):
            task=pool.submit(live.session,a,key,stop,lambda:True,lambda _:None)
            orig=LoopbackPhone.send
            with patch.object(LoopbackPhone,"send",lambda s,p:orig(s,dict(p,handoff=1))):
                phone=LoopbackPhone(b,key,None)
            try:
                self.assertEqual(phone.receive()["owners"][self.tid],"phone")
                handoff.take(self.root,self.tid,self.mid)
                self.assertEqual(phone.receive()["owners"][self.tid],"desktop")
            finally:
                stop.set()
                phone.send({"ack":1})
            task.result(timeout=3)
