"""Desktop Suixing MCP. A tool call needs a live phone receipt for this exact turn."""
import json
import msvcrt
import sqlite3
import sys
import time
from contextlib import contextmanager
from pathlib import Path

_ROOT = str(Path(__file__).resolve().parents[2])
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

from pc.bridge import jobs
from pc.codex import phone_tools


def current(db,tid):
    # Never choose the newest job on the computer. Bind all three identifiers.
    return db.execute("""SELECT t.turn_id,json_extract(i.item_json,'$.clientId')
        FROM thread_turns t JOIN thread_items i ON i.thread_id=t.thread_id AND i.turn_id=t.turn_id
        WHERE t.thread_id=? AND t.status='inProgress' AND i.item_type='userMessage'
        AND t.rollout_ordinal=(SELECT max(rollout_ordinal) FROM thread_turns WHERE thread_id=?)
        ORDER BY i.rollout_ordinal DESC LIMIT 1""",(tid,tid)).fetchone()


def resolve(meta,wait=6):
    tid=meta.get("threadId") if isinstance(meta,dict) else None
    if not jobs.valid(tid):
        raise RuntimeError("缺少当前会话标识，无法确认随行请求")
    deadline=time.monotonic()+wait
    uri=(jobs.CODEX/"thread_history_1.sqlite").as_uri()+"?mode=ro"
    db=sqlite3.connect(uri,uri=True,timeout=2)
    try:
        row=current(db,tid)
        if row and jobs.valid(row[1]) and meta.get("turnId",row[0])==row[0]:
            turn,mid=row
            file=jobs.QUEUE/(mid+".job")
            while file.is_file() and not file.with_suffix(".cancel").exists():
                job=jobs.load(file)
                if (job.get("state")=="running" and job.get("shared") is True
                        and job.get("canonical")==tid and job.get("relayTurn")==turn
                        and time.time()-file.stat().st_mtime<60 and current(db,tid)==row):
                    return mid
                if job.get("state")!="queued" or time.monotonic()>=deadline:
                    break
                time.sleep(.15)
    finally:
        db.close()
    raise RuntimeError("当前回合没有匹配的随行手机请求，可能来自电脑、已结束或已撤回。不能据此判断蓝牙断开。")


@contextmanager
def exclusive(mid):
    with (jobs.QUEUE/(mid+".relay")).open("a+b") as lock:
        lock.seek(0)
        try:
            msvcrt.locking(lock.fileno(),msvcrt.LK_NBLCK,1)
        except OSError as ex:
            raise RuntimeError("此消息的上一项手机操作还在执行") from ex
        try:
            yield
        finally:
            lock.seek(0)
            msvcrt.locking(lock.fileno(),msvcrt.LK_UNLCK,1)


def dispatch(method,params):
    if method=="initialize":
        from pc.codex import codex_rpc
        response=phone_tools.dispatch(None,method,params,runtime=True)
        response["instructions"]=(
            "Only for Suixing phone turns or requests to build a Suixing preview."
            +codex_rpc.APP_CONTEXT+" Only when creating or editing a demo:"+codex_rpc.DEMO_CONTEXT
        )
        return response
    if method=="tools/list":
        tools=phone_tools.runtime_tools()
        return {"tools":[dict(t,description="Only on active mobile-originated turns in this thread. "+t["description"]) for t in tools]}
    if method!="tools/call":
        return phone_tools.dispatch(None,method,params,runtime=True)
    try:
        meta=params.get("_meta")
        mid=resolve(meta)
        with exclusive(mid):
            if resolve(meta,wait=0)!=mid:
                raise RuntimeError("当前手机消息已改变")
            return phone_tools.dispatch(mid,method,params,native=True,runtime=True)
    except RuntimeError as e:
        return {"isError":True,"content":[{"type":"text","text":str(e)[:160]}]}


def serve():
    for raw in sys.stdin.buffer:
        try:
            ev=json.loads(raw)
            if "id" not in ev:
                continue
            out={"jsonrpc":"2.0","id":ev["id"]}
            try:
                out["result"]=dispatch(ev["method"],ev.get("params",{}))
            except Exception:
                out["error"]={"code":-32602,"message":"Suixing could not validate the active phone request"}
            print(json.dumps(out),flush=True)
        except (ValueError,TypeError):
            continue


if __name__=="__main__":
    serve()
