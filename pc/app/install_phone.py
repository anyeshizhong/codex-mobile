"""USB setup for one Android phone. --check only reads properties."""
import argparse
import ctypes
import os
from pathlib import Path
import re
import subprocess
import sys

_ROOT = str(Path(__file__).resolve().parents[2])
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

from pc.bridge import sync

VERSION = 27


def select_apk(api, abis):
    if int(api) < 26:
        raise ValueError("随行需要 Android 8.0 或更高版本。")
    if not abis.strip():
        raise ValueError("无法识别处理器，请重新授权 USB 调试。")
    return "Suixing121.apk" if "arm64-v8a" in abis.split(",") else "Suixing121-portable.apk"


def profile_for(serial, installed):
    if sync.PROFILE:
        return sync.PROFILE
    alias = sync.usb_profile(serial)
    if sync.phone_folder(alias).exists():
        return alias
    if not installed and sync.SECRET.exists():
        return alias
    return ""


def inspect_phone():
    serial = sync.usb_serial()
    def prop(name):
        return sync.adb("shell", "getprop", "ro." + name, serial=serial)
    model = prop("product.model")
    release = prop("build.version.release")
    apk = select_apk(prop("build.version.sdk"), prop("product.cpu.abilist"))
    package = sync.adb("shell", "dumpsys", "package", sync.PACKAGE, serial=serial)
    match = re.search(r"\bversionCode=(\d+)", package)
    if not match and "Package [" + sync.PACKAGE + "]" in package:
        raise ValueError("未能确定已安装版本，已停止。")
    return serial, model, release, apk, int(match[1]) if match else 0


def install(serial, apk):
    path = sync.ROOT / apk
    if not path.is_file():
        raise FileNotFoundError(f"缺少 {apk}，请将安装包放在随行目录。")
    result = subprocess.run([sync.ADB, "-s", serial, "install", "-r", str(path)],
                            capture_output=True, timeout=180, creationflags=subprocess.CREATE_NO_WINDOW)
    if result.returncode or b"Success" not in result.stdout:
        reason = re.search(rb"INSTALL_[A-Z_]+", result.stdout + result.stderr)
        code = reason[0].decode() if reason else "请在手机上确认 USB 安装"
        if code in ("INSTALL_FAILED_USER_RESTRICTED", "INSTALL_CANCELED_BY_USER"):
            raise RuntimeError("手机系统阻止了 USB 安装，或安装确认已取消。\n"
                               "请检查开发者选项里的「USB安装」并在手机上确认安装。\n"
                               f"也可将 {apk} 复制到手机的 Download 文件夹，用文件管理打开安装，"
                               "然后重新运行安装助手。无需卸载旧版。")
        raise RuntimeError("安装未完成。"+code+"。请勿卸载或清除旧应用数据。")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    serial, model, release, apk, version = inspect_phone()
    profile = profile_for(serial, version)
    edition = "兼容版" if "portable" in apk else "完整版"
    action = "安装" if not version else "升级" if version < VERSION else "打开"
    summary = f"{model}  ·  Android {release}\n{action}随行 12.1"
    if version < VERSION:
        summary += " " + edition
    if version > VERSION:
        raise ValueError("手机上的版本更新，已跳过安装。")
    if args.check:
        print(summary, apk, "原配置" if not profile else "独立配置")
        return
    from tkinter import messagebox
    find_window = ctypes.windll.user32.FindWindowW
    find_window.restype = ctypes.c_void_p
    if find_window(None, "随行 · Codex 同步"):
        raise RuntimeError("请先退出电脑上的随行同步窗口，再重新运行安装助手。")
    if version and sync.SECRET.exists() and not profile:
        reuse = messagebox.askyesnocancel("随行 · 选择配对", model +
                " 已装有随行。它是原来与电脑默认配对的手机吗？\n\n是：继续使用原配对。\n否：为这台手机使用独立配置。")
        if reuse is None:
            return
        if not reuse:
            profile = profile_for(serial, False)
    if not messagebox.askokcancel("随行 · 手机设置", summary +
            ("\n\n将使用独立的手机配置。" if profile else "\n\n将使用默认的手机配置。") +
            "\n只连接你信任的设备。配对后可查看电脑上的 Codex 对话。"):
        return
    # Reserve only a new profile. Never overwrite an existing pairing key.
    sync.phone_folder(profile).mkdir(parents=True, exist_ok=True)
    if version < VERSION:
        install(serial, apk)
    sync.open_app(serial)
    env = dict(os.environ, SUIXING_SERIAL=serial, SUIXING_PHONE=profile, SUIXING_ADB=sync.ADB)
    subprocess.Popen([str(Path(sys.executable).with_name("pythonw.exe")),
                      str(sync.ROOT/"pc/app/desktop.pyw"), "--auto-once"], cwd=sync.ROOT, env=env)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
        if "--check" in sys.argv:
            sys.exit(str(error))
        from tkinter import messagebox
        messagebox.showerror("随行 · 手机设置", str(error))
        sys.exit(1)
