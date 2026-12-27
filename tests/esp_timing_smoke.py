"""Run JS-2 and JS-3 in the APK chat frame with a simulated CH340 only."""
import base64
import json
import sys
from zipfile import ZipFile
from playwright.sync_api import sync_playwright
from conversation_web_smoke import INIT, ORIGIN, ROOT
from esp_js_smoke import DL, SPI, SYNC, ID, ACK, MAGIC

APP = (ROOT / "apps/esp32-timing.html").read_text("utf8").strip()
LINES = (ROOT / "apps/esp32-lines.html").read_text("utf8").strip()
ORDER = [0, 5, 5, 0, 0, 5]
FLASH_LOG = SPI + b"x"*268 + b"AA"


def exercise(browser, width, host, paired=False):
    card = LINES if paired else APP
    page = browser.new_page(viewport={"width": width, "height": 780})
    page.set_default_timeout(6500)
    errors, requests = [], []
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.on("request", lambda q: requests.append(q.url))
    page.route(ORIGIN, lambda route: route.fulfill(body=host, content_type="text/html"))
    page.goto(ORIGIN)
    page.evaluate(INIT)

    def take(op):
        page.wait_for_function("op=>events.some(e=>e.op===op)", arg=op)
        return page.evaluate("op=>events.splice(events.findIndex(e=>e.op===op),1)[0]", op)

    def event(kind="hardware", **values):
        page.evaluate("m=>deliver(m)", dict(kind=kind, rev=1, session=11, **values))

    def receive(data):
        event(bytes=base64.b64encode(data).decode())

    take("ready")
    event("history", reset=True, start=0,
          items=[dict(i=2, text="测试\n```html\n"+card+"\n```", page=0, backend=-1)])
    page.locator(".start").click()
    assert take("start")["i"] == 2
    event("start", i=2, html=card)
    frame = page.frame_locator("iframe")
    go = frame.locator("#go")
    go.wait_for()
    assert not page.evaluate("events.some(e=>e.op==='hardware')")
    if paired and b"setControlLines" not in host:
        assert go.is_disabled() and "缺少双线" in frame.locator("#msg").inner_text()
        page.close()
        print("JS-3 disabled on old host")
        return

    def run(case):
        go.click()
        tx, lines, expected = [], [], []
        n, dtr, rts, syncs = 0, False, False, 0
        boot = b""
        while True:
            q = take("hardware")
            op, args = q["method"], q["args"]
            assert q["session"] == 11 and q["i"] == 2
            if op == "open":
                assert args == {"baudRate": 115200}
                if case == "denied":
                    event(request=q["request"], error="DENIED")
                    break
                event(request=q["request"], value=True)
                if case == "detach":
                    event(lost="DETACHED")
                continue
            if op == "setControlLines":
                assert paired and args == {"dtr": True, "rts": False} and rts and not dtr
                lines.append(("PAIR", True))
                if case == "failed":
                    event(request=q["request"], error="USB failed")
                    continue
                dtr, rts = True, False
                if case == "stop":
                    go.click()
            elif op == "setDTR":
                dtr = args["value"]
                lines.append(("D", dtr))
                if case == "stop" and dtr:
                    go.click()
            elif op == "setRTS":
                rts = args["value"]
                lines.append(("R", rts))
            if op in ("setControlLines", "setRTS"):
                if not rts:
                    if dtr:
                        syncs = 0
                        boot = DL if case != "spi" and ORDER[n] == 0 else FLASH_LOG
                        if case == "silent":
                            boot = b""
                        if case == "reboot":
                            boot = SPI + DL
                        n += 1
                    else:
                        boot = SPI + b"AAAA"
                    if boot:
                        receive(boot[:18])
                        receive(boot[18:])
            elif op == "write":
                packet = base64.b64decode(args["base64"], validate=True)
                assert boot == DL and packet in (SYNC, ID)
                tx.append(packet)
                if packet == SYNC:
                    syncs += 1
                    if case == "escaped":
                        receive(ACK + MAGIC)
                    elif case == "bad":
                        receive(ACK[:-5]+b"\x01\x05\x00\x00\xc0")
                    elif syncs == 2:
                        receive(ACK[:3])
                        receive(ACK[3:]+ACK*7)
                else:
                    assert (syncs, case) in ((2, "mixed"), (1, "escaped"))
                    magic = MAGIC if case == "mixed" else bytes.fromhex("c0010a0400dbdcdbdd555500000000c0")
                    receive(magic[:6])
                    receive(magic[6:])
            elif op not in ("close", "setDTR"):
                raise AssertionError(op)
            event(request=q["request"], value=True)
            if op == "close":
                break
        frame.locator("#send").click()
        q = take("hardware")
        assert q["method"] == "report"
        size = len(json.dumps(q["args"], ensure_ascii=False, separators=(",", ":"))
                   .replace("/", "\\/").encode("utf-16-le"))//2
        assert size <= 2048
        r = q["args"]["result"]
        assert r["app"] == ("ESP32-JS-3" if paired else "ESP32-JS-2")
        event(request=q["request"], value="已提交发送")
        frame.get_by_text("已提交发送", exact=True).wait_for()
        if case in ("denied", "detach"):
            assert not lines and not tx and r["error"]
        else:
            assert r["restore"]["boot"] == "SPI" and r["restore"]["tailA"] == 4
            assert lines[-3:] == [("D", False), ("R", True), ("R", False)]
        if case in ("mixed", "spi", "bad", "escaped"):
            assert not r["error"]
            expected = [("D", False), ("R", True), ("D", True), ("R", False), ("D", False)]
            if paired:
                assert [a["mode"] for a in r["rounds"]] == ["pair" if not i else "split" for i in ORDER]
                both = expected[:2]+[("PAIR", True), ("D", False)]
                assert lines[:-3] == sum((expected if i else both for i in ORDER), [])
            else:
                assert [a["delay"] for a in r["rounds"]] == ORDER
                assert lines[:-3] == expected*6
            if case == "mixed":
                assert tx == [SYNC, SYNC, ID]*3
                assert base64.b64decode(r["ROM"]) == DL + ACK*8 + MAGIC
                assert [a["id"] for a in r["rounds"] if a["boot"] == "ROM"] == ["0x00f01d83"]*3
                assert frame.locator("body").evaluate("e=>e.scrollWidth<=innerWidth")
                frame.locator("summary").first.click()
                assert "DOWNLOAD_BOOT" in frame.locator("pre").first.inner_text()
                assert "65 74 73" in frame.locator("pre").first.inner_text()
                frame.locator("summary").first.click()
                name = "lines" if paired else "timing"
                page.screenshot(path=ROOT/f"out/esp-{name}-{width}.png")
            elif case == "escaped":
                assert [a.get("id") for a in r["rounds"] if a["boot"] == "ROM"] == ["0x5555dbc0"]*3
            elif case == "bad":
                assert tx == [SYNC]*18 and all(not a.get("ack") for a in r["rounds"])
            else:
                assert not tx
        else:
            assert r["error"] and not tx
            if case == "failed":
                assert r["error"] == "USB failed" and lines[:-3] == [("D",False),("R",True),("PAIR",True)]
        print(r["app"], width, case, len(r["rounds"]), len(tx), size, flush=True)

    run("mixed")
    if width == 320:
        if paired:
            run("failed")
        for case in ("detach", "stop", "silent", "reboot", "denied", "spi", "escaped", "bad"):
            run(case)
    assert not errors and set(requests) == {ORIGIN}, (errors, requests)
    page.close()


if __name__ == "__main__":
    with ZipFile(sys.argv[1] if len(sys.argv)>1 else ROOT / "Suixing121.apk") as apk:
        host = apk.read("res/raw/conversation.html")
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel="msedge", headless=True)
        try:
            for paired in (True, False):
                for width in (320, 393):
                    exercise(browser, width, host, paired)
        finally:
            browser.close()
