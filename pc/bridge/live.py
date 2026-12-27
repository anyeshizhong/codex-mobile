"""Persistent encrypted SX3 transport for the paired phone."""
import gzip
import json
import os
import select
import subprocess
from cryptography.exceptions import InvalidTag
import sqlite3
import struct
import time
from contextlib import ExitStack
from pathlib import Path
import sys

_ROOT = str(Path(__file__).resolve().parents[2])
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from pc.bridge import jobs, handoff, exchange, sync, hardware_bridge


class Channel:
    def __init__(self,s,key):
        self.s=s
        self.aes=AESGCM(key)
        phone=sync.get_bytes(s,32)
        client=os.urandom(32)
        self._send(b"SX3"+client,phone+b"\0")
        self.prefix=phone+client
        self.tx,self.rx=0,1

    def _send(self,raw,aad):
        iv=os.urandom(12)
        data=iv+self.aes.encrypt(iv,raw,aad)
        self.s.sendall(struct.pack(">I",len(data))+data)

    def send(self,payload):
        raw=json.dumps(payload,ensure_ascii=False,separators=(",",":")).encode()
        data=gzip.compress(raw,compresslevel=2)
        if len(data)>15999972 or len(raw)>48000000:
            raise ValueError("同步数据超出限制")
        self._send(data,self.prefix+struct.pack(">Q",self.tx))
        self.tx+=2

    def receive(self):
        n,=struct.unpack(">I",sync.get_bytes(self.s,4))
        if not 28<=n<=3000000:
            raise ValueError("无效消息")
        wire=sync.get_bytes(self.s,n)
        plain=self.aes.decrypt(wire[:12],wire[12:],self.prefix+struct.pack(">Q",self.rx))
        self.rx+=2
        return json.loads(plain)


def watch(stack):
    connections=[]
    for file in ("state_5.sqlite","thread_history_1.sqlite"):
        db=sqlite3.connect((sync.CODEX/file).as_uri()+"?mode=ro",uri=True,timeout=2)
        stack.callback(db.close)
        connections.append(db)
    return lambda:tuple(c.execute("PRAGMA data_version").fetchone()[0] for c in connections)


def session(s,key,stop,allowed,report,on_connected=None):
    ch=Channel(s,key)
    first=ch.receive()
    known=first["versions"]
    if on_connected:
        on_connected(first)
    supports_focus=first.get('handoff')==1
    focus=None
    last_focus=0
    requests={}
    previous={}
    sent={}
    pending_steers={}
    dispatched_hw=set()
    def add(msg):
        if msg and jobs.valid(msg.get("id")):
            requests.setdefault(msg["id"],msg)
    add(first.get("mail"))
    for item in first.get("mailbox",[]):
        add(dict(item,probe=True))
    last_packet=last_check=0
    last_ack=time.monotonic()
    last_db=permission=None
    jobs.cleanup()
    with ExitStack() as stack:
        version=watch(stack)
        while not stop.is_set():
            now=time.monotonic()
            if now-last_ack>45:
                raise TimeoutError("手机未响应")
            can_send=allowed()
            for sid,(mid,expires) in list(pending_steers.items()):
                accepted=jobs.steer_result(mid,sid)
                if accepted is not None or now>=expires or mid not in requests:
                    ch.send({"steerAck":{"id":sid,"mid":mid,"accepted":accepted}})
                    pending_steers.pop(sid)
            answers=[]
            finished=set()
            active=set()
            for mid,mail in list(requests.items()):
                answer=jobs.receive(mail,can_send)
                if answer["state"] in ("done","error"):
                    finished.add(mid)
                elif answer.get("canonical"):
                    active.add(answer["canonical"])
                if answer==previous.get(mid):
                    continue
                out=dict(answer)
                if "stream" in out:
                    text=out.pop("stream")
                    old=sent.get(mid)
                    if old is not None and text.startswith(old):
                        out["append"]=text[len(old):]
                    else:
                        out["replace"]=text
                    sent[mid]=text
                previous[mid]=answer
                answers.append(out)
            packet={}
            if supports_focus and (focus is None or now-last_focus>=.6 or answers or finished):
                last_focus=now
                rows=handoff.snapshot(jobs.QUEUE)
                owners={tid:row["owner"] for tid,row in rows.items()}
                # During the first turn Android still displays the temporary id.
                for row in rows.values():
                    request=requests.get(row["running"])
                    if request and request["kind"]=="new":
                        owners[request["thread"]]=row["owner"]
                if owners!=focus:
                    packet["owners"]=focus=owners
            if permission!=can_send:
                permission=can_send
                packet["allow"]=permission
            if now-last_check>=.5 or finished or last_db is None:
                last_check=now
                current=version()
                if current!=last_db or finished:
                    last_db=current
                    pending={mid:m["thread"] for mid,m in requests.items() if mid not in finished and m.get("phoneTools")==4}
                    delta=sync.snapshot(known,pending=pending) if pending else sync.snapshot(known)
                    delta["chats"]=[row for row in delta["chats"] if row["id"] not in active]
                    if delta["chats"] or delta["drop"] or finished:
                        packet.update(delta)
                        for row in delta["chats"]:
                            known[row["id"]]=row["rev"]
                        for tid in delta["drop"]:
                            known.pop(tid,None)
            for rid,hw_req in hardware_bridge.pending_requests(dispatched_hw):
                ch.send({"hardwareCall":hw_req})
                dispatched_hw.add(rid)
                last_packet=now
            if packet or answers or now-last_packet>10:
                for answer in answers or [None]:
                    if answer is not None:
                        packet["answer"]=answer
                    ch.send(packet)
                    if "allow" in packet or packet.get("chats") or answer:
                        info=answer["info"] if answer else "实时连接已建立"
                        report(f"{info}  ·  {len(known)} 个会话")
                    packet={}
                last_packet=now
            for mid in finished:
                requests.pop(mid,None)
                previous.pop(mid,None)
                sent.pop(mid,None)
            if select.select([s],[],[],0.08 if requests else 0.22)[0]:
                event=ch.receive()
                last_ack=time.monotonic()
                if "exchange" in event:
                    ch.send({"exchange":exchange.handle(event["exchange"],allowed())})
                if event.get("steer"):
                    action=event["steer"]
                    mid,sid=action.get("mid"),action.get("id")
                    if (allowed() and jobs.valid(mid) and mid in requests
                            and requests[mid].get("thread")==action.get("thread")
                            and jobs.request_steer(mid,sid,action.get("text"))):
                        pending_steers[sid]=(mid,time.monotonic()+12)
                    else:
                        ch.send({"steerAck":{"id":sid,"mid":mid,"accepted":False}})
                if event.get("cancelWait"):
                    mid=event["cancelWait"]
                    if jobs.valid(mid):
                        jobs.cancel_wait(mid)
                        ch.send({"cancelAck":mid})
                if event.get("deviceReply") and allowed():
                    from pc.codex import phone_tools
                    mid=event["deviceReply"].get("mid")
                    if mid in requests and phone_tools.accept(mid,event["deviceReply"]):
                        ch.send({"deviceAck":event["deviceReply"]["rid"]})
                if event.get("hardwareReply"):
                    hardware_bridge.deliver_reply(event["hardwareReply"])
                add(event.get("mail"))


def automatic(key, target, stop, allowed, report):
    # Keep the last authenticated USB peer's Wi-Fi address in memory only.
    learned = ""
    while not stop.is_set():
        routes = [("usb", ""), ("wifi", learned), ("wifi", target["wifi"]), ("bt", target["bt"])]
        connected = False
        def online(hello):
            nonlocal learned, connected
            connected = True
            if mode == "usb" and isinstance(hello.get("wifi"), str):
                learned = hello["wifi"]
        for mode, address in dict.fromkeys(routes):
            if stop.is_set():
                return
            if mode != "usb" and not address:
                continue
            label = {"usb":"USB", "wifi":"Wi-Fi", "bt":"蓝牙"}[mode]
            report("正在连接 · " + label)
            try:
                with sync.connection(mode,address) as sock:
                    if stop.is_set():
                        return
                    sock.settimeout(10)
                    session(sock,key,stop,allowed,lambda msg:report(label+" · "+msg),online)
            except (InvalidTag, ValueError) as error:
                if connected:
                    raise
                if isinstance(error, InvalidTag):
                    report(label+" 配对不匹配")
            except (OSError, RuntimeError, sqlite3.Error, subprocess.TimeoutExpired):
                pass
            if connected:
                break
        if not stop.is_set():
            report("连接已断开，正在重连" if connected else "等待手机 · 请检查连接和调试授权")
            stop.wait(0.5 if connected else 3)


def monitor(via,target,stop,allowed,report):
    key=sync.read_key()
    if via=="auto":
        return automatic(key,target,stop,allowed,report)
    while not stop.is_set():
        try:
            with sync.connection(via,target) as s:
                if stop.is_set():
                    return
                s.settimeout(30)
                session(s,key,stop,allowed,report)
        except (OSError,RuntimeError,sqlite3.Error) as error:
            if not stop.is_set():
                report(str(error) if isinstance(error,sync.UsbError) else "等待手机连接 · 请保持随行在前台，正在重连")
                stop.wait(2)
