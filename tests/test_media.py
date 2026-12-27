"""Use synthetic histories only. Do not load image bytes or local paths."""
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile
from pc.bridge import sync
from tests import apk_paths

APK, _ = apk_paths()

class MediaHistory(unittest.TestCase):
    def test_count_only(self):
        item=dict(type="userMessage",content=[dict(type="image",url="data:image/jpeg;base64,PRIVATE"),
            dict(type="localImage",path="private.jpg")])
        self.assertEqual(sync.message(item,8),dict(role="u",time=8,photos=2,text="照片"))
        item["content"].append(dict(type="text",text="看看这张图"))
        self.assertEqual(sync.message(item,8),dict(role="u",time=8,photos=2,text="看看这张图"))
        item["content"][-1]["text"]="<environment_context>"
        self.assertIsNone(sync.message(item,8))

    def test_turn_bound_once_and_demo_stays_whole(self):
        with tempfile.TemporaryDirectory() as d,patch.object(sync,"CODEX",Path(d)):
            state=sqlite3.connect(Path(d)/"state_5.sqlite")
            state.executescript("""
            CREATE TABLE threads(id,name,title,cwd,updated_at_ms,updated_at,source,archived,agent_role);
            INSERT INTO threads VALUES('chat','Test','x','demo',0,0,'cli',0,NULL);
            """)
            state.close()
            db=sqlite3.connect(Path(d)/"thread_history_1.sqlite")
            db.executescript("""
            CREATE TABLE thread_history_projection_state(thread_id,items_revision,next_rollout_ordinal);
            CREATE TABLE thread_turns(thread_id,status,started_at,rollout_ordinal);
            CREATE TABLE thread_items(thread_id,item_json,created_at_ms,turn_id,item_type,rollout_ordinal);
            INSERT INTO thread_history_projection_state VALUES('chat',4,8);
            INSERT INTO thread_turns VALUES('chat','completed',0,1);
            """)
            demo="```html\n<h1>"+"A"*6000+"</h1>\n```"
            user=dict(type="userMessage",clientId="mobile",content=[dict(type="localImage",path="private.jpg"),
                    dict(type="text",text="B"*5200)])
            for i,item in enumerate([user,dict(type="agentMessage",text=demo)]):
                db.execute("INSERT INTO thread_items VALUES('chat',?,0,'target',?,?)",(json.dumps(item),item["type"],i))
            db.commit()
            db.close()
            change=sync.snapshot({})["chats"][0]
            messages=change["messages"]
            self.assertEqual(len(messages),3)
            self.assertEqual(messages[0]["turn"],"target")
            self.assertEqual(messages[0]["photos"],1)
            self.assertNotIn("photos",messages[1])
            self.assertNotIn("private.jpg",str(change))
            self.assertEqual(messages[2]["text"],demo)
            self.assertEqual(sync.snapshot({"chat":change["rev"]})["chats"],[])
            self.assertEqual(sync.snapshot({},pending={"mobile":"chat"})["chats"],[])

    @unittest.skipUnless(APK.is_file(),"build first")
    def test_browser_packaging(self):
        with ZipFile(APK) as apk:
            page=apk.read("res/raw/camera.html").decode()
            self.assertIn("getUserMedia",page)
            self.assertIn("audio:false",page)
            self.assertIn("res/xml/network.xml",apk.namelist())
            for asset in ["conversation.html","swing.py","pendulum.html"]:
                self.assertEqual(apk.read("res/raw/"+asset),(sync.ROOT/"android/res/raw"/asset).read_bytes())
            dex=apk.read("classes.dex")
            for name in ["CanvasShelf","AppRegistry","PhoneApps","JobSlot","DeviceMonitor","WebUi","Browser","WebPolicy","CameraPage","ChatMedia","SyncService"]:
                self.assertIn(("Llocal/suixing/codex/"+name+";").encode(),dex)
            self.assertNotIn(b"WebSmoke;",dex)
            self.assertNotIn(b"addJavascriptInterface",dex)
