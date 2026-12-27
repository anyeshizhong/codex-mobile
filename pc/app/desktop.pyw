import tkinter as tk
from tkinter import ttk
import json
import os
import queue
import threading
import time
import re
import sys
from pathlib import Path
import subprocess
import winreg
import ctypes
from ctypes import wintypes

for arg in sys.argv[1:]:
    if arg.startswith("--phone="):
        os.environ["SUIXING_PHONE"]=arg.split("=",1)[1]
_ROOT = str(Path(__file__).resolve().parents[2])
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)
from pc.bridge import exchange, sync, live
from pc.app import mirror
from cryptography.exceptions import InvalidTag

if "--detect-usb" in sys.argv and sync.detect_paired_usb():
    sys.argv.append("--auto-once")

SETTINGS = sync.SECRET.parent / "settings.json"
TITLE="随行 · Codex 同步"
RUN=r"Software\Microsoft\Windows\CurrentVersion\Run"
ENTRY="SuixingCodexMobile"


def login_command():
    args=[str(Path(sys.executable).with_name("pythonw.exe")),str(sync.ROOT/"pc/app/desktop.pyw")]
    if sync.PROFILE:
        args.append("--phone="+sync.PROFILE)
    return subprocess.list2cmdline(args)


def at_login():
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER,RUN) as key:
            return winreg.QueryValueEx(key,ENTRY)[0]==login_command()
    except OSError:
        return False


class Desktop:
    def __init__(self, root):
        self.root = root
        root.title(TITLE)
        root.configure(bg="#f2f6f5")
        root.resizable(False, False)
        root.option_add("*Font", ("Microsoft YaHei UI", 10))
        cfg = self._load_settings()
        default_via = "auto"
        # A wired test session should not overwrite the saved Bluetooth choice.
        self.preferred = cfg.get("via", default_via)
        self.wired_once = "--usb-once" in sys.argv or "--auto-once" in sys.argv
        self.via = tk.StringVar(value="auto" if "--auto-once" in sys.argv else "usb" if self.wired_once else self.preferred)
        self.allow = tk.BooleanVar(value=cfg.get("allow", sync.SECRET.exists()))
        self.enabled=threading.Event()
        self.stop=threading.Event()
        self.generation=0
        self.permission(save=False)
        self.ip = tk.StringVar(value=cfg.get("ip", ""))
        self.bt = tk.StringVar(value=cfg.get("bt", ""))
        self.jobs = queue.Queue()
        self.busy = False
        self.devices = {}
        self._autostart = sync.SECRET.exists() and "--offline" not in sys.argv
        h = tk.Frame(root,bg="#103d3c",padx=22,pady=16)
        h.pack(fill="x")
        tk.Label(h,text="随行   /   Codex   12.1",bg="#103d3c",fg="white",
                 font=("Microsoft YaHei UI",16,"bold")).pack(anchor="w")
        tk.Label(h,text="电脑 ⇄ "+(sync.PROFILE or "Android 手机")+"     ·     双向加密同步",bg="#103d3c",fg="#93eed0").pack(anchor="w")
        f = tk.Frame(root,bg="#f2f6f5",padx=22,pady=16)
        f.pack(fill="both")
        self.pairbtn = tk.Button(f,text="首次 USB 配对",command=lambda:self.run(True),relief="flat",bg="#d8f4e9",fg="#006955",pady=6)
        self.pairbtn.pack(fill="x")
        self.update_pair()
        modes = tk.Frame(f,bg="#f2f6f5")
        modes.pack(fill="x",pady=(14,7))
        for title,mode in [("自动","auto"),("USB","usb"),("蓝牙","bt"),("Wi-Fi","wifi")]:
            tk.Radiobutton(modes,text=title,value=mode,variable=self.via,command=self.change,
                           bg="#f2f6f5",activebackground="#f2f6f5",fg="#103d3c").pack(side="left",padx=8)
        self.params = tk.Frame(f,bg="#f2f6f5")
        self.params.pack(fill="x")
        self.tip = tk.Label(f,bg="#f2f6f5",fg="#526b6a",justify="left",wraplength=400)
        self.tip.pack(anchor="w",pady=8)
        tk.Checkbutton(f,text="允许手机新建、续聊和收发原件",variable=self.allow,
                       bg="#f2f6f5",command=self.permission).pack(anchor="w")
        self.login=tk.BooleanVar(value=at_login())
        tk.Checkbutton(f,text="登录 Windows 后自动启动随行",variable=self.login,
                       bg="#f2f6f5",command=self.toggle_login).pack(anchor="w")
        tk.Label(f,text="保持此窗口运行即可，Codex 桌面窗口可关闭。",bg="#f2f6f5",
                 fg="#526b6a").pack(anchor="w",pady=4)
        ttk.Button(f,text="打开原件收发目录  ·  Exchange",command=self.open_folder).pack(fill="x")
        self.go = tk.Button(f,text="建立实时连接",command=self.run,fg="white",bg="#006955",activebackground="#0e5146",
                       activeforeground="white",pady=9,relief="flat")
        self.go.pack(fill="x",pady=12)
        self.state=tk.Label(f,text="就绪",bg="white",fg="#103d3c",anchor="w",height=3,
                            width=48,padx=12,justify="left",wraplength=390)
        self.state.pack(fill="x")
        self.mirror=mirror.Mirror(f)
        self.change(initial=True)
        root.protocol("WM_DELETE_WINDOW",self.close)
        if self._autostart and (self.via.get()!="bt" or self.bt.get()):
            self._autostart=False
            self.run()
        self.tick()

    def _load_settings(self):
        try:
            data = json.loads(SETTINGS.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                return data
        except (OSError, ValueError):
            pass
        return {}

    def _save_settings(self):
        try:
            SETTINGS.parent.mkdir(exist_ok=True, parents=True)
            data = {
                "via": self.preferred if self.wired_once else self.via.get(),
                "ip": self.ip.get().strip(),
                "bt": self.bt.get().strip(),
                "allow": bool(self.allow.get()),
            }
            tmp = SETTINGS.with_suffix(".tmp")
            tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
            os.replace(tmp, SETTINGS)
        except OSError:
            pass

    def open_folder(self):
        try:
            os.startfile(exchange.folder())
        except (OSError,ValueError):
            self.state.config(text="无法打开收发目录")

    def toggle_login(self):
        try:
            with winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER,RUN,0,winreg.KEY_READ|winreg.KEY_SET_VALUE) as key:
                try:
                    if winreg.QueryValueEx(key,ENTRY)[0]!=login_command():
                        raise OSError("启动项已被占用")
                except FileNotFoundError:
                    pass
                if self.login.get():
                    winreg.SetValueEx(key,ENTRY,0,winreg.REG_SZ,login_command())
                elif at_login():
                    winreg.DeleteValue(key,ENTRY)
        except OSError:
            self.state.config(text="启动项修改失败，请检查权限或已有设置")
        self.login.set(at_login())

    def permission(self, save=True):
        if self.allow.get(): self.enabled.set()
        else: self.enabled.clear()
        if save:
            self._save_settings()

    def close(self):
        self._save_settings()
        self.stop.set()
        self.root.destroy()

    def disconnect(self):
        self.generation+=1
        self.stop.set()
        self.busy=False
        self.go.config(text="建立实时连接",state="normal")
        self.state.config(text="连接已暂停")
        self.update_pair()

    def update_pair(self):
        paired=sync.SECRET.exists()
        self.pairbtn.configure(state="disabled" if paired else "normal",
                               text="已完成 USB 配对" if paired else "首次 USB 配对")

    def change(self,initial=False):
        if not initial:
            self.wired_once=False
        self.disconnect()
        self._save_settings()
        for w in self.params.winfo_children():
            w.destroy()
        mode=self.via.get()
        if mode=="auto":
            self.tip.config(text="先用 USB，断开时尝试手机提供的 Wi-Fi 地址和已选蓝牙。\n已连通时保持当前连接。")
        elif mode=="usb":
            self.tip.config(text="数据线连接手机，解锁并打开「随行 · Codex」。\n建立实时连接后，手机可以发起对话。")
        elif mode=="bt":
            combo = ttk.Combobox(self.params,textvariable=self.bt,values=list(self.devices),width=33)
            combo.pack(side="left",fill="x",expand=True)
            refresh_btn = ttk.Button(self.params,text="刷新",command=self.change)
            refresh_btn.pack(side="right")
            self.tip.config(text="请先在两端系统设置中配对，再打开随行。\n选择手机或填写蓝牙地址，如 AA:BB:CC:DD:EE:FF。")
            def load_bt():
                try:
                    devs = sync.paired_devices()
                except OSError:
                    devs = {}
                def apply():
                    if not combo.winfo_exists():
                        return
                    self.devices = devs
                    values = list(devs)
                    combo.configure(values=values)
                    if self.bt.get() not in values and not self.bt.get().strip():
                        self.bt.set(values[0] if len(values)==1 else "")
                    if self._autostart and not self.busy and self.bt.get():
                        self._autostart=False
                        self.run()
                self.root.after(0, apply)
            threading.Thread(target=load_bt, daemon=True).start()
        else:
            ttk.Entry(self.params,textvariable=self.ip,width=27).pack(side="left",fill="x",expand=True)
            self.ip_btn = ttk.Button(self.params,text="从 USB 获取",command=self.get_ip)
            self.ip_btn.pack(side="right")
            self.tip.config(text="填写随行「连接」页中的手机 IPv4 地址。\n电脑和手机需要能在同一个局域网中互相访问。")

    def get_ip(self):
        if hasattr(self, "ip_btn") and self.ip_btn.winfo_exists():
            self.ip_btn.config(state="disabled")
        self.state.config(text="正在通过 USB 读取手机 IPv4 地址…", fg="#103d3c")
        def fetch():
            try:
                data=sync.adb("shell","ip -o -4 addr show | grep -E 'wlan|ap0'")
                m=re.search(r"inet ([0-9.]+)/",data)
                if not m:
                    raise ValueError("未找到无线网卡地址")
                ip_val = m[1]
                err = None
            except Exception as e:
                ip_val = None
                err = str(e) or "无法读取地址，请在手机上查看并手动填写。"
            def apply():
                if hasattr(self, "ip_btn") and self.ip_btn.winfo_exists():
                    self.ip_btn.config(state="normal")
                if ip_val:
                    self.ip.set(ip_val)
                    self._save_settings()
                    self.state.config(text=f"已获取手机地址：{ip_val}", fg="#006955")
                else:
                    self.state.config(text=err, fg="#a14023")
            self.root.after(0, apply)
        threading.Thread(target=fetch, daemon=True).start()

    def run(self, pair=False):
        if self.busy:
            self.disconnect()
            return
        self._save_settings()
        self.generation+=1
        ticket=self.generation
        self.stop=stop=threading.Event()
        self.busy=True
        mode=self.via.get()
        target=self.ip.get() if mode=="wifi" else self.devices.get(self.bt.get(),sync.bluetooth_address(self.bt.get()))
        if mode=="auto":
            target={"wifi":self.ip.get().strip(),"bt":target}
        self.go.config(state="disabled" if pair else "normal",text="断开实时连接")
        self.pairbtn.config(state="disabled")
        self.state.config(text="配对中…" if pair else "正在连接手机并检查更新…")
        def task():
            try:
                if pair:
                    sync.pair()
                    result="配对成功，保持随行打开，点击「建立实时连接」。"
                else:
                    live.monitor(mode,target,stop,self.enabled.is_set,
                                 lambda s:self.jobs.put((ticket,True,s if mode=="auto" else mode.upper()+" · "+s,False)))
                    return
                self.jobs.put((ticket,True,result,True))
            except InvalidTag:
                self.jobs.put((ticket,False,"密钥不匹配，请检查手机配对。",True))
            except Exception as e:
                self.jobs.put((ticket,False,str(e)[:125],True))
        threading.Thread(target=task,daemon=True).start()

    def tick(self):
        while not self.jobs.empty():
            ticket,ok,result,done=self.jobs.get()
            if ticket!=self.generation:continue
            if done:self.disconnect()
            self.state.config(text=time.strftime("%H:%M:%S")+"   "+result,fg="#006955" if ok else "#a14023")
        self.root.after(120,self.tick)

if __name__=="__main__":
    kernel=ctypes.WinDLL("kernel32",use_last_error=True)
    kernel.CreateMutexW.restype=wintypes.HANDLE
    instance=kernel.CreateMutexW(None,False,r"Local\SuixingCodexMobile")
    if instance and ctypes.get_last_error()==183:
        user=ctypes.windll.user32
        user.FindWindowW.restype=wintypes.HWND
        hwnd=user.FindWindowW(None,TITLE)
        if hwnd:
            user.ShowWindow(wintypes.HWND(hwnd),9)
            user.SetForegroundWindow(wintypes.HWND(hwnd))
        sys.exit(0)
    root=tk.Tk()
    Desktop(root)
    root.mainloop()
