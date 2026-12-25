"""Per-thread input ownership. Never grants permissions or interrupts a turn."""
from contextlib import contextmanager, closing
import os
import sqlite3
import threading
import time

IDLE = 180
STALE = 90
BEAT = 15


@contextmanager
def database(root, write=False):
    root.mkdir(exist_ok=True, parents=True)
    with closing(sqlite3.connect(root/"handoff.sqlite", timeout=3)) as db:
        db.row_factory = sqlite3.Row
        db.execute("""CREATE TABLE IF NOT EXISTS focus(
            tid TEXT PRIMARY KEY, mid TEXT UNIQUE, owner TEXT, updated REAL)""")
        db.execute("""CREATE TABLE IF NOT EXISTS work(
            seq INTEGER PRIMARY KEY, tid TEXT, mid TEXT UNIQUE, origin TEXT,
            beat REAL, UNIQUE(tid,origin))""")
        with db:
            if write:
                db.execute("BEGIN IMMEDIATE")
                now = time.time()
                db.execute("DELETE FROM work WHERE beat<=? OR beat>?", (now-STALE, now+STALE))
                db.execute("""DELETE FROM focus WHERE (updated<=? OR updated>?)
                           AND NOT EXISTS(SELECT 1 FROM work WHERE work.tid=focus.tid)""",
                           (now-86400, now+STALE))
            yield db


def _rows(db, now):
    rows = db.execute("""SELECT f.tid,f.mid,f.owner,f.updated,
        (SELECT w.mid FROM work w WHERE w.tid=f.tid AND beat>? AND beat<=?
            ORDER BY w.seq LIMIT 1) AS running,
        (SELECT w.mid FROM work w WHERE w.tid=f.tid AND origin='desktop'
            AND beat>? AND beat<=?) AS local
        FROM focus f ORDER BY f.updated DESC""", (now-STALE, now+STALE)*2)
    result = {}
    for row in rows:
        item = dict(row)
        age = now-item["updated"]
        if not item["running"]:
            if age < -STALE or age >= 86400:
                continue
            if age >= IDLE:
                item["owner"] = "desktop"
        result[item["tid"]] = item
    return result


def snapshot(root):
    if not (root/"handoff.sqlite").exists():
        return {}
    with database(root) as db:
        return _rows(db, time.time())


def claim(root, tid, mid, desktop=False):
    # A local send rechecks the visible lock inside the transaction. A phone
    # arriving during a PC task gets the next slot, never that task's rights.
    origin = "desktop" if desktop else "phone"
    with database(root, True) as db:
        now = time.time()
        if desktop and _rows(db, now).get(tid, {}).get("owner") == "phone":
            raise RuntimeError("手机已接管，请先点击接管")
        if db.execute("SELECT 1 FROM work WHERE tid=? AND origin=?", (tid, origin)).fetchone():
            raise RuntimeError("会话中已有待处理消息，请等待回复")
        db.execute("INSERT INTO work(tid,mid,origin,beat) VALUES(?,?,?,?)", (tid,mid,origin,now))
        db.execute("INSERT OR REPLACE INTO focus VALUES(?,?,?,?)", (tid,mid,origin,now))


def migrate(root, mid, canonical):
    with database(root, True) as db:
        db.execute("UPDATE work SET tid=? WHERE mid=?", (canonical, mid))
        db.execute("UPDATE focus SET tid=? WHERE mid=?", (canonical, mid))


def take(root, tid, mid):
    with database(root, True) as db:
        return db.execute("""UPDATE focus SET owner='desktop',updated=?
            WHERE tid=? AND mid=? AND owner='phone'""", (time.time(),tid,mid)).rowcount == 1


def can_steer(root, mid):
    if not (root/"handoff.sqlite").exists():
        return True  # legacy job
    with database(root) as db:
        row = db.execute("""SELECT f.owner,f.mid FROM work w JOIN focus f ON f.tid=w.tid
                            WHERE w.mid=?""", (mid,)).fetchone()
        return row is None or (row["owner"] == "phone" and row["mid"] == mid)


def finish(root, mid, success):
    with database(root, True) as db:
        db.execute("DELETE FROM work WHERE mid=?", (mid,))
        # An older completion must not release a newer turn or undo a takeover.
        db.execute("""UPDATE focus SET updated=?,owner=CASE WHEN ? THEN owner ELSE 'desktop' END
                      WHERE mid=?""", (time.time(),success,mid))


def _heartbeat(root, mid, stop):
    while not stop.wait(BEAT):
        try:
            with database(root, True) as db:
                if not db.execute("UPDATE work SET beat=? WHERE mid=?", (time.time(),mid)).rowcount:
                    return
        except (sqlite3.Error, OSError):
            continue


@contextmanager
def worker(root, mid, cancel, waiting):
    # Independent of the radio, screen state, and model text output.
    stop = threading.Event()
    threading.Thread(target=_heartbeat, args=(root,mid,stop), daemon=True).start()
    try:
        deadline = time.monotonic()+900
        announced = False
        while True:
            with database(root) as db:
                first = db.execute("""SELECT mid FROM work WHERE tid=(SELECT tid FROM work WHERE mid=?)
                    AND beat>? ORDER BY seq LIMIT 1""", (mid,time.time()-STALE)).fetchone()
            if not first or time.monotonic() >= deadline:
                raise RuntimeError("会话等待超时，请核对后重试")
            if cancel.exists():
                raise RuntimeError("会话排队已取消")
            if first[0] == mid:
                break
            if not announced:
                waiting()
                announced = True
            if (root/(mid+".job")).exists() and time.time()-(root/(mid+".job")).stat().st_mtime>30:
                # Only waiters need this. Active turns have their own progress
                # watchdog and the desktop MCP requires a real relay heartbeat.
                os.utime(root/(mid+".job"),None)
            time.sleep(.25)
        yield
    finally:
        stop.set()
