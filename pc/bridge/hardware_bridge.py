"""Local DPAPI-encrypted hardware RPC bridge between Python SDK/MCP and live SX3 session."""
from pathlib import Path
import sys
import time
import uuid

_ROOT = str(Path(__file__).resolve().parents[2])
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

from pc.bridge import jobs

HW_DIR = jobs.HOME / "private" / "hardware"


def _cleanup_stale(now=None):
    now = now or time.time()
    if not HW_DIR.is_dir():
        return
    for p in HW_DIR.iterdir():
        if p.suffix in (".hwreq", ".hwres"):
            try:
                if now - p.stat().st_mtime > 120:
                    p.unlink(missing_ok=True)
            except OSError:
                pass


def call(cap, op, params=None, timeout=15.0):
    """Send a hardwareCall through the active live.py SX3 session and wait for hardwareReply."""
    if not isinstance(cap, str) or not cap:
        raise ValueError("cap 必须是非空字符串")
    if not isinstance(op, str) or not op:
        raise ValueError("op 必须是非空字符串")
    if params is not None and not isinstance(params, dict):
        raise ValueError("params 必须是字典")
    timeout = float(timeout)
    if timeout <= 0 or timeout > 60:
        raise ValueError("timeout 必须在 (0, 60] 秒之间")

    HW_DIR.mkdir(parents=True, exist_ok=True)
    _cleanup_stale()
    rid = str(uuid.uuid4())
    req_path = HW_DIR / f"{rid}.hwreq"
    res_path = HW_DIR / f"{rid}.hwres"
    payload = {
        "id": rid,
        "cap": cap,
        "op": op,
        "params": params or {},
        "until": time.time() + timeout,
    }
    jobs.write(req_path, payload)
    deadline = time.monotonic() + timeout
    try:
        while time.monotonic() < deadline:
            if res_path.is_file():
                reply = jobs.load(res_path)
                if reply.get("ok"):
                    return reply.get("result")
                raise RuntimeError(reply.get("error") or "手机硬件调用失败")
            time.sleep(0.03)
        raise TimeoutError("手机硬件调用超时，请确认随行已建立实时连接并勾选允许授权")
    finally:
        req_path.unlink(missing_ok=True)
        res_path.unlink(missing_ok=True)


def pending_requests(dispatched):
    """Return list of (rid, payload) for new, non-expired .hwreq files."""
    if not HW_DIR.is_dir():
        return []
    now = time.time()
    out = []
    for p in sorted(HW_DIR.glob("*.hwreq")):
        rid = p.stem
        if not jobs.valid(rid) or rid in dispatched:
            continue
        try:
            data = jobs.load(p)
        except OSError:
            continue
        if data.get("until", 0) < now:
            p.unlink(missing_ok=True)
            continue
        out.append((rid, {
            "id": rid,
            "cap": data["cap"],
            "op": data["op"],
            "params": data.get("params") or {},
        }))
    return out


def deliver_reply(reply):
    """Persist an incoming hardwareReply from the phone for the waiting caller."""
    if not isinstance(reply, dict):
        return False
    rid = reply.get("id")
    if not jobs.valid(rid):
        return False
    HW_DIR.mkdir(parents=True, exist_ok=True)
    res_path = HW_DIR / f"{rid}.hwres"
    jobs.write(res_path, reply)
    return True
