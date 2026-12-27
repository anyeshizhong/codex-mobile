"""Render the actual Android assets against a synthetic MessagePort on isolated Edge."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[1]
RAW = ROOT / "android/res/raw"
ORIGIN = "https://ui.suixing.invalid/"
INIT = """() => {
 const ch = new MessageChannel();
 window.events=[];
 ch.port1.onmessage=e=>events.push(JSON.parse(e.data));
 window.deliver=data=>ch.port1.postMessage(JSON.stringify(data));
 window.postMessage('init',location.origin,[ch.port2]);
}"""


def compute(data):
    script = (RAW / "swing.py").read_text("utf8")
    code = script + "\nimport sys,json\nprint(json.dumps(handle(json.load(sys.stdin)),allow_nan=False))"
    return subprocess.check_output([sys.executable, "-P", "-s", "-S", "-c", code],
                                   input=json.dumps(data), text=True, timeout=5)


JDK = Path(r"C:\Program Files (x86)\Android\openjdk\jdk-17.0.14\bin")
HARNESS = """
package local.suixing.codex;
import java.nio.file.*;
public class Demo {
    public static void main(String[] args) throws Exception {
        String text=new String(Files.readAllBytes(Paths.get(args[0])), "UTF-8");
        WebPolicy.Preview preview=new WebPolicy.Preview(text);
        if(args.length==1){
            System.out.println(preview.page);
            System.out.println(preview.backend);
            System.out.print(preview.html);
        }else{
            String json=new String(Files.readAllBytes(Paths.get(args[1])), "UTF-8");
            System.out.print(WebPolicy.calculation(preview.python,json));
        }
    }
}
"""


def check_reply(tab, dispatch, take):
    # Both snippets are fixed fixtures. Never execute Python from a user's history.
    reply = """试着改变占空比。
```python backend
def handle(data):
    return {"volts": round(data["duty"] * 3.3 / 100, 2)}
```
```html
<output>准备中</output><script>
window.suixing({duty:50, label:"引号'和换行\\n"}).then(function(data){
  document.querySelector("output").textContent=data.volts+" V"
})
</script>
```"""
    with tempfile.TemporaryDirectory() as d:
        src = Path(d) / "Demo.java"
        src.write_text(HARNESS, "utf8")
        fixture = Path(d) / "reply.txt"
        fixture.write_bytes(reply.encode())
        subprocess.run([JDK/"javac.exe", "--release", "8", "-encoding", "UTF-8", "-d", d, src,
                        ROOT/"android/chat/WebPolicy.java"], check=True)
        args = [JDK/"java.exe", "-Dfile.encoding=UTF-8", "-cp", d, "local.suixing.codex.Demo", fixture]
        page, backend, html = subprocess.check_output(args, encoding="utf8").split("\n", 2)
        assert (page, backend) == ("1", "0")
        dispatch("history", reset=True, start=0,
                 items=[dict(i=0, text=reply, page=int(page), backend=int(backend))])
        tab.get_by_text("运行", exact=True).wait_for()
        assert not tab.locator("iframe").count()
        tab.get_by_text("运行", exact=True).click()
        assert take("start")["i"] == 0
        assert not tab.locator("iframe").count()
        dispatch("start", i=0, html=html, session=6)  # simulated native approval
        call = take("call")
        assert call["session"] == 6
        payload = Path(d) / "input.json"
        payload.write_bytes(call["input"].encode())
        command = subprocess.check_output(args+[payload], encoding="utf8")
        output = subprocess.check_output([sys.executable,"-P","-s","-S","-u","-c",command],
                                         encoding="utf8", timeout=5)
        dispatch("result", session=4, request=call["request"], output='{"volts":999}')
        dispatch("result", session=6, request=call["request"], output=output)
        tab.frame_locator("iframe").get_by_text("1.65 V").wait_for()
        print("Two-block reply: Java parser, request binding, Python, HTML result OK")


def test(browser, width):
    tab = browser.new_page(viewport={"width": width, "height": 520})
    tab.set_default_timeout(5000)
    errors, network = [], []
    tab.on("pageerror", lambda e: errors.append(str(e)))
    tab.on("console", lambda e: print(e.text[:180]) if e.type == "error" else None)
    tab.on("request", lambda r: network.append(r.url))
    tab.route(ORIGIN, lambda route: route.fulfill(path=RAW / "conversation.html", content_type="text/html"))
    tab.goto(ORIGIN)
    tab.evaluate(INIT)

    def dispatch(kind, **kw):
        tab.evaluate("m=>deliver(m)", dict(kind=kind, rev=1, **kw))

    def take(op):
        tab.wait_for_function("op=>events.some(e=>e.op===op)", arg=op)
        return tab.evaluate("op=>events.splice(events.findIndex(e=>e.op===op),1)[0]", op)

    def layout():
        assert tab.evaluate("document.documentElement.scrollWidth<=innerWidth")

    take("ready")
    dispatch("home", items=[["我的第一个项目", "对话里的实验室", "codex-mobile", "11:08"],
                            ["长标题" * 30, "<img src=x onerror=alert(1)>", "草稿", "昨天"]])
    tab.locator(".row").nth(1).click()
    assert take("open")["i"] == 1
    assert tab.locator("img").count() == 0
    layout()
    tab.screenshot(path=ROOT / f"out/home-{width}.png")
    dispatch("shelf", home=True, runtime=False, items=[
        dict(key="motor",title="电机调速",python=True,recent=99),
        dict(key="timer",title="专注时钟",python=False,pinned=True),
        dict(key="read",title="阅读计时",python=False,recent=40)])
    tab.locator("#tabs").wait_for()
    assert tab.locator(".saved b").all_text_contents()==["专注时钟","电机调速","阅读计时"]
    assert tab.locator("#sample").is_hidden()
    assert tab.locator(".saved").nth(1).locator("button").first.is_disabled()
    tab.wait_for_timeout(300)
    assert tab.locator("#library").evaluate("e=>e.scrollWidth<=e.clientWidth")
    tab.screenshot(path=ROOT / f"out/tools-{width}.png")
    tab.get_by_text("已置顶",exact=True).click()
    assert take("favorite")["key"]=="timer"
    tab.locator("#createTool").click()
    take("create")
    tab.locator("#chats").click()
    tab.locator("#library").wait_for(state="hidden")
    dispatch("history",runtime=False,reset=True,start=0,items=[dict(i=0,text="```sh\n"+"echo hi\n"*15+"```")])
    tab.get_by_text("sh · 15 行 · 展开").wait_for()
    assert not tab.locator("pre").is_visible()
    tab.locator("summary").click()
    tab.get_by_text("复制代码").click()
    assert take("copy")["part"]==0
    tab.reload()
    tab.evaluate(INIT)
    take("ready")
    dispatch("history", items=[], reset=True, fresh=True, start=0)
    tab.locator(".start").click()
    assert take("start")["i"] == -2
    dispatch("start", i=-2, html=(RAW / "pendulum.html").read_text("utf8"), session=4)
    frame = tab.frame_locator("iframe")
    previous = 0
    for cm in (80, 160):
        if cm == 160:
            frame.locator("input").press("End")
        call = take("call")
        data = json.loads(call["input"])
        assert data == {"cm": cm} and call["session"] == 4
        output = compute(data)
        result = json.loads(output)
        assert len(result["angles"]) == 240 and result["seconds"] > previous
        previous = result["seconds"]
        dispatch("result", session=4, request=call["request"], output=output)
        frame.get_by_text(f"{previous:.3f} s").wait_for()
        print(width, cm, previous)
    canvas = frame.locator("canvas")
    # Detect zero-sized backing stores and stalled animations independently.
    pictures = set()
    for _ in range(9):
        pictures.add(canvas.evaluate("c=>c.toDataURL()"))
        if len(pictures) >= 3:
            break
        tab.wait_for_timeout(115)
    assert canvas.evaluate("c=>c.width>0 && c.height>0")
    assert len(pictures) >= 3, ("stationary pendulum", errors)
    layout()
    tab.screenshot(path=ROOT / f"out/experiment-{width}.png")
    assert tab.locator(".large").count() == 1
    tab.locator(".large .desk").click()
    assert take("desk")["on"]
    dispatch("desk",on=True)
    tab.get_by_text("关闭常亮",exact=True).first.wait_for(state="attached")
    tab.locator(".large .desk").click()
    assert not take("desk")["on"]
    dispatch("desk",on=False)
    saved = take("checkpoint")
    assert saved["state"] == {"cm":160} and saved["session"] == 4
    tab.locator(".large .close").click()
    take("stop")
    dispatch("shelf", items=[dict(key="example",title="电机调速",python=False)] +
             [dict(key=str(n), title="测试"+str(n), python=True, description="rpm"+str(n), version=2)
              for n in range(4)])
    search=tab.locator("#findApp")
    search.fill("RPM3")
    assert tab.locator(".saved:visible").count()==1
    assert "v2 · 可调用" in tab.locator(".saved:visible").inner_text()
    tab.locator(".saved:visible button").last.click()
    managed=take("entry")
    assert managed["manage"] and managed["key"]=="3"
    search.fill("xxx")
    tab.get_by_text("没有匹配的应用").wait_for()
    search.fill("电机")
    tab.locator("#library").wait_for()
    assert tab.locator("main").get_attribute("aria-hidden") == "true"
    tab.wait_for_timeout(300)
    tab.screenshot(path=ROOT / f"out/shelf-{width}.png")
    tab.locator(".saved:visible b").click()
    assert take("entry")["key"] == "example"
    dispatch("saved", title="电机调速", state={"rpm":900}, python=False, session=5,
             html="<output></output><script>document.querySelector('output').textContent=window.suixing.state.rpm+' rpm'</script>")
    frame.get_by_text("900 rpm").wait_for()
    tab.frames[-1].evaluate("window.dispatchEvent(new Event('error'))")
    tab.locator(".large .notice").wait_for()
    dispatch("back")
    tab.locator("#sample").click()
    assert take("start")["i"] == -2
    dispatch("start", i=-2, html=(RAW/"pendulum.html").read_text("utf8"), session=7, state=saved["state"])
    call = take("call")
    assert frame.locator("canvas").evaluate("c=>c.width>0 && c.height>0")
    assert json.loads(call["input"]) == {"cm":160} and call["session"] == 7
    dispatch("back")
    tab.locator("#sensors").click()
    take("meter")
    dispatch("meter")
    dispatch("usb", host=True,devices=["VID 1234   ·   PID ABCD"])
    dispatch("motion",x=2.1,y=1.2,z=9.4)
    tab.get_by_text("VID 1234",exact=False).wait_for()
    tab.get_by_text("X 0.21",exact=False).wait_for()
    tab.wait_for_timeout(270)
    tab.screenshot(path=ROOT / f"out/meter-{width}.png")
    tab.locator("#meter .close").click()
    tab.locator("#library .close").click()
    tab.locator("#library").wait_for(state="hidden")
    assert tab.locator("main").get_attribute("aria-hidden") is None
    assert tab.locator("iframe").count() == 0
    # Open from a conversation, without a library sheet below the app.
    dispatch("saved", title="电机调速", state={"rpm":720}, python=False, session=8,
             html="<output></output><script>document.querySelector('output').textContent=window.suixing.state.rpm+' rpm'</script>")
    frame.get_by_text("720 rpm").wait_for()
    tab.locator(".large .close").click()
    assert tab.locator("iframe").count()==0
    dispatch("meter")
    dispatch("ram",available=1200,total=3500,low=True)
    tab.get_by_text("1200 / 3500 MiB",exact=False).wait_for()
    assert "偏低" in tab.locator("#ram").inner_text()
    dispatch("back")
    assert tab.locator("#library").is_hidden() and tab.locator("#meter").is_hidden()
    assert tab.locator("main").get_attribute("aria-hidden") is None
    demo = """<p id="v">no</p><script>
try{parent.document.querySelector('main').remove()}catch(e){v.textContent='isolated'}
parent.postMessage({op:'start',i:3},'*')
fetch("https://blocked.invalid/test").catch(()=>v.textContent+=' offline')
</script>"""
    reply = ("### 运行结果\n**离线** 计算 <i>literal</i>\n|参数|数值|\n|---|---|\n|电压|3.3 V|\n"
             "```sh\necho hi\n```\n```html\n" + demo + "\n```")
    user = dict(i=2, user=True, time="12:00", text="请演示", count=1)
    dispatch("history", reset=True, start=2, items=[user, dict(i=3, text=reply, time="12:01", page=1, backend=-1)])
    frame.get_by_text("isolated offline").wait_for()
    assert not tab.evaluate("events.some(e=>e.op==='start')")
    assert tab.locator("strong").inner_text() == "离线"
    assert tab.locator("table").count() == 1
    assert tab.locator("i").count() == 0
    layout()
    tab.get_by_text("添加应用",exact=True).click()
    assert take("pin")["i"] == 3
    tab.get_by_text("展开").click()
    assert tab.locator(".large").count() == 1
    dispatch("back")
    tab.locator("iframe").wait_for(state="detached")
    tab.get_by_text("打开",exact=True).click()
    frame.get_by_text("isolated offline").wait_for()
    dispatch("back")
    tab.locator(".photo").click()
    take("thumb")
    assert take("photo")["i"] == 2
    tab.locator(".block button").first.click()
    assert take("copy")["part"] == 0
    tab.locator(".more").click()
    assert take("more")["i"] == 2
    dispatch("history", reset=False, start=0, items=[dict(i=1, text="历史消息", checks="正常")])
    tab.get_by_text("查看手机检查").click()
    tab.get_by_text("正常").wait_for()
    dispatch("live", fields=["问题", "检查完成", "回答\n```html\n<i>still streaming", False], follow=True)
    tab.get_by_text("正在准备演示…").wait_for()
    assert tab.locator("iframe").count() == 0
    dispatch("pause")
    tab.locator("iframe").wait_for(state="detached")
    dispatch("live", fields=["", "", "发送失败", True])
    tab.get_by_text("编辑").click()
    take("edit")
    check_reply(tab, dispatch, take)
    dispatch("pause")
    temp="""<button onclick="window.suixing.report({ok:true})">回传</button>
    <button id="pair">双线</button><output></output>
    <script>
    const serial=window.suixing.serial, out=document.querySelector("output")
    serial.open({baudRate:115200})
    document.querySelector('#pair').onclick=async()=>{
      for(const x of [null,{}, {dtr:true},{dtr:1,rts:false},{dtr:false,rts:"false"},{dtr:false,rts:false,extra:0}]){
        try{await serial.setControlLines(x);throw Error('accepted')}
        catch(e){if(!e.message.includes('布尔值'))throw e}
      }
      for(const dtr of [false,true])for(const rts of [false,true]){
        const first=serial.setControlLines({dtr,rts})
        await serial.setDTR(false).catch(e=>{if(!e.message.includes('BUSY'))throw e})
        await first
      }
      try{await serial.setControlLines({dtr:true,rts:false})}
      catch(e){out.textContent=e.message}
    }
    </script>"""
    dispatch("history",reset=True,start=0,items=[dict(i=0,text="```html\n"+temp+"\n```",page=0,backend=-1)])
    tab.get_by_text("打开",exact=True).click()
    assert take("start")["i"]==0
    dispatch("start",i=0,html=temp,session=37)
    ask=take("hardware")
    assert ask["session"]==37 and ask["i"]==0 and ask["method"]=="open"
    dispatch("hardware",session=37,request=ask["request"],value=True)
    frame.locator("#pair").click()
    for dtr in (False,True):
        for rts in (False,True):
            ask=take("hardware")
            assert ask["method"]=="setControlLines" and ask["args"]==dict(dtr=dtr,rts=rts)
            dispatch("hardware",session=37,request=ask["request"],value=True)
    ask=take("hardware")
    assert ask["method"]=="setControlLines"
    dispatch("hardware",session=37,request=ask["request"],error="USB failed")
    frame.get_by_text("USB failed",exact=True).wait_for()
    frame.get_by_text("回传").click()
    ask=take("hardware")
    assert ask["method"]=="report" and ask["args"]=={"result":{"ok":True}}
    dispatch("back")
    dispatch("pause")
    dispatch("shelf",items=[],runtime=False,home=True)
    tab.locator("#external").click()
    take("external")
    dispatch("saved",i=-5,session=41,title="外接文件",html=(RAW/"external.html").read_text("utf8"))
    ask=take("hardware")
    assert ask["i"]==-5 and ask["method"]=="watch" and ask["session"]==41
    dispatch("hardware",request=ask["request"],session=41,value={"state":"reader","volumes":[]})
    frame.get_by_text("已识别读卡器").wait_for()
    drives=[{"key":"CARD","label":"SD 卡"},{"key":"USB","label":"U 盘"}]
    dispatch("hardware",session=41,devices={"state":"select","volumes":drives})
    frame.locator("#volumes").select_option("USB")
    frame.locator("#pick").click()
    ask=take("hardware")
    assert ask["method"]=="pick"
    dispatch("hardware",request=ask["request"],session=41,error="DENIED · 未授权目录")
    frame.get_by_text("未授权目录",exact=False).wait_for()
    frame.locator("#pick").click()
    ask=take("hardware")
    assert ask["method"]=="pick" and ask["args"]=={"key":"USB"}
    dispatch("hardware",request=ask["request"],session=41,value=True)
    ask=take("hardware")
    assert ask["method"]=="watch"
    ready={"state":"ready","volumes":drives,"folder":"USB / logs"}
    dispatch("hardware",request=ask["request"],session=41,value=ready)
    ask=take("hardware")
    dispatch("hardware",request=ask["request"],session=41,value={"items":[{"name":"boot.txt","size":4,"dir":False}]})
    frame.get_by_text("boot.txt",exact=False).click()
    ask=take("hardware")
    assert ask["method"]=="read" and ask["args"]=={"path":"boot.txt"}
    dispatch("hardware",request=ask["request"],session=41,value={"text":"<b>DATA</b>"})
    frame.get_by_text("<b>DATA</b>").wait_for()
    dispatch("hardware",session=41,devices={"state":"detached","folder":"USB / logs","volumes":[]})
    frame.get_by_text("原设备已断开").wait_for()
    assert frame.locator("#rows").inner_text()==""
    dispatch("hardware",session=41,devices=ready)
    ask=take("hardware")
    assert ask["method"]=="list" and ask["args"]=={"path":""}
    dispatch("hardware",request=ask["request"],session=41,value={"items":[]})
    frame.get_by_text("已授权 · 可读取").wait_for()
    frame.locator("#forget").click()
    ask=take("hardware")
    assert ask["method"]=="forget"
    dispatch("hardware",request=ask["request"],session=41,value=True)
    ask=take("hardware")
    assert ask["method"]=="watch"
    dispatch("hardware",request=ask["request"],session=41,value={"state":"select","volumes":drives})
    frame.get_by_text("已取消随行的目录授权。").wait_for()
    assert frame.locator("#forget").is_hidden()
    assert frame.locator("body").evaluate("e=>e.scrollWidth<=innerWidth")
    tab.locator(".large .close").click()
    tab.locator("#serial").click()
    take("serial")
    dispatch("saved",i=-6,session=42,title="串口助手",html=(RAW/"serial.html").read_text("utf8"))
    ask=take("hardware")
    assert ask["method"]=="watch"
    dispatch("hardware",request=ask["request"],session=42,value={"count":0})
    frame.get_by_text("等待接入 CH340",exact=False).wait_for()
    dispatch("hardware",session=42,devices={"count":1})
    frame.get_by_text("已识别 CH340",exact=False).wait_for()
    frame.locator("#toggle").click()
    ask=take("hardware")
    assert ask["method"]=="open" and ask["args"]["baudRate"]==115200
    dispatch("hardware",request=ask["request"],session=42,value=True)
    frame.get_by_text("断开",exact=True).wait_for()
    dispatch("hardware",session=41,bytes="QUFB")
    dispatch("hardware",session=42,bytes="5L0=")
    dispatch("hardware",session=42,bytes="oA==")
    frame.locator("#log").get_by_text("你",exact=True).wait_for()
    frame.locator("#hex").check()
    frame.locator("#input").fill("00 ff 41")
    frame.locator("#send").click()
    ask=take("hardware")
    assert ask["method"]=="write" and ask["args"]["base64"]=="AP9B"
    dispatch("hardware",request=ask["request"],session=42,value=True)
    dispatch("hardware",session=42,lost="DETACHED · 设备已拔出")
    frame.get_by_text("DETACHED",exact=False).wait_for()
    assert frame.locator("#send").is_disabled()
    frame.locator("#esp summary").click()
    for mode in ("listen","manual","auto"):
        frame.locator("#"+mode).click()
        ask=take("hardware")
        assert ask["method"]=="espProbe" and ask["args"]=={"mode":mode}
        assert frame.locator("#toggle").is_disabled()
        dispatch("hardware",session=42,request=ask["request"],value=dict(
            diagnosis="DOWNLOAD_BOOT",received=25,attempts=0,syncReplies=0,
            traceFile="esp-sample.json",preview="<b>boot</b>"))
        frame.locator("#log").get_by_text("<b>boot</b>",exact=False).wait_for()
    frame.locator("#trace").click()
    ask=take("hardware")
    assert ask["method"]=="sendTrace" and ask["args"]=={}
    dispatch("hardware",session=42,request=ask["request"],value=True)
    assert frame.locator("body").evaluate("e=>e.scrollWidth<=innerWidth")
    dispatch("back")
    dispatch("back")
    assert set(network) == {ORIGIN}, network
    assert not errors, errors
    tab.close()


if __name__ == "__main__":
    with sync_playwright() as p:
        b = p.chromium.launch(channel="msedge", headless=True)
        try:
            for w in (320, 680):
                test(b, w)
        finally:
            b.close()
    print("Conversation pages, sandbox, control flow and Python animation OK")
