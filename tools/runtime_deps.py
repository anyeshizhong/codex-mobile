"""Stage python.org's ARM64 Android distribution and build two small PIE programs."""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tarfile
from zipfile import ZipFile, ZIP_DEFLATED

VERSION = "3.14.11"
URL = f"https://www.python.org/ftp/python/{VERSION}/python-{VERSION}-aarch64-linux-android.tar.gz"
SHA256 = "7d4ee7897a964d7045a4f0938d19491583a5e747165d69ad25dfa038189e8ab4"
CACHE = Path(__file__).resolve().parents[1] / "out" / "py66"
LIBS = {"libpython3.14.so", "libcrypto_python.so", "libssl_python.so", "libsqlite3_python.so"}


def archive():
    CACHE.mkdir(parents=True, exist_ok=True)
    file = CACHE / "python.tar.gz"
    candidate = file if file.exists() else file.with_suffix(".part")
    if candidate != file:
        subprocess.run(["curl.exe", "-fsSL", "--retry", "2", "--max-time", "180",
                        "-o", candidate, URL], check=True)
    if hashlib.sha256(candidate.read_bytes()).hexdigest() != SHA256:
        raise ValueError("CPython Android release checksum mismatch")
    if candidate != file:
        candidate.replace(file)
    return file


def stage(work):
    lib = work / "lib" / "arm64-v8a"
    lib.mkdir(exist_ok=True, parents=True)
    assets = work / "assets"
    assets.mkdir(exist_ok=True)
    with tarfile.open(archive()) as src, ZipFile(assets / "runtime.zip", "w", ZIP_DEFLATED) as runtime:
        for item in src:
            if not item.isfile() or not item.name.startswith("./prefix/lib/"):
                continue
            name = item.name.removeprefix("./prefix/lib/")
            if name in LIBS:
                (lib / name).write_bytes(src.extractfile(item).read())
            elif name.startswith("python3.14/") and ".." not in name.split("/"):
                if set(name.split("/")) & {"test", "tests", "idlelib", "tkinter", "turtledemo", "__pycache__"}:
                    continue
                if name.endswith((".py", ".so", ".txt", ".pem", ".whl")):
                    runtime.writestr("lib/" + name, src.extractfile(item).read())
    ndk = Path(os.environ.get("ANDROID_NDK_HOME", r"C:\Program Files (x86)\Android\AndroidNDK\android-ndk-r23c"))
    clang = ndk / "toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe"
    subprocess.run([clang, "--target=aarch64-linux-android26", "-fPIC", "-shared", "-Os",
                    "-Wl,-z,max-page-size=16384", "-Wl,-soname,libtermux.so",
                    work / "termux.c", "-o", lib / "libtermux.so"], check=True)
    import linux_deps
    linux_deps.stage(work)
    for program in ("python", "guard", "linux"):
        subprocess.run([clang, "--target=aarch64-linux-android26", "-fPIE", "-pie", "-Os", "-Wall",
                        "-Werror", "-Wl,-rpath,$ORIGIN", "-Wl,-z,max-page-size=16384",
                        f"native/{program}.c", "-o", lib / f"libsx{program}.so"]
                       + ([lib / "libpython3.14.so"] if program == "python" else []), check=True)


if __name__ == "__main__":
    stage(Path(sys.argv[1]).resolve())
