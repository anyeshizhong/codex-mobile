"""Deliver once to the original Codex writer without acquiring or replacing its lock."""
import sqlite3
import json
import time


def turn_for(db,tid,mid):
    return db.execute("""SELECT t.turn_id,t.status FROM thread_items i
        JOIN thread_turns t ON t.thread_id=i.thread_id AND t.turn_id=i.turn_id
        WHERE i.thread_id=? AND i.item_type='userMessage'
        AND json_extract(i.item_json,'$.clientId')=? ORDER BY i.rollout_ordinal DESC LIMIT 1""",
        (tid,mid)).fetchone()


def follow(home,tid,mid,cancel,started,timeout=900):
    """Keep only this phone message pending while the original writer replies."""
    uri=(home/"thread_history_1.sqlite").as_uri()+"?mode=ro"
    db=sqlite3.connect(uri,uri=True,timeout=2)
    try:
        last=time.monotonic()
        last_beat=0
        turn=ordinal=None
        stream=""
        while True:
            now=time.monotonic()
            if cancel.exists():
                return turn,"已关闭手机工具，电脑已接收的任务请在电脑停止"
            if now-last>timeout:
                return turn,"电脑长时间没有新进度，已关闭手机工具，请核对原会话"
            try:
                if turn is None:
                    row=turn_for(db,tid,mid)
                    if row:
                        turn=row[0]
                    elif now-last>15:
                        return None,"原会话已接收，未能确认手机工具关联"
                if turn:
                    row=db.execute("""SELECT t.status,
                        (SELECT max(i.rollout_ordinal) FROM thread_items i
                         WHERE i.thread_id=t.thread_id AND i.turn_id=t.turn_id)
                        FROM thread_turns t WHERE t.thread_id=? AND t.turn_id=?""",(tid,turn)).fetchone()
                    if not row or row[0]!="inProgress":
                        return turn,("已回复" if row and row[0]=="completed" else "电脑任务已结束，请查看原会话")
                    changed=row[1]!=ordinal
                    if changed:
                        ordinal=row[1]
                        last=now
                        # Only public assistant text, never tool payloads or reasoning.
                        msg=db.execute("""SELECT item_json FROM thread_items WHERE thread_id=?
                            AND turn_id=? AND item_type='agentMessage' ORDER BY rollout_ordinal DESC LIMIT 1""",
                            (tid,turn)).fetchone()
                        if msg:
                            item=json.loads(msg[0])
                            if item.get("phase") in (None,"commentary","final_answer"):
                                stream=(item.get("text") or "")[-16000:]
                    if changed or not last_beat or now-last_beat>=20:
                        started(turn,stream)
                        last_beat=now
            except sqlite3.OperationalError:
                pass
            time.sleep(.35)
    finally:
        db.close()


def accepted(db, tid, mid):
    # Match the client id, never a timestamp or a possibly identical desktop prompt.
    return db.execute("""
        SELECT 1 FROM thread_items
        WHERE thread_id=? AND item_type='userMessage'
        AND json_extract(item_json,'$.clientId')=? LIMIT 1
    """, (tid, mid)).fetchone() is not None


def paused(db,tid):
    row=db.execute("""SELECT status FROM thread_turns WHERE thread_id=?
                      ORDER BY rollout_ordinal DESC LIMIT 1""",(tid,)).fetchone()
    return row is not None and row[0] in ("interrupted","failed")


def deliver(client, home, tid, mid, inputs, cancel, queued, timeout=720):
    if cancel.exists():
        raise RuntimeError("手机已取消发送")
    uri = (home/"thread_history_1.sqlite").as_uri()+"?mode=ro"
    db = sqlite3.connect(uri, uri=True, timeout=1)
    try:
        if accepted(db, tid, mid):
            return
        try:
            reply = client.call("thread/queue/add", threadId=tid, input=inputs,
                                clientUserMessageId=mid)["queuedSubmission"]
            qid = reply["id"]
            if not qid or reply.get("clientUserMessageId") != mid:
                raise ValueError("mismatched receipt")
        except (KeyError, ValueError, RuntimeError, OSError) as e:
            raise RuntimeError("会话队列未确认送达，请核对电脑端再重试") from e
        queued()
        deadline = time.monotonic() + timeout
        check_pause = time.monotonic() + 25
        handed_off = False
        while True:
            stalled = False
            try:
                if accepted(db, tid, mid):
                    return
                if not handed_off and time.monotonic() >= check_pause:
                    stalled = paused(db,tid)
                    check_pause = time.monotonic()+5
            except sqlite3.OperationalError:
                pass  # a transient busy projection is not evidence of failed delivery
            if handed_off and time.monotonic() >= deadline:
                raise RuntimeError("会话队列已交接，无法确认撤回，请核对原会话")
            if not handed_off and (stalled or cancel.exists() or time.monotonic() >= deadline):
                try:
                    deleted = client.call("thread/queue/delete", threadId=tid,
                                          queuedSubmissionId=qid)["deleted"]
                except (KeyError, RuntimeError, OSError, ValueError) as e:
                    raise RuntimeError("会话队列撤回未确认，请核对原会话") from e
                if deleted:
                    if cancel.exists():
                        raise RuntimeError("会话队列已撤回 · 原文已保留")
                    if stalled:
                        raise RuntimeError("会话队列暂停，已撤回 · 请在电脑恢复原会话后重试")
                    raise RuntimeError("会话队列等待超时 · 已撤回")
                # The desktop may have claimed it between the read and delete.
                # Never interrupt the desktop's other turn or enqueue a second copy.
                handed_off = True
                deadline = time.monotonic() + 8
            time.sleep(.3)
    finally:
        db.close()
