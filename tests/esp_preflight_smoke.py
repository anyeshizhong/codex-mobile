"""Offline APK-frame and ROM emulator checks. No ADB or serial access."""
import base64
import hashlib
import json
import struct
import sys
from pathlib import Path
from zipfile import ZipFile
from playwright.sync_api import sync_playwright
from conversation_web_smoke import INIT, ORIGIN, ROOT
from esp_js_smoke import ACK, DL, SPI, SYNC

OLD = ROOT / "out/sx32-previous-A"
PARTS = ROOT / "out/SX32Test"
APP = (ROOT / "out/sx32-build/SX32Test.ino.bin").read_bytes()
TABLE = (OLD / "main.ino.partitions.bin").read_bytes()
CARD = (ROOT / "apps/esp32-preflight.html").read_text("utf8").strip()
CHECKS = [(0x8000,3072),(0xe000,8192),(0x1000,18960),(0x10000,259568),(0x10000,0x40000)]
BEFORE_ERASE = ["deny","corrupt","boot","chip","secure","crypt","capacity","table","readback",
                "old","ota","loader","tail","romError","short","malformed"]


def slip(b):
    return b"\xc0" + b.replace(b"\xdb", b"\xdb\xdd").replace(b"\xc0", b"\xdb\xdc") + b"\xc0"


class Board:
    def __init__(self, case, writer):
        self.case, self.writer = case, writer
        self.flash = bytearray(b"\xff"*0x50000)
        for offset, name in [(4096, "main.ino.bootloader.bin"), (0x8000, "main.ino.partitions.bin"),
                             (0xe000, "boot_app0.bin"), (0x10000, "main.ino.bin")]:
            payload = (OLD/name).read_bytes()
            self.flash[offset:offset+len(payload)] = payload
        for label, addr in [("table", 0x8001), ("ota", 0xe000), ("loader", 0x1000),
                            ("old", 0x10004), ("tail", 0x4ffff)]:
            if case == label:
                self.flash[addr] ^= 1
        self.before = bytes(self.flash)
        self.regs = {0x40001000: 0 if case == "chip" else 0xf01d83,
                     0x3ff5a000: 1<<20 if case == "crypt" else 0,
                     0x3ff5a018: 0x14 if case == "secure" else 4,
                     0x3ff5a00c: 0xa200, 0x3ff5a014: 0x100000, 0x3ff6607c: 0x96042000,
                     0x3ff42000: 0, 0x3ff4201c: 0x80000040, 0x3ff42024: 0x70000000,
                     0x3ff4202c: 7, 0x3ff42080: 0}
        self.ops, self.blocks, self.writes = [], 0, []
        self.digests = []
        self.reads = 0

    def command(self, wire):
        assert len(wire)<=4096
        frame = wire[1:-1].replace(b"\xdb\xdc", b"\xc0").replace(b"\xdb\xdd", b"\xdb")
        assert slip(frame) == wire
        direction, op, n, checksum = struct.unpack("<BBHI", frame[:8])
        assert not direction and len(frame)==n+8 and (not checksum or op==3)
        self.ops.append(op)
        args = struct.unpack("<"+"I"*(n//4), frame[8:])
        result, data, status = 0, b"", 0
        if op == 8:
            assert wire == SYNC
            return ACK*8
        if op == 10:
            result = self.regs[args[0]]
        elif op == 13:
            assert args == (0,0)
        elif op == 9:
            a,v,mask,delay = args
            expected = [(44,23),(28,0x90000000),(36,0x7000009f),(128,0),(0,0x40000),
                        (28,0x80000040),(36,0x70000000),(44,7)]
            assert (a-0x3ff42000,v)==expected[len(self.writes)] and mask==0xffffffff and not delay
            self.writes.append(a)
            if a==0x3ff42000:
                self.regs[0x3ff42080] = 0x15405e if self.case=="capacity" else 0x16405e
        elif op == 19:
            a,length,z,y=args
            expected = CHECKS + ([(0x10000,len(APP)),(0x10000,0x40000)] if self.blocks==254 else [])
            assert not z and not y and (a,length)==expected[len(self.digests)]
            self.digests.append((a,length))
            if self.blocks and self.case=="badPadding" and length==0x40000:
                self.flash[0x4ffff] ^= 1
            data=hashlib.md5(self.flash[a:a+length]).hexdigest().encode()
            # K40 returned 00 00 FF FF on the first digest after reading the table.
            if a==0xe000:
                status=0xffff0000
                if self.case=="romError":
                    status=0xffff0501
                if self.case=="short":
                    data=data[:-1]
                if self.case=="malformed":
                    data=b"z"*32
            if self.blocks:
                status=0xdbC00000  # reserved bytes also exercise SLIP escaping
            if self.case=="verify" and self.blocks:
                data=b"0"*32
        elif op == 14:
            a,length=args
            assert a==0x8000+self.reads*64 and length==64 and self.reads<48
            self.reads+=1
            data=bytes(self.flash[a:a+64])
            if self.case=="readback":
                data=b"x"+data[1:]
        elif op==11 and self.writer:
            assert args==(0,4194304,65536,4096,256,65535) and self.ops.count(11)==1
            assert self.digests==CHECKS and self.reads==48 and self.ops[-2]==19
            if self.case=="params":
                status=0xffff0501
        elif op==2 and self.writer:
            assert args==(len(APP),254,1024,65536) and self.ops.count(2)==1 and self.ops[-2]==11
            if self.case=="begin":
                return slip(struct.pack("<BBHII",1,2,4,0,0xffff0501))
            self.flash[65536:]=b"\xff"*0x40000
        elif op==3 and self.writer:
            assert self.ops.count(2)==1 and args[:4]==(1024,self.blocks,0,0)
            chunk=frame[24:]
            assert chunk==APP[self.blocks*1024:(self.blocks+1)*1024].ljust(1024,b"\xff")
            xor=239
            for b in chunk:
                xor ^= b
            assert checksum==xor
            a=65536+self.blocks*1024
            self.flash[a:a+1024]=chunk
            self.blocks+=1
            status=0xffff0000
            if self.case=="reject" and self.blocks==3:
                status=0xffff0501
        else:
            raise AssertionError(op)
        return slip(struct.pack("<BBHI",1,op,len(data)+4,result)+data+struct.pack("<I",status))


def test(browser, host, card, case, writer=False):
    board=Board(case,writer)
    page=browser.new_page(viewport=dict(width=320,height=780))
    errors,network=[],[]
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.on("request",lambda q:network.append(q.url))
    page.route(ORIGIN,lambda route:route.fulfill(body=host,content_type="text/html"))
    page.goto(ORIGIN)
    page.evaluate(INIT)
    def event(kind="hardware", **kw):
        page.evaluate("m=>deliver(m)",dict(kind=kind,rev=1,session=11,**kw))

    def take(op="hardware"):
        return page.evaluate("""op=>new Promise((resolve,reject)=>{
          const t=performance.now()
          function read(){
            const i=events.findIndex(e=>e.op===op)
            if(i>=0)resolve(events.splice(i,1)[0])
            else if(performance.now()-t>7000)reject(Error('no '+op))
            else setTimeout(read,2)
          }read()
        })""",op)

    def rx(b):
        event(bytes=base64.b64encode(b).decode())

    take("ready")
    fence=chr(96)*3
    event("history",reset=True,start=0,items=[dict(i=2,text=fence+"html\n"+card+"\n"+fence,page=0,backend=-1)])
    page.locator(".start").click()
    take("start")
    event("start",i=2,html=card)
    frame=page.frame_locator("iframe")
    frame.locator("#go").wait_for()
    assert not page.evaluate("events.some(e=>e.op==='hardware')")
    if writer:
        frame.locator("#go").click()
        assert not page.evaluate("events.some(e=>e.op==='hardware')")
        frame.locator("#confirm").fill("SX32")
    frame.locator("#go").click()
    files=0
    lines=[]
    while True:
        q=take()
        method, args, req=q["method"],q["args"],q["request"]
        assert q["session"]==11 and q["i"]==2
        if method=="read":
            assert args=={"path":f"part{files:03}.txt"}
            value=(PARTS/args["path"]).read_text("ascii")
            if case=="corrupt" and files==2:
                value="AAAA"+value[4:]
            files+=1
            event(request=req,value=dict(text=value,truncated=False))
            if files==43 and case=="corrupt":
                break
            continue
        if method=="open":
            assert files==43 and args==dict(baudRate=115200)
            if case=="deny":
                event(request=req,error="DENIED")
                break
        elif method=="setControlLines":
            lines.append((args["dtr"],args["rts"]))
            if len(lines)==2:
                rx(SPI if case=="boot" else DL)
            if len(lines)==5:
                rx(SPI+(b"SX32-OK 0\r\nSX32-OK 1\r\n" if board.blocks and case!="noBoot" else b"AAAA"))
        elif method=="write":
            reply=board.command(base64.b64decode(args["base64"]))
            if case=="lostAck" and board.blocks==2:
                event(request=req,value=True)
                continue
            if case=="detach" and board.blocks==2:
                event(lost="DETACHED")
            else:
                # Split an escaped byte across callbacks when present.
                split=reply.index(b"\xdb")+1 if b"\xdb" in reply else 3
                if case=="ok" and board.ops[-1] in (11,19,2,3):
                    # USB write completes before the UART response reaches the WebView.
                    event(request=req,value=True)
                    rx(reply[:split])
                    if board.ops[-1]!=3:
                        page.wait_for_timeout(32)
                    rx(reply[split:])
                    continue
                rx(reply[:split])
                rx(reply[split:])
        elif method!="close":
            raise AssertionError(method)
        event(request=req,value=True)
        if method=="close":
            break
    frame.locator("#send").click(timeout=7000)
    q=take()
    assert q["method"]=="report" and len(json.dumps(q["args"],ensure_ascii=False))<1950
    if case=="ok":
        state=frame.locator("#state").inner_text()
        event(request=q["request"],error="DENIED · 未授权")
        frame.locator("#msg",has_text="DENIED · 未授权").wait_for(timeout=3000)
        assert frame.locator("#state").inner_text()==state
    elif writer:
        event(request=q["request"],value="OK")
    if writer:
        assert frame.locator("#go").is_disabled()
    r=q["args"]["result"]
    assert not errors and set(network)=={ORIGIN}
    if case=="ok":
        assert r["checked"] and not r["error"] and r["pass"],r
        assert r["md5Log"][1]==[0xe000,8192,44,"0000ffff"]
        assert len(board.ops)==(332 if writer else 74)
        if writer:
            assert r["md5Log"][-2:]==[[65536,len(APP),44,"0000c0db"],[65536,0x40000,44,"0000c0db"]]
            assert board.flash[65536:]==APP.ljust(0x40000,b"\xff")
            assert r["blocks"]==254 and r["bytes"]==len(APP) and r["running"]
        assert lines==[(False,True),(True,False),(False,False),(False,True),(False,False)]
        assert frame.locator("body").evaluate("e=>e.scrollWidth<=innerWidth")
        page.screenshot(path=ROOT/("out/sx32-write.png" if writer else "out/sx32-check.png"))
    else:
        assert not r["pass"] and r["error"],r
    if case in ("romError","short","malformed"):
        assert {"romError":"错误码 5","short":"响应长度错误","malformed":"MD5 格式错误"}[case] in r["error"]
        assert "ota" not in r
    if not writer or case in BEFORE_ERASE or case=="params":
        assert not r["started"] and 2 not in board.ops and board.before==board.flash
        assert (11 in board.ops)==(case=="params")
        if case=="params":
            assert r["checked"] and "ROM 拒绝 11" in r["error"] and r["spi"] and r["tailA"]>=2
    else:
        assert board.ops.count(2)==1 and r["started"] and board.flash[:65536]==board.before[:65536]
        assert board.blocks=={"begin":0,"reject":3,"detach":2,"lostAck":2}.get(case,254)
        if case=="lostAck":
            assert "ROM 超时 3" in r["error"] and r["blocks"]==1 and r["bytes"]==1024
        if case=="badPadding":
            assert "扇区尾部校验失败" in r["error"] and r["newMD5"]==hashlib.md5(APP).hexdigest()
        assert r["written"]==(board.blocks==254)
        assert r["verified"]==(case in ("ok","noBoot"))
        assert len(lines)==(5 if r["verified"] else 3)
    print(r["app"],case,"files",files,"ROM commands",len(board.ops),"blocks",board.blocks,r["error"],flush=True)
    page.close()


if __name__=="__main__":
    with ZipFile(ROOT/"out/Suixing121-esp-diag.apk") as apk:
        host=apk.read("res/raw/conversation.html")
    with sync_playwright() as pw:
        b=pw.chromium.launch(channel="msedge",headless=True)
        try:
            if sys.argv[1:2]==["--writer"]:
                sys.path.insert(0, str(ROOT/"tools"))
                from sx32_writer import build
                for case in sys.argv[2:] or ["ok",*BEFORE_ERASE,"params","begin","reject","detach","lostAck","verify","badPadding","noBoot"]:
                    test(b,host,build(),case,True)
            else:
                for case in sys.argv[1:] or ["ok",*BEFORE_ERASE]:
                    test(b,host,CARD,case)
        finally:
            b.close()
