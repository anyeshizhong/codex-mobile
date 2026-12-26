"""Stage a pinned subset of Debian 12 arm64. Nothing from a .deb is run during staging."""
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tarfile

HERE = Path(__file__).resolve().parent
CACHE = HERE.parent / "out" / "linux"
PACKAGES = json.loads((HERE / "debian12.json").read_text("utf8"))
FILES = {
    "bin/bash": "bash", "bin/busybox": "busybox", "usr/bin/make": "make",
    "lib/aarch64-linux-gnu/ld-linux-aarch64.so.1": "ld",
    "lib/aarch64-linux-gnu/libc.so.6": "c",
    "lib/aarch64-linux-gnu/libdl.so.2": "dl",
    "lib/aarch64-linux-gnu/libresolv.so.2": "resolv",
    "lib/aarch64-linux-gnu/libm.so.6": "m",
    "lib/aarch64-linux-gnu/libpthread.so.0": "pthread",
    "lib/aarch64-linux-gnu/libtinfo.so.6.4": "tinfo",
}


def payload(deb):
    if not deb.startswith(b"!<arch>\n"):
        raise ValueError("not a Debian package")
    offset = 8
    while offset + 60 <= len(deb):
        header = deb[offset:offset+60]
        size = int(header[48:58])
        offset += 60
        if size < 0 or offset+size > len(deb):
            raise ValueError("invalid archive size")
        if header.startswith(b"data.tar."):
            return io.BytesIO(deb[offset:offset+size])
        offset += size + size % 2
    raise ValueError("missing data archive")


def fetch(package):
    url, checksum = PACKAGES[package]
    path = CACHE / (package + ".deb")
    candidate = path if path.is_file() else path.with_suffix(".part")
    if candidate != path:
        subprocess.run(["curl.exe", "-fsSL", "--max-time", "120", "--retry", "2",
                        "https://deb.debian.org/debian/" + url, "-o", candidate], check=True)
    data = candidate.read_bytes()
    if hashlib.sha256(data).hexdigest() != checksum:
        raise ValueError("Debian checksum mismatch: " + package)
    if candidate != path:
        candidate.replace(path)
    return data


def stage(work):
    CACHE.mkdir(parents=True, exist_ok=True)
    assets = work / "assets" / "debian"
    assets.mkdir(parents=True, exist_ok=True)
    libs = work / "lib" / "arm64-v8a"
    missing = set(FILES) | {"lib/terminfo/x/xterm-256color"}
    for package in PACKAGES:
        copyright_file = assets / (package + "-copyright.txt")
        with tarfile.open(fileobj=payload(fetch(package))) as archive:
            for item in archive:
                if not item.isfile():
                    continue
                path = item.name.removeprefix("./")
                if path in FILES:
                    dest = libs / ("libsxd_" + FILES[path] + ".so")
                elif path == "lib/terminfo/x/xterm-256color":
                    dest = assets / "xterm-256color"
                elif path == f"usr/share/doc/{package}/copyright":
                    dest = copyright_file
                else:
                    continue
                dest.write_bytes(archive.extractfile(item).read())
                missing.discard(path)
        if not copyright_file.is_file():
            raise ValueError("Missing notice for " + package)
    if missing:
        raise ValueError(f"Missing Debian files: {missing}")
