"""Foreground, paired file exchange. No model or arbitrary host path involved."""
import base64
import hashlib
import os
from pathlib import Path
import sys
import tempfile

_ROOT = Path(__file__).resolve().parents[2]
if str(_ROOT) not in sys.path:
    sys.path.insert(0, str(_ROOT))
from pc.bridge import jobs

ROOT=_ROOT/"Exchange"
LIMIT=1024*1024


def folder():
    ROOT.mkdir(exist_ok=True)
    if ROOT.is_symlink() or ROOT.is_junction() or ROOT.resolve()!=ROOT:
        raise ValueError("收发目录不能是链接")
    return ROOT


def legal(name):
    return (isinstance(name,str) and 0<len(name)<=160 and not name.startswith(".")
            and name==name.strip() and not name.endswith(".") and not Path(name).is_reserved()
            and not any(c in '<>:"/\\|?*' or ord(c)<32 for c in name))


def handle(request,enabled):
    result={}
    try:
        if not isinstance(request,dict) or not jobs.valid(request.get("id")):
            raise ValueError("无效文件请求")
        result["id"]=request["id"]
        if not enabled:
            raise ValueError("电脑已暂停收发")
        root=folder()
        op=request.get("op")
        if op=="list":
            names=sorted(p.name for p in root.iterdir() if legal(p.name)
                         and not p.is_symlink() and p.is_file() and p.stat().st_size<=LIMIT)
            return dict(result,names=names[:200],more=len(names)>200)
        name=request.get("name")
        if not legal(name):
            raise ValueError("文件名不适用于 Windows")
        target=root/name
        if target.is_symlink() or target.resolve().parent!=root:
            raise ValueError("请使用收发目录内的普通文件")
        if op=="get":
            if not target.is_file() or target.stat().st_nlink!=1:
                raise ValueError("文件不可用")
            with target.open("rb") as stream:
                data=stream.read(LIMIT+1)
            if len(data)>LIMIT:
                raise ValueError("文件超过 1 MiB")
            return dict(result,name=name,data=base64.b64encode(data).decode(),
                        sha256=hashlib.sha256(data).hexdigest())
        if op!="put" or not isinstance(request.get("data"),str):
            raise ValueError("无效文件请求")
        data=base64.b64decode(request["data"],validate=True)
        digest=hashlib.sha256(data).hexdigest()
        if len(data)>LIMIT or digest!=request.get("sha256"):
            raise ValueError("大小或校验值不符，未保存")
        with tempfile.NamedTemporaryFile(dir=root,prefix=".sx-",delete=False) as tmp:
            try:
                tmp.write(data)
                tmp.close()
                # Publishing the completed file must never replace an existing name.
                os.link(tmp.name,target)
            finally:
                tmp.close()
                os.unlink(tmp.name)
        return dict(result,name=name,sha256=digest)
    except FileExistsError:
        result["error"]="电脑已有同名文件，未覆盖"
    except ValueError as e:
        result["error"]=str(e)[:90]
    except (OSError,RuntimeError):
        result["error"]="文件操作失败，请检查文件名、大小、目录和校验值"
    return result
