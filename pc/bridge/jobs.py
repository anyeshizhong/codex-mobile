"""Authenticated mobile outbox. One durable, encrypted receipt per request ID."""
import base64
import json
import os
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
import uuid
import win32crypt
HOME=Path(__file__).resolve().parents[2]
if str(HOME) not in sys.path:
    sys.path.insert(0, str(HOME))
from pc.codex import codex_rpc
from pc.bridge import handoff
from contextlib import nullcontext

QUEUE=HOME/"private"/"jobs"
CODEX=Path(os.environ.get("CODEX_HOME",Path.home()/".codex"))


def pack(data):
    plain=json.dumps(data,ensure_ascii=False).encode()
    return win32crypt.CryptProtectData(plain,"Suixing inbox",None,None,None,1)


def load(path):
    for attempt in range(5):
        try:
            return json.loads(win32crypt.CryptUnprotectData(path.read_bytes(),None,None,None,1)[1])
        except PermissionError:
            if attempt==4:
                raise
            time.sleep(0.02*(attempt+1))


def write(path,value):
    tmp=path.with_name(path.name+"."+uuid.uuid4().hex+".tmp")
    data=pack(value)
    for attempt in range(5):
        try:
            tmp.write_bytes(data)
            os.replace(tmp,path)
            return
        except PermissionError:
            if attempt==4:
                raise
            time.sleep(0.02*(attempt+1))


def cleanup(max_age_days=7):
    if not QUEUE.is_dir():
        return
    cutoff=time.time()-max_age_days*86400
    for p in QUEUE.iterdir():
        if p.suffix not in (".job",".cancel",".tmp",".steer",".receipt",".ask",".return",".relay"):
            continue
        try:
            if p.stat().st_mtime>=cutoff:
                continue
            if p.suffix==".job" and load(p).get("state") in ("running","queued"):
                continue
            p.unlink(missing_ok=True)
        except (OSError,ValueError):
            pass


def valid(value):
    try:
        return isinstance(value,str) and str(uuid.UUID(value))==value
    except ValueError:
        return False


def launch(mail, desktop=False):
    mid = mail["id"]
    path = QUEUE/(mid+".job")
    voice = mail["kind"]=="voice"
    QUEUE.mkdir(exist_ok=True,parents=True)
    with path.open("xb") as f:
        f.write(pack(dict(state="running",mail=mail,local=desktop,managed=not voice,
                          info="本地转写中" if voice else "正在发送…")))
    try:
        if not voice:
            handoff.claim(QUEUE,mail["thread"],mid,desktop)
        subprocess.Popen([sys.executable,str(Path(__file__).resolve()),mid],cwd=HOME,
                         stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,
                         creationflags=subprocess.CREATE_NO_WINDOW)
    except Exception as exc:
        if not voice:
            handoff.finish(QUEUE,mid,False)
        reason=str(exc) if type(exc)==RuntimeError else "无法启动电脑任务，请重试"
        write(path,dict(state="error",info=reason))
        if desktop:
            raise RuntimeError(reason) from exc


def desktop_send(tid,text):
    if not valid(tid) or tid.startswith("00000000-0000-0000-") or not 0<len(text.strip())<=8000:
        raise ValueError("请等待会话建立，消息限 8000 字")
    mid=str(uuid.uuid4())
    # Only this local entry point can create a desktop task. No phone grants.
    launch(dict(id=mid,thread=tid,kind="message",text=text.strip()),desktop=True)
    return mid


def receive(mail,allow):
    if not mail:
        return None
    mid,thread=mail["id"],mail["thread"]
    if not valid(mid) or not valid(thread) or mail["kind"] not in ("message","voice","new"):
        raise ValueError("未知请求")
    result=dict(id=mid,thread=thread)
    voice=mail["kind"]=="voice"
    path=QUEUE/(mid+".job")
    if not path.exists():
        if mail.get("probe"):
            return dict(result,state="error",info="未送达 · 点击重试")
        if not allow and not voice:
            return dict(result,state="error",info="未发送 · 电脑已暂停接收")
        try:
            launch(mail)
        except FileExistsError:
            pass
    record=load(path)
    if record["state"] in ("running","queued") and time.time()-path.stat().st_mtime>1050:
        return dict(result,state="error",info="电脑任务中断，请先核对会话再重试")
    answer=dict(result,**{k:record[k] for k in ("state","info","text","canonical","turn","stream","shared","steerable") if k in record})
    if answer["state"]=="running" and mail.get("phoneTools") in (1,2,3,4) and allow:
        from pc.codex import phone_tools
        req=phone_tools.active(mid)
        if req and req["action"]=="phone_check" and mail.get("phoneTools") in (3,4):
            try:
                checks=phone_tools.CHECKS|phone_tools.EXTRA_CHECKS if mail.get("phoneTools")==4 else phone_tools.CHECKS
                label=checks[json.loads(req["details"])["query"]]
            except (KeyError,ValueError,TypeError):
                return answer
            answer.update(device=req,info="正在"+label+"…")
        elif req and req["action"]=="phone_apps":
            if mail.get("phoneTools")==4 and mail.get("appApi")==1:
                answer.update(device=req,info="正在使用手机应用…")
            else:
                phone_tools.accept(mid,dict(mid=mid,rid=req["rid"],error="请使用随行 10.0 新发起一条消息"))
        elif req and req["action"]=="phone_run":
            if mail.get("phoneTools")==4:
                answer.update(device=req,info="等待手机运行结果…")
        elif req and req["action"]!="phone_check":
            answer.update(device=req,info="请在手机上确认 · "+phone_tools.ACTIONS[req["action"]])
    return answer

def cancel_wait(mid):
    if valid(mid) and (QUEUE/(mid+".job")).exists():
        if load(QUEUE/(mid+".job")).get("state") in ("running","queued"):
            (QUEUE/(mid+".cancel")).touch()


def request_steer(mid,sid,text):
    if not valid(mid) or not valid(sid) or not isinstance(text,str) or not 0<len(text.strip())<=8000:
        return False
    path=QUEUE/(mid+".job")
    if not path.is_file() or path.with_suffix(".cancel").exists():
        return False
    record=load(path)
    if record.get("state")!="running" or not record.get("steerable") or not handoff.can_steer(QUEUE,mid):
        return False
    command=QUEUE/(mid+"-"+sid+".steer")
    try:
        # Exclusive create keeps a repeated packet from replaying a steering message.
        with command.open("xb") as f:
            f.write(pack(dict(text=text.strip(),until=time.time()+8)))
    except FileExistsError:
        pass
    return True


def steer_result(mid,sid):
    path=QUEUE/(mid+"-"+sid+".receipt")
    return load(path)["accepted"] if path.exists() else None


def open_same(client,cwd,tid,mail):
    actual=client.open(cwd,tid)
    if tid and actual!=tid:
        raise RuntimeError("会话标识不符，已停止")
    return actual


def lookup(thread):
    with sqlite3.connect((CODEX/"state_5.sqlite").as_uri()+"?mode=ro",uri=True) as c:
        row=c.execute("""select cwd from threads where id=? and archived=0 and
            source in ('cli','vscode','appServer') and agent_role is null""",(thread,)).fetchone()
    if not row or not Path(row[0]).is_dir():
        raise ValueError("会话目录不可用")
    # Historical turn state may be stale. Only the live server knows who owns a thread.
    return row[0]


def codex_path():
    folder=Path(os.environ["LOCALAPPDATA"])/"OpenAI"/"Codex"/"bin"
    matches=list(folder.glob("*/codex.exe"))
    if matches:
        return str(max(matches,key=lambda p:p.stat().st_mtime))
    exe=shutil.which("codex.exe")
    if not exe:
        raise ValueError("找不到 Codex CLI")
    return exe


def submit(mail,update=lambda tid,text:None,queued=lambda:None,completed=None,desktop=False):
    thread=mail["thread"]
    if not valid(thread):
        raise ValueError("会话标识无效")
    cancel=QUEUE/(mail["id"]+".cancel")
    if cancel.exists():
        raise RuntimeError("手机已取消发送")
    new=mail["kind"]=="new"
    cwd=HOME.parent if new else lookup(thread)
    text=mail.get("text","").strip()
    image=base64.b64decode(mail.get("image",""),validate=True)
    if len(text)>8000 or len(image)>1000000 or (not text and not image):
        raise ValueError("内容为空或超过限制")
    phone_job=mail["id"] if mail.get("phoneTools") in (1,2,3,4) else None
    native=mail.get("phoneTools") in (3,4)
    runtime=mail.get("phoneTools")==4
    if phone_job and not image:
        from pc.codex import phone_tools
        action=phone_tools.direct(text)
        if runtime and action not in ("camera","microphone"):
            action=None
        elif native and action in ("sensors","battery") and "termux" not in text.lower():
            action=None
        if action:
            result=phone_tools.request(phone_job,action)
            if "image" in result:
                image=base64.b64decode(result["image"],validate=True)
                text+="\n\n[手机已确认并拍摄了随附照片，请直接查看，不要再次调用相机。]"
            else:
                text+="\n\n[随行已获得用户确认，以下是手机"+phone_tools.ACTIONS[action]+"结果，无需再次调用设备]\n"+result["text"]
    with tempfile.TemporaryDirectory(prefix="Suixing-") as folder:
        inputs=[{"type":"text","text":text or "请描述这张照片。"}]
        if image:
            if not image.startswith(b"\xff\xd8\xff"):
                raise ValueError("照片格式错误")
            jpg=Path(folder)/"photo.jpg"
            jpg.write_bytes(image)
            inputs.append({"type":"localImage","path":str(jpg)})
        with codex_rpc.connect(codex_path(),cwd,phone_job,native_checks=native,runtime=runtime) as client:
            if mail.get("phoneTools") in (2,3,4):
                client.mobile_id=phone_job
                client.full_pc=runtime and mail.get("fullPC") is True
            if cancel.exists():
                raise RuntimeError("手机已取消发送")
            try:
                actual=open_same(client,cwd,None if new else thread,mail)
            except codex_rpc.InUse:
                if new:
                    raise
                from pc.bridge import shared_thread
                if image:
                    # The temporary JPEG won't survive a desktop queue or restart.
                    inputs[-1]={"type":"image","url":"data:image/jpeg;base64,"+base64.b64encode(image).decode("ascii")}
                shared_thread.deliver(client,CODEX,thread,mail["id"],inputs,cancel,queued)
                if not runtime and not desktop:
                    return thread,None
                # Release the unused app-server before following the desktop turn.
                actual=None
            if actual is not None:
                if cancel.exists():
                    raise RuntimeError("手机已取消发送")
                client.cancel_path=cancel
                update(actual,"")
                answer=client.turn(actual,inputs,update)
                if completed is not None and native:
                    completed["turn"]=client.turn_id
                return actual,answer
    def started(turn,stream=""):
        write(QUEUE/(mail["id"]+".job"),dict(state="running",shared=not desktop,canonical=thread,
              relayTurn=turn,stream=stream,info="正在回复…"))
    try:
        turn,info=shared_thread.follow(CODEX,thread,mail["id"],cancel,started)
    except (OSError,sqlite3.Error):
        # A delivery receipt is final even if following the writer fails.
        turn,info=None,"电脑已接收，暂时无法跟踪结果，请查看原会话"
    if completed is not None:
        completed["info"]=info
        if turn:
            completed["turn"]=turn
    return thread,None


def transcribe(audio):
    os.environ["HF_HUB_OFFLINE"]="1"
    import torch,numpy as np
    import transformers.utils.import_utils as cfg
    # These optional stacks are unnecessary for Whisper with already decoded PCM.
    cfg._sklearn_available=cfg._librosa_available=cfg._scipy_available=cfg._torchvision_available=False
    from transformers import WhisperProcessor,WhisperForConditionalGeneration
    if len(audio)>450000:
        raise ValueError("录音过大")
    exe=shutil.which("ffmpeg.exe") or r"D:\python\pyt\ffmpeg-2025-08-25-git-1b62f9d3ae-full_build\bin\ffmpeg.exe"
    pcm=subprocess.run([exe,"-nostdin","-loglevel","error","-protocol_whitelist","pipe",
                        "-f","mov","-i","pipe:0","-ac","1","-ar","16000","-t","26","-f","f32le","pipe:1"],
                        input=audio,capture_output=True,check=True,timeout=15,creationflags=subprocess.CREATE_NO_WINDOW).stdout
    wave=np.frombuffer(pcm,dtype=np.float32).copy()
    if len(wave)<5000 or np.max(np.abs(wave))<0.008:
        raise ValueError("音量过低或录音过短")
    torch.set_num_threads(3)
    folder=next((Path.home()/".cache/huggingface/hub/models--openai--whisper-base/snapshots").iterdir())
    proc=WhisperProcessor.from_pretrained(str(folder),local_files_only=True)
    model=WhisperForConditionalGeneration.from_pretrained(str(folder),local_files_only=True)
    feat=proc(wave,sampling_rate=16000,return_tensors="pt",return_attention_mask=True)
    with torch.inference_mode():
        seq=model.generate(feat.input_features,attention_mask=feat.attention_mask,
                           language="zh",task="transcribe",max_new_tokens=240)
    text=proc.batch_decode(seq,skip_special_tokens=True)[0].strip()
    if not text:
        raise ValueError("没有识别到语音")
    return text


def worker(mid):
    if not valid(mid):
        raise ValueError("无效任务")
    path=QUEUE/(mid+".job")
    job=load(path)
    if job["state"]!="running" or "mail" not in job:
        return
    mail=job["mail"]
    try:
        if mail["kind"]=="voice":
            text=transcribe(base64.b64decode(mail["audio"],validate=True))
            result=dict(state="done",text=text,info="转写完成，请核对草稿")
        else:
            local=job.get("local",False)
            managed=job.get("managed",False)
            moved=False
            def progress(tid,text):
                nonlocal moved
                if managed and not moved and tid!=mail["thread"]:
                    handoff.migrate(QUEUE,mid,tid)
                    moved=True
                write(path,dict(state="running",canonical=tid,stream=text,steerable=not local,
                                info="正在回复…" if text else "正在思考…"))
            def queued():
                write(path,dict(state="queued",shared=True,info="原会话排队中 · 可撤回"))
            completed={}
            def waiting():
                write(path,dict(state="queued",shared=True,info="等待上一条完成 · 可撤回"))
            guard=handoff.worker(QUEUE,mid,path.with_suffix(".cancel"),waiting) if managed else nullcontext()
            with guard:
                tid,answer=submit(mail,progress,queued,completed,desktop=local)
            if answer is None:
                result=dict(state="done",canonical=tid,shared=True,info="原会话已接收 · 回复将在这里同步")
                result.update(completed)
            else:
                result=dict(state="done",canonical=tid,stream=answer,info="已回复",**completed)
    except Exception as e:
        safe=str(e) if type(e) in (ValueError,RuntimeError) and str(e).startswith(("手机","会话","内容","照片","找不到","音量","没有识别","Codex ")) else "处理失败，请核对电脑端后重试"
        result=dict(state="error",info=safe)
    if path.with_suffix(".cancel").exists() and result.get("state")!="done" and not result.get("info","").startswith("会话队列"):
        result=dict(state="error",info="已停止 · 请查看会话")
    if job.get("managed"):
        success=result["state"]=="done" and not path.with_suffix(".cancel").exists()
        handoff.finish(QUEUE,mid,success)
    write(path,result)
    path.with_suffix(".cancel").unlink(missing_ok=True)


if __name__=="__main__":
    worker(sys.argv[1])
