"""Desktop companion view. Only public chat messages and per-thread controls."""
from contextlib import closing
import time
import json
import sqlite3
import tkinter as tk
import pywintypes
from tkinter import ttk
from tkinter.scrolledtext import ScrolledText
from pathlib import Path
import sys

_ROOT = str(Path(__file__).resolve().parents[2])
if _ROOT not in sys.path:
    sys.path.insert(0, _ROOT)

from pc.bridge import handoff, jobs, sync


def title(tid):
    if tid.startswith("00000000-0000-0000-"):
        return "新对话"
    with closing(sqlite3.connect((sync.CODEX/"state_5.sqlite").as_uri()+"?mode=ro",
                                 uri=True,timeout=.2)) as db:
        row=db.execute("""SELECT substr(coalesce(nullif(name,''),title,''),1,35)
                       FROM threads WHERE id=? AND archived=0""",(tid,)).fetchone()
    return sync.compact(row[0],35) if row and row[0] else "随行对话"


def transcript(tid):
    with closing(sqlite3.connect((sync.CODEX/"thread_history_1.sqlite").as_uri()+"?mode=ro",
                                 uri=True,timeout=.2)) as db:
        rows=db.execute("""SELECT item_json FROM thread_items WHERE thread_id=?
                        AND item_type IN ('userMessage','agentMessage')
                        ORDER BY rollout_ordinal DESC LIMIT 40""",(tid,)).fetchall()
    messages=[]
    for raw, in reversed(rows):
        item=json.loads(raw)
        msg=sync.message(item,0)
        if msg:
            messages.append(("你" if msg["role"]=="u" else "Codex",msg["text"][-12000:]))
    return messages


def receipt(mid):
    if not jobs.valid(mid):
        return {}
    try:
        return jobs.load(jobs.QUEUE/(mid+".job"))
    except (OSError,ValueError,pywintypes.error):
        return dict(state="unknown",info="暂时无法读取状态，请核对原会话")


class Mirror:
    def __init__(self, parent):
        self.rows={}
        self.titles={}
        self.drafts={}
        self.selected=""
        self.selected_mid=None
        self.displayed=None
        self.window=None
        self.parent=parent
        self.last_sent={}
        self.refreshes=0
        self.bar=tk.Frame(parent,bg="#d8f4e9",padx=10,pady=8)
        self.badge=tk.Label(self.bar,bg="#d8f4e9",fg="#103d3c",anchor="w",justify="left")
        self.badge.pack(side="left",fill="x",expand=True)
        ttk.Button(self.bar,text="查看",width=6,command=self.open).pack(side="right")
        self.take_btn=ttk.Button(self.bar,text="接管",width=6,command=self.quick_take)
        self.refresh()

    def quick_take(self):
        tid=self.featured
        self.take(tid)
        self.open(tid)

    def take(self,tid):
        row=self.rows.get(tid)
        if row:
            handoff.take(jobs.QUEUE,tid,row["mid"])
        self.update()

    def open(self,tid=None):
        if self.window is None:
            win=self.window=tk.Toplevel(self.parent)
            win.title("随行 7.0   /   共享对话")
            win.geometry("580x590")
            win.minsize(440,360)
            win.configure(bg="#f2f6f5",padx=16,pady=14)
            win.protocol("WM_DELETE_WINDOW",self.close)
            self.combo=ttk.Combobox(win,state="readonly")
            self.combo.pack(fill="x")
            self.combo.bind("<<ComboboxSelected>>",lambda e:self.select(self.ids[self.combo.current()]))
            bar=tk.Frame(win,bg="#f2f6f5")
            bar.pack(fill="x",pady=8)
            self.status=tk.Label(bar,bg="#f2f6f5",fg="#006955",anchor="w")
            self.status.pack(side="left",fill="x",expand=True)
            self.reclaim=ttk.Button(bar,text="接管",command=lambda:self.take(self.selected))
            self.view=ScrolledText(win,wrap="word",relief="flat",padx=14,pady=12,
                                   state="disabled",height=6,fg="#152f31",spacing2=3)
            self.view.tag_config("name",foreground="#006955",font=("Microsoft YaHei UI",10,"bold"))
            bottom=tk.Frame(win,bg="#f2f6f5")
            bottom.pack(side="bottom",fill="x",pady=(10,0))
            self.info=tk.Label(bottom,bg="#f2f6f5",fg="#526b6a",anchor="w",wraplength=395)
            self.info.pack(fill="x",pady=(0,6))
            self.send=ttk.Button(bottom,text="发送",command=self.submit)
            self.send.pack(side="right",padx=(10,0))
            self.entry=tk.Text(bottom,wrap="word",height=3,padx=10,pady=7,relief="flat")
            self.entry.pack(fill="x",expand=True)
            self.entry.bind("<Control-Return>",lambda e:self.submit() if not self.rows.get(self.selected,{}).get("local") else "break")
            self.view.pack(fill="both",expand=True)
        self.select(tid or self.featured)
        self.window.lift()

    def save(self):
        if self.selected:
            self.drafts[self.selected]=self.entry.get("1.0","end-1c")

    def close(self):
        self.save()
        self.selected=""
        self.window.destroy()
        self.window=None

    def select(self,tid):
        self.save()
        self.selected=tid
        self.displayed=None
        self.entry.configure(state="normal")
        self.entry.delete("1.0","end")
        self.entry.insert("1.0",self.drafts.get(tid,""))
        self.info.config(text="")
        self.update()

    def submit(self):
        tid=self.selected
        text=self.entry.get("1.0","end-1c").strip()
        row=self.rows.get(tid,{})
        if not tid or row.get("owner")=="phone":
            return "break"
        if row.get("local"):
            if self.send["text"]=="撤回":
                jobs.cancel_wait(row["local"])
            return "break"
        if text:
            try:
                mid=jobs.desktop_send(tid,text)
            except (ValueError,RuntimeError,OSError,sqlite3.Error) as exc:
                self.info.config(text=str(exc)[:80])
                return "break"
            self.last_sent[tid]=(mid,text)
            self.entry.delete("1.0","end")
            self.info.config(text="")
            self.update()
        return "break"

    def refresh(self):
        try:
            self.update()
        except (OSError,ValueError,sqlite3.Error):
            self.badge.config(text="正在重新读取会话…")
        finally:
            self.parent.after(700,self.refresh)

    def update(self):
        self.rows=handoff.snapshot(jobs.QUEUE)
        self.ids=list(self.rows)
        if not self.ids:
            self.bar.pack_forget()
            if self.window:
                self.close()
            return
        for tid in self.ids:
            if tid not in self.titles or (self.titles[tid]=="随行对话" and self.refreshes%10==0):
                self.titles[tid]=title(tid)
        self.refreshes+=1
        self.featured=next((t for t in self.ids if self.rows[t]["owner"]=="phone"),self.ids[0])
        phone=self.rows[self.featured]["owner"]=="phone"
        self.bar.pack(fill="x",pady=(8,0))
        self.badge.config(text=("手机主控 · 随行只读" if phone else "电脑可发送 · 最近对话")
                          +"\n"+self.titles[self.featured][:17])
        if phone:
            self.take_btn.pack(side="right",padx=5)
        else:
            self.take_btn.pack_forget()
        if not self.window:
            return
        if self.selected not in self.rows:
            # A new phone chat changes from a provisional id to its Codex id.
            replacement=next((t for t in self.ids if self.rows[t]["mid"]==self.selected_mid),self.featured)
            self.select(replacement)
            return
        tid=self.selected
        row=self.rows[tid]
        self.selected_mid=row["mid"]
        phone=row["owner"]=="phone"
        values=[("手机  " if self.rows[t]["owner"]=="phone" else "电脑  ")+self.titles[t]+"  ·  "+t[-5:]
                for t in self.ids]
        if tuple(values)!=tuple(self.combo["values"]):
            self.combo.configure(values=values)
        if self.combo.current()!=self.ids.index(tid):
            self.combo.current(self.ids.index(tid))
        if phone:
            self.reclaim.pack(side="right")
        else:
            self.reclaim.pack_forget()
        status="手机主控 · 当前只读" if phone else "电脑主控"
        if row["running"]:
            status+="   /   任务继续执行"
        elif phone:
            left=max(0,int(row["updated"]+handoff.IDLE-time.time()))
            status+=f"   /   {left//60}:{left%60:02d} 后自动归还"
        self.status.config(text=status)
        self.entry.configure(state="disabled" if phone else "normal",bg="#e5ecea" if phone else "white")
        local=row["local"]
        queued=local and receipt(local).get("state")=="queued"
        disabled=phone or (local and not queued) or tid.startswith("00000000-0000-0000-")
        self.send.configure(state="disabled" if disabled else "normal",
                            text="撤回" if queued else "处理中" if local else "排队发送" if row["running"] else "发送")
        messages=transcript(tid)
        if tid in self.last_sent:
            mid,text=self.last_sent[tid]
            result=receipt(mid)
            if result["state"]=="error":
                if not self.entry.get("1.0","end-1c"):
                    self.entry.configure(state="normal")
                    self.entry.insert("1.0",text)
                    self.entry.configure(state="disabled" if phone else "normal")
                self.info.config(text=result["info"])
                self.last_sent.pop(tid)
            elif result["state"]=="done":
                self.info.config(text=result["info"])
                self.last_sent.pop(tid)
            else:
                self.info.config(text=result["info"])
        elif not self.info["text"]:
            self.info.config(text="接管不改变权限。随行独立回复时，电脑文件仅可读取。")
        if row["running"]:
            record=receipt(row["running"])
            stream=record.get("stream")
            if stream and (not messages or messages[-1]!=("Codex",stream)):
                messages.append(("正在回复",stream[-16000:]))
        if messages!=self.displayed:
            bottom=self.displayed is None or self.view.yview()[1]>.98
            pos=self.view.yview()[0]
            self.view.configure(state="normal")
            self.view.delete("1.0","end")
            for name,text in messages:
                self.view.insert("end",name+"\n","name")
                self.view.insert("end",text+"\n\n")
            self.view.configure(state="disabled")
            self.view.yview_moveto(1 if bottom else pos)
            self.displayed=messages
