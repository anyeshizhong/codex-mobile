"""Bidirectional Suixing bridge. SQLite projections are always opened read-only."""
import argparse
import base64
from contextlib import contextmanager, closing
import ctypes as ct
import gzip
import hashlib
import ipaddress
import json
import os
from pathlib import Path, PureWindowsPath
import re
import select
import shutil
import socket
import sqlite3
import struct
import subprocess
import sys
import time
import uuid
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.exceptions import InvalidTag
import win32crypt

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))


def phone_folder(name):
    base = ROOT / "private"
    if not name:
        return base
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,32}", name):
        raise ValueError("手机配置名请使用 1–32 个英文字母、数字、下划线或短横线")
    return base / ("phone-" + name.lower())


PROFILE = os.getenv("SUIXING_PHONE", "").strip()
SECRET = phone_folder(PROFILE) / "link.dpapi"
SERIAL = (os.getenv("SUIXING_SERIAL") or os.getenv("ANDROID_SERIAL") or "").strip()
PACKAGE = "local.suixing.codex"
PORT = 38473
UUID_BT = uuid.UUID("320cefc2-0738-481d-971c-89933ab05f68")


def find_adb():
    selected = os.getenv("SUIXING_ADB") or shutil.which("adb")
    if selected:
        return selected
    roots = [os.getenv("ANDROID_HOME"), os.getenv("ANDROID_SDK_ROOT"),
             Path.home()/"AppData/Local/Android/Sdk",
             Path(os.getenv("ProgramFiles(x86)", r"C:\Program Files (x86)"))/"Android/android-sdk"]
    for root in roots:
        if root and (exe := Path(root)/"platform-tools/adb.exe").is_file():
            return str(exe)
    return "adb.exe"


ADB = find_adb()
CODEX = Path(os.environ.get("CODEX_HOME", Path.home()/".codex"))


class UsbError(RuntimeError):
    pass


def _adb(*args):
    try:
        p = subprocess.run([ADB, *args], capture_output=True, timeout=15,
                           creationflags=subprocess.CREATE_NO_WINDOW)
    except FileNotFoundError:
        raise UsbError("找不到 adb.exe，请检查安装或设置 SUIXING_ADB") from None
    if p.returncode:
        error = p.stderr.decode("utf8", "replace").lower()
        if "no devices" in error or "no device" in error:
            raise UsbError("未检测到 USB 手机，请连接数据线并开启 USB 调试")
        if "more than one" in error:
            raise UsbError("检测到多台 USB 设备，请只连接目标手机或设置 SUIXING_SERIAL")
        if "unauthorized" in error:
            raise UsbError("请解锁手机并允许这台电脑进行 USB 调试")
        raise UsbError("USB 不可用，请检查数据线、调试授权和设备状态")
    return p.stdout.decode("utf8", "replace").strip()


def usb_serial():
    if SERIAL:
        return SERIAL
    serial = _adb("-d", "get-serialno")
    if not serial or serial == "unknown" or len(serial.split()) != 1:
        raise UsbError("未识别到 USB 手机，请检查调试授权")
    return serial


def usb_profile(serial):
    return "usb-" + hashlib.sha256(serial.encode()).hexdigest()[:12]


def detect_paired_usb():
    """Prefer the selected phone's existing pairing, without creating any keys."""
    global PROFILE, SECRET, SERIAL
    if PROFILE or not any((ROOT / "private").glob("phone-usb-*/link.dpapi")):
        return False
    try:
        serial = usb_serial()
    except (UsbError, subprocess.TimeoutExpired):
        return False
    profile = usb_profile(serial)
    secret = phone_folder(profile) / "link.dpapi"
    if not secret.is_file():
        return False
    PROFILE, SECRET, SERIAL = profile, secret, serial
    return True


def adb(*args, serial=None):
    return _adb("-s", serial or usb_serial(), *args)


def open_app(serial):
    if not adb("shell", "pm", "path", PACKAGE, serial=serial).startswith("package:"):
        raise RuntimeError("请先安装随行 APK")
    adb("shell", "am", "start", "-n", PACKAGE + "/.Main", serial=serial)


def pair():
    if SECRET.exists():
        raise RuntimeError("电脑已有配对密钥，请直接同步")
    SECRET.parent.mkdir(exist_ok=True, parents=True)
    # Fail before claiming a one-time pairing if the desktop profile is unavailable.
    win32crypt.CryptProtectData(b"check", "Suixing", None, None, None, 1)
    serial = usb_serial()
    open_app(serial)
    result = adb("shell", "content", "call", "--uri", "content://" + PACKAGE + ".pair",
                 "--method", "pair", serial=serial)
    m = re.search(r"paired=([a-zA-Z0-9+/]{43}=)", result)
    if not m:
        raise RuntimeError("配对失败。请确认手机已解锁，且应用未与另一台电脑配对")
    key = base64.b64decode(m[1], validate=True)
    blob = win32crypt.CryptProtectData(key, "Suixing", None, None, None, 1)
    with SECRET.open("xb") as f:
        f.write(blob)
    if read_key() != key:
        raise RuntimeError("Windows 密钥验证失败")
    open_app(serial)


def read_key():
    if not SECRET.exists():
        raise RuntimeError("请先用 USB 配对")
    return win32crypt.CryptUnprotectData(SECRET.read_bytes(), None, None, None, 1)[1]


def compact(s, n):
    return " ".join(s.split())[:n]


def message(item, stamp):
    if item["type"] == "userMessage":
        text = "\n".join(e.get("text", "") for e in item.get("content", [])
                         if e.get("type") == "text").strip()
        if text.startswith(("<environment_context>", "<send_user_message_question_reply>",
                            "<permissions instructions>", "<turn_aborted>", "<subagent_notification>",
                            "# AGENTS.md instructions", "<INSTRUCTIONS>")):
            return
        photos=sum(e.get("type") in ("image","localImage") for e in item.get("content",[]))
        if photos:
            return {"role":"u","time":stamp or 0,"text":text or "照片","photos":photos}
        role = "u"
    elif item["type"] == "agentMessage" and item.get("phase") in (None, "final_answer"):
        text = (item.get("text") or "").strip()
        role = "a"
    else:
        return
    if text:
        return {"role": role, "time": stamp or 0, "text": text}


def snapshot(known, only=None, pending=None):
    # Read the two local projections, never open credentials or raw tool transcripts.
    with closing(sqlite3.connect((CODEX/"thread_history_1.sqlite").as_uri()+"?mode=ro", uri=True, timeout=3)) as c:
        c.execute("ATTACH DATABASE ? AS st", ((CODEX/"state_5.sqlite").as_uri()+"?mode=ro",))
        c.execute("PRAGMA query_only=ON")
        c.execute("BEGIN")
        rows = c.execute("""SELECT t.id,substr(coalesce(nullif(t.name,''),t.title,''),1,200),
               t.cwd,coalesce(t.updated_at_ms,t.updated_at*1000),p.items_revision,p.next_rollout_ordinal,
               (SELECT status='inProgress' AND started_at>unixepoch()-7200 FROM thread_turns
                WHERE thread_id=t.id ORDER BY rollout_ordinal DESC LIMIT 1)
             FROM st.threads t JOIN thread_history_projection_state p ON p.thread_id=t.id
             WHERE t.source in ('vscode','cli','appServer') AND t.archived=0 AND t.agent_role IS NULL
             ORDER BY 4 DESC""").fetchall()
        if not rows:
            raise RuntimeError("没有可读取的会话，手机副本保持不变")
        active, changes = set(), []
        for tid, name, cwd, updated, rev, ordinal, busy in rows:
            active.add(tid)
            if only and tid != only:
                continue
            project = PureWindowsPath(cwd or "").name or "Codex"
            revision = hashlib.sha256(repr((4, name, project, rev, ordinal, busy)).encode()).hexdigest()[:32]
            if known.get(tid) == revision:
                continue
            messages = []
            for raw, stamp, turn in c.execute("""SELECT item_json, created_at_ms, turn_id FROM thread_items
              WHERE thread_id=? AND item_type IN ('userMessage','agentMessage') ORDER BY rollout_ordinal""", (tid,)):
                item=json.loads(raw)
                if pending and item.get("type")=="userMessage" and pending.get(item.get("clientId"))==tid:
                    # The Android outbox is still showing this message. Do not
                    # also publish the desktop's copy during the hand-off race.
                    messages=None
                    break
                m = message(item, stamp)
                if m:
                    if turn:
                        m["turn"]=turn
                    messages.append(m)
            if messages is None:
                continue
            if not any(m["role"] == "u" for m in messages):
                active.discard(tid)
                continue
            title = compact(name or messages[0]["text"], 72) or "未命名会话"
            # Split very long messages into selectable pieces that fit old Android text views.
            chunks = []
            for m in messages:
                # Keep complete interactive HTML blocks together for the offline viewer.
                size=96000 if m["role"]=="a" and "```html" in m["text"].lower() else 5000
                for start in range(0, len(m["text"]), size):
                    chunk=dict(m,text=m["text"][start:start+size])
                    if start:
                        chunk.pop("photos",None)
                    chunks.append(chunk)
            changes.append(dict(id=tid, rev=revision, title=title, project=project[:80],busy=bool(busy),
                                time=updated, preview=compact(messages[-1]["text"], 108), messages=chunks))
    return {"chats": changes, "drop": [] if only else sorted(set(known)-active)}


def get_bytes(s, n):
    b = bytearray()
    while len(b) < n:
        chunk = s.recv(min(n-len(b), 65536))
        if not chunk:
            raise ConnectionError("连接已断开，请打开手机应用并确认配对")
        b.extend(chunk)
    return bytes(b)


def exchange(s, key, only=None, allow=False):
    token = get_bytes(s, 32)
    aes = AESGCM(key)
    def send(i, payload):
        iv = os.urandom(12)
        data = iv + aes.encrypt(iv, payload, token + bytes([i]))
        s.sendall(struct.pack(">I", len(data))+data)

    def receive(i):
        n, = struct.unpack(">I", get_bytes(s, 4))
        if not 28 <= n <= 3000000:
            raise ValueError("无效响应")
        data = get_bytes(s, n)
        return aes.decrypt(data[:12], data[12:], token + bytes([i]))

    send(0, b"SX2")
    manifest = json.loads(receive(1))
    known = manifest["versions"]
    delta = snapshot(known, only)
    from pc.bridge import jobs
    reply = jobs.receive(manifest.get("mail"), allow)
    if reply:
        delta["answer"] = reply
    raw = json.dumps(delta, ensure_ascii=False, separators=(",", ":")).encode()
    wire = gzip.compress(raw, compresslevel=3)
    if len(wire) > 15999972 or len(raw) > 48000000:
        raise ValueError("更新过大，未发送")
    send(2, wire)
    if receive(3) != b"OK":
        raise ValueError("手机没有确认更新")
    return "已同步 %d 个会话，移除 %d 个，传输 %.1f KB" % (len(delta["chats"]),len(delta["drop"]),len(wire)/1024) + ("\n"+reply["info"] if reply else "")


def bluetooth_address(label):
    """A saved display label may be available before Windows finishes enumeration."""
    return label.rsplit(" · ",1)[-1].strip()


def bluetooth(target):
    # Windows SOCKADDR_BTH uses 1-byte packing. SDP resolves the Android service by UUID.
    mac = target.replace(":", "").replace("-", "")
    if not re.fullmatch("[0-9a-fA-F]{12}", mac):
        raise ValueError("请选择已配对的蓝牙手机或输入蓝牙地址")
    addr = struct.pack("<HQ16sI", socket.AF_BLUETOOTH, int(mac,16), UUID_BT.bytes_le, 0)
    s = socket.socket(socket.AF_BLUETOOTH,socket.SOCK_STREAM,socket.BTPROTO_RFCOMM)
    try:
        ws = ct.WinDLL("Ws2_32.dll")
        ws.connect.argtypes = (ct.c_size_t,ct.c_char_p,ct.c_int)
        s.setblocking(False)
        if ws.connect(s.fileno(),addr,len(addr)):
            code = ws.WSAGetLastError()
            if code != 10035:
                raise ct.WinError(code)
            _,ready,err = select.select([], [s], [s], 15)
            if not ready or err or s.getsockopt(socket.SOL_SOCKET,socket.SO_ERROR):
                raise ConnectionError("蓝牙连接失败，请确认系统配对并打开手机应用")
        return s
    except Exception:
        s.close()
        raise


def bluetooth_api():
    class Search(ct.Structure):
        _fields_ = [("size",ct.c_ulong),("authenticated",ct.c_int),("remembered",ct.c_int),
                    ("unknown",ct.c_int),("connected",ct.c_int),("inquiry",ct.c_int),
                    ("timeout",ct.c_ubyte),("radio",ct.c_void_p)]
    class Info(ct.Structure):
        _fields_ = [("size",ct.c_ulong),("address",ct.c_ulonglong),("kind",ct.c_ulong),
                    ("connected",ct.c_int),("remembered",ct.c_int),("authenticated",ct.c_int),
                    ("times",ct.c_ushort*16),("name",ct.c_wchar*248)]
    api = ct.WinDLL("bthprops.cpl")
    api.BluetoothFindFirstDevice.restype = ct.c_void_p
    return api, Search, Info


def paired_devices():
    api, Search, Info = bluetooth_api()
    p, d = Search(ct.sizeof(Search),1,1),Info(ct.sizeof(Info))
    handle = api.BluetoothFindFirstDevice(ct.byref(p),ct.byref(d))
    found = {}
    if handle:
        try:
            while True:
                if d.authenticated and ((d.kind>>8)&31)==2:
                    mac = ":".join(re.findall("..","%012X"%d.address))
                    found[d.name+" · "+mac] = mac
                if not api.BluetoothFindNextDevice(ct.c_void_p(handle),ct.byref(d)):
                    break
        finally:
            api.BluetoothFindDeviceClose(ct.c_void_p(handle))
    return found


@contextmanager
def connection(via, target):
    port = None
    try:
        if via=="usb":
            serial = usb_serial()
            port = int(adb("forward","tcp:0",f"tcp:{PORT}",serial=serial))
            s = socket.create_connection(("127.0.0.1",port),timeout=5)
        elif via=="wifi":
            ip = ipaddress.IPv4Address(target.strip())
            if not any(ip in ipaddress.ip_network(net) for net in ("10.0.0.0/8","172.16.0.0/12","192.168.0.0/16")):
                raise ValueError("请输入手机的局域网 IPv4 地址")
            s = socket.create_connection((str(ip),PORT),timeout=6)
        else:
            for attempt in range(2):
                try:
                    s = bluetooth(target)
                    break
                except OSError:
                    if attempt:
                        raise
                    time.sleep(1.5)
        with s:
            s.settimeout(80)
            yield s
    finally:
        if port is not None:
            try:
                adb("forward","--remove","tcp:"+str(port),serial=serial)
            except (UsbError, subprocess.TimeoutExpired):
                # Disconnecting the cable also removes adb's port forwarding.
                pass


def sync(via, target="", only=None, allow=False):
    key = read_key()
    with connection(via, target) as s:
        return exchange(s,key,only,allow)


def main():
    ap=argparse.ArgumentParser()
    ap.add_argument("action",choices=["pair","usb","wifi","bt","check","devices"])
    ap.add_argument("target",nargs="?",default="")
    ap.add_argument("--only")
    ap.add_argument("--allow-submit", action="store_true")
    args=ap.parse_args()
    if args.action=="check":
        chats=snapshot({},args.only)["chats"]
        print("会话",len(chats),"文字片段",sum(len(x["messages"]) for x in chats),
              "最大会话字节",max((len(json.dumps(x,ensure_ascii=False).encode()) for x in chats),default=0))
    elif args.action=="devices":
        print("已配对手机",len(paired_devices()))
    elif args.action=="pair":
        pair()
        print("USB 配对完成")
    else:
        print(sync(args.action,args.target,args.only,args.allow_submit))


if __name__=="__main__":
    try:
        main()
    except InvalidTag:
        sys.exit("配对验证失败")
    except (OSError, RuntimeError, ValueError, sqlite3.Error) as e:
        sys.exit(str(e))
