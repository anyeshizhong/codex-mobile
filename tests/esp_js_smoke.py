"""Offline JS protocol test in the actual APK chat frame. No Android build, no USB."""
import base64
import json
import sys
from zipfile import ZipFile

from playwright.sync_api import sync_playwright
from conversation_web_smoke import INIT, ORIGIN, ROOT

APP = (ROOT / "apps/esp32-diagnostic.html").read_text("utf8").strip()
SYNC = bytes.fromhex("c0000824000000000007071220" + "55"*32 + "c0")
ID = bytes.fromhex("c0000a04000000000000100040c0")
MAGIC = bytes.fromhex("c0010a0400831df00000000000c0")
ACK = bytes.fromhex("c0010804000720555500000000c0")
DL = (b"ets Jul 29 2019 12:21:46\r\n\r\nrst:0x1 (POWERON_RESET),"
      b"boot:0x3 (DOWNLOAD_BOOT(UART0/UART1/SDIO_REI_REO_V2))\r\nwaiting for download\r\n")
SPI = b"rst:0x1 (POWERON_RESET),boot:0x13 (SPI_FAST_FLASH_BOOT)\r\n"
CAPTURES = ["761a9ae0","6de19a4e","17f79cdd"]


def test(browser, width, host):
    tab = browser.new_page(viewport={"width": width, "height": 720})
    tab.set_default_timeout(6000)
    errors, network = [], []
    tab.on("pageerror",lambda e:errors.append(str(e)))
    tab.on("request",lambda r:network.append(r.url))
    tab.route(ORIGIN,lambda route:route.fulfill(body=host,content_type="text/html"))
    tab.goto(ORIGIN)
    tab.evaluate(INIT)

    def dispatch(kind, **fields):
        tab.evaluate("m=>deliver(m)",dict(kind=kind,rev=1,**fields))

    def take(op):
        tab.wait_for_function("op=>events.some(e=>e.op===op)",arg=op)
        return tab.evaluate("op=>events.splice(events.findIndex(e=>e.op===op),1)[0]",op)

    take("ready")
    dispatch("history",reset=True,start=0,items=[dict(i=2,text="测试\n```html\n"+APP+"\n```",page=0,backend=-1)])
    tab.locator(".start").wait_for()
    assert not tab.locator("iframe").count()
    tab.locator(".start").click()
    assert take("start")["i"]==2
    dispatch("start",i=2,session=11,html=APP)
    frame=tab.frame_locator("iframe")
    frame.locator("#go").wait_for()
    assert not tab.evaluate("events.some(e=>e.op==='hardware')")
    assert frame.locator("body").evaluate("e=>e.scrollWidth<=innerWidth")

    def receive(data,session=11):
        dispatch("hardware",session=session,bytes=base64.b64encode(data).decode())

    def reply(q,error=None):
        dispatch("hardware",session=11,request=q["request"],value=True,error=error)

    def run(label,mode,boot=b"",ack=b"",attempt=1,magic=MAGIC,case=""):
        frame.locator("#mode").select_option(mode)
        frame.locator("#go").click()
        lines=[]
        sent=[]
        while True:
            q=take("hardware")
            assert q["i"]==2 and q["session"]==11
            op=q["method"]
            if op=="open":
                assert q["args"]=={"baudRate":115200}
                if case=="denied":
                    reply(q,"DENIED")
                    break
                reply(q)
                receive(ACK,session=10)
                if case=="detach":
                    dispatch("hardware",session=11,lost="DETACHED")
                if case=="cancel":
                    frame.locator("#go").click()
            elif op in ("setRTS","setDTR"):
                lines.append((op,q["args"]["value"]))
                reply(q)
                if op=="setRTS" and not q["args"]["value"] and lines.count((op,False))==1 and boot:
                    receive(boot[:11])
                    receive(boot[11:])
            elif op=="write":
                wire=base64.b64decode(q["args"]["base64"],validate=True)
                assert wire in (SYNC,ID),wire.hex()
                sent.append(wire)
                if wire==SYNC and sent.count(SYNC)==attempt:
                    # A response can reach onData before the write promise resolves.
                    if ack:
                        receive(ack[:1])
                        receive(ack[1:6])
                        receive(ack[6:])
                if wire==ID:
                    assert ack and sent.count(ID)==1
                    if magic:
                        receive(magic[:7])
                        receive(magic[7:])
                reply(q)
            elif op=="close":
                reply(q)
                break
            else:
                raise AssertionError(op)
        frame.locator("#send:enabled").wait_for()
        if mode=="auto" and not case:
            assert lines==[("setDTR",False),("setRTS",True),("setDTR",True),
                           ("setRTS",False),("setDTR",False),("setRTS",False)]
        if mode in ("listen","direct"):
            assert not lines
        if mode in ("listen","reset"):
            assert not sent
        if boot:
            assert frame.locator("#log").text_content().startswith("ets" if boot.startswith(b"ets") else "rst:")
        if label=="auto":
            assert "DOWNLOAD_BOOT" in frame.locator("#log").text_content()
            assert "0x00f01d83" in frame.locator("#log").text_content()
            tab.screenshot(path=ROOT/f"out/esp-js-{width}.png")
            frame.get_by_text("HEX",exact=True).click()
            assert "65 74 73" in frame.locator("#log").text_content()
            frame.get_by_text("时序",exact=True).click()
            assert "READ_REG" in frame.locator("#log").text_content()
            frame.get_by_text("文本",exact=True).click()
        frame.locator("#send").click()
        q=take("hardware")
        assert q["method"]=="report"
        size=len(json.dumps(q["args"],ensure_ascii=False,separators=(",",":")).replace("/", "\\/").encode("utf-16-le"))//2
        assert size<=2048
        r=q["args"]["result"]
        assert r["tx"]==sum(map(len,sent)) and r["tries"]==sent.count(SYNC)
        data=boot+ack+(magic if ID in sent else b"")
        prefix=base64.b64decode(r["rawBase64"],validate=True)
        assert data.startswith(prefix) and r["rx"]==len(data) and r["truncated"]==(len(prefix)<len(data))
        if width==393:
            dispatch("hardware",session=11,request=q["request"],value="已提交发送")
            frame.get_by_text("已提交发送",exact=True).wait_for()
        else:
            reply(q,"DENIED · 未发送")
            frame.get_by_text("DENIED · 未发送",exact=True).wait_for()
        assert not tab.evaluate("events.some(e=>e.op==='hardware')")
        print(width,label,r["outcome"],r["tries"],r["replies"],r["rx"],size)
        return r

    r=run("auto","auto",DL,ACK*8,5)
    assert r["chip"]=="ESP32" and r["boot"]=="DOWNLOAD_BOOT" and r["replies"]==8 and r["tries"]==5
    if width==320:
        r=run("escaped","direct",ack=bytes.fromhex("c001080400dbdcdbdd555500000000c0"))
        assert r["chip"]=="ESP32" and r["replies"]==1
        r=run("wrong-chip","direct",ack=ACK*8,magic=bytes.fromhex("c0010a04007856341200000000c0"))
        assert not r["chip"] and r["magic"]=="0x12345678"
        r=run("bad","direct",ack=SYNC+bytes.fromhex("c001db09c0c0010804000000000001050000c0c001db"))
        assert r["invalid"]==3 and r["partial"] and not r["magic"] and r["tries"]==6
        r=run("silent","direct")
        assert r["rx"]==0 and r["tries"]==6
        r=run("no-id","direct",ack=ACK*8,magic=b"")
        assert not r["magic"] and r["replies"]==8
        r=run("reset","reset",SPI*2+b"\xff"*2048)
        assert r["boot"]=="SPI_FLASH_BOOT" and r["resets"]==2 and r["truncated"]
        r=run("normal","reset",SPI)
        assert r["boot"]=="SPI_FLASH_BOOT" and not r["tries"] and r["resets"]==1
        for case in ("denied","detach","cancel"):
            r=run(case,"listen",case=case)
            assert r["error"] and not r["tx"]
        for key in CAPTURES:
            files=list((ROOT/"Exchange").glob("esp-"+key+"-*.json"))
            if not files:
                print("Optional K40 replay unavailable",key)
                continue
            record=json.loads(files[0].read_text("utf8"))
            raw=base64.b64decode(record["rawBase64"])
            pos=record["syncOffset"]
            r=run(key,"auto" if pos else "direct",raw[:pos],raw[pos:],record["attempts"])
            assert r["replies"]==8 and r["magic"]==record["chipMagic"] and r["rx"]==record["received"]+14
    assert not errors and set(network)=={ORIGIN},(errors,network)
    tab.close()


if __name__=="__main__":
    assert len(APP)<95000 and not any(x in APP for x in (".diagnose(",".sendTrace(","espProbe","espCheck","espFlash"))
    with ZipFile(sys.argv[1] if len(sys.argv)>1 else ROOT/"Suixing121.apk") as apk:
        host=apk.read("res/raw/conversation.html")
        assert host==(ROOT/"android/res/raw/conversation.html").read_bytes()
    with sync_playwright() as p:
        b=p.chromium.launch(channel="msedge",headless=True)
        try:
            for width in (320,393):
                test(b,width,host)
        finally:
            b.close()
    print("JS diagnostics via APK chat frame and simulated hardware OK")
