import json
import os
import queue
import threading
import tkinter as tk
from pathlib import Path
from tkinter import ttk, filedialog, messagebox

from vocacolle import Downloader, Stopped, download, history_tail


class Window:
    def __init__(self, root):
        self.root = root
        root.title("ボカコレ保存  ·  XZ Music")
        root.geometry("840x650")
        root.minsize(690, 550)
        root.option_add("*Font", "{Yu Gothic UI} 10")
        root.protocol("WM_DELETE_WINDOW", self.close)
        self.events = queue.Queue()
        self.stop = threading.Event()
        self.busy = self.closing = False
        self.plan = None
        self.path = tk.StringVar(value=str(Path.home() / "Music"))
        self.status = tk.StringVar(value="公開マイリストのURL、または動画URLを1行ずつ貼り付けてください。")
        box = ttk.Frame(root, padding=18)
        box.pack(fill="both", expand=True)
        box.columnconfigure(0, weight=1)
        box.rowconfigure(6, weight=1)
        ttk.Label(box, text="ボカコレから保存", font=("Yu Gothic UI", 17, "bold")).grid(row=0, sticky="w")
        ttk.Label(box, text="ニコニコ動画  /  マイリスト・動画URL").grid(row=1, sticky="w", pady=(10, 3))
        self.urls = tk.Text(box, height=3, width=20, undo=True, wrap="none", relief="solid", bd=1)
        self.urls.grid(row=2, sticky="ew")
        self.urls.bind("<<Modified>>", self.invalidate)
        line = ttk.Frame(box)
        line.grid(row=3, sticky="ew", pady=9)
        ttk.Label(line, text="リスト名（任意）").pack(side="left")
        self.name = tk.StringVar()
        self.name.trace_add("write", self.invalidate)
        self.field = ttk.Entry(line, textvariable=self.name)
        self.field.pack(side="left", expand=True, fill="x", padx=8)
        self.preview = ttk.Button(line, text="一覧を取得", command=lambda: self.start(False))
        self.preview.pack(side="left")
        dest = ttk.Frame(box)
        dest.grid(row=4, sticky="ew")
        self.choose = ttk.Button(dest, text="保存先を選択", command=self.pick)
        self.choose.pack(side="left")
        ttk.Button(dest, text="開く", command=self.open).pack(side="right")
        ttk.Entry(dest, textvariable=self.path, state="readonly").pack(side="left", padx=8, fill="x", expand=True)
        ttk.Label(box, text="選択したフォルダー内の XZVocacolle に音源と履歴を保存します。").grid(row=5, sticky="w", pady=(3, 10))
        self.tabs = ttk.Notebook(box)
        self.tabs.grid(row=6, sticky="nsew")
        self.rows = self.table("曲一覧", [("順番", 55), ("曲名", 320), ("投稿者", 150), ("状態", 100)])
        self.history = self.table("保存履歴（最新500件）",
                                  [("日時", 140), ("リスト", 130), ("曲名", 240), ("状態・エラー", 155)])
        self.history.bind("<Double-1>", self.details)
        self.bar = ttk.Progressbar(box)
        self.bar.grid(row=7, sticky="ew", pady=(14, 5))
        ttk.Label(box, textvariable=self.status, wraplength=640).grid(row=8, sticky="w")
        actions = ttk.Frame(box)
        actions.grid(row=9, sticky="ew", pady=(10, 0))
        ttk.Label(actions, text="M4A  •  取得が許可された音源のみ保存してください").pack(side="left")
        self.save = ttk.Button(actions, text="保存して記録", command=lambda: self.start(True), state="disabled")
        self.save.pack(side="right")
        self.cancel = ttk.Button(actions, text="中断", command=self.stop.set, state="disabled")
        self.cancel.pack(side="right", padx=8)
        self.reload()
        root.after(90, self.poll)

    @property
    def folder(self):
        return Path(self.path.get()) / "XZVocacolle"

    def table(self, name, columns):
        frame = ttk.Frame(self.tabs)
        self.tabs.add(frame, text=name)
        tree = ttk.Treeview(frame, columns=[c for c, _ in columns], show="headings", height=6)
        for c, width in columns:
            tree.heading(c, text=c)
            tree.column(c, width=width, minwidth=45)
        scroll = ttk.Scrollbar(frame, command=tree.yview)
        tree.configure(yscrollcommand=scroll.set)
        scroll.pack(side="right", fill="y")
        tree.pack(fill="both", expand=True)
        return tree

    def pick(self):
        folder = filedialog.askdirectory(title="Music フォルダーを選択")
        if folder:
            path = Path(folder)
            self.path.set(str(path.parent if path.name.lower() == "xzvocacolle" else path))
            self.reload()

    def open(self):
        if self.folder.is_dir():
            os.startfile(self.folder)
        else:
            self.status.set("保存を開始するとフォルダーが作成されます。")

    def reload(self):
        self.history.delete(*self.history.get_children())
        self.records = {}
        try:
            with (self.folder / "history.jsonl").open("rb") as f:
                lines = history_tail(f)
            for line in reversed(lines):
                try:
                    rec = json.loads(line)
                    row = self.history.insert("", "end", values=(rec["time"][:19].replace("T", " "),
                        rec["playlist"], rec["title"], rec["status"] + " " + rec["error"]))
                    self.records[row] = rec
                except (ValueError, KeyError, TypeError):
                    continue
        except FileNotFoundError:
            pass
        except (OSError, UnicodeError) as exc:
            self.status.set(str(exc))

    def details(self, event):
        rec = self.records.get(self.history.identify_row(event.y))
        if rec:
            messagebox.showinfo(rec["status"], "\n".join((rec["playlist"], rec["title"], rec["url"], rec["error"])))

    def invalidate(self, *args):
        if args and isinstance(args[0], tk.Event):
            if not self.urls.edit_modified():
                return
            self.urls.edit_modified(False)
        self.plan = None
        self.rows.delete(*self.rows.get_children())
        self.save.configure(state="disabled")
        self.bar.configure(value=0)

    def controls(self, busy):
        self.busy = busy
        for w in (self.choose, self.preview, self.urls, self.field):
            w.configure(state="disabled" if busy else "normal")
        self.cancel.configure(state="normal" if busy else "disabled")
        self.save.configure(state="normal" if self.plan and not busy else "disabled")

    def start(self, saving):
        text, name = self.urls.get("1.0", "end").strip(), self.name.get().strip()
        folder, plan = self.folder, self.plan
        self.tabs.select(0)
        if not saving:
            self.invalidate()
        self.controls(True)
        self.stop.clear()
        self.bar.configure(value=0)
        self.status.set("保存を準備中…" if saving else "一覧を取得中…")

        def work():
            try:
                client = Downloader(self.stop)
                if saving:
                    result = download(plan, folder, client, lambda *event: self.events.put(("row", event)))
                else:
                    result = client.inspect(text, name)
                self.events.put(("done", result))
            except Stopped:
                self.events.put(("done", "中断しました。保存済みの曲は次回再利用します。"))
            except Exception as exc:
                self.events.put(("error", str(exc)))
        threading.Thread(target=work, daemon=True).start()

    def poll(self):
        while not self.events.empty():
            kind, data = self.events.get()
            if kind == "row":
                i, status, text = data
                self.rows.set(str(i), "状態", status)
                self.rows.see(str(i))
                if status in ("保存完了", "保存済み"):
                    self.rows.set(str(i), "曲名", text)
                self.bar.configure(value=i-1 if status in ("確認中", "取得中", "中断") else i)
                self.status.set(f"{i}/{len(self.plan['entries'])}  {status}  {text[:80]}")
                continue
            if isinstance(data, dict):
                self.plan = data
                for i, e in enumerate(data["entries"], 1):
                    self.rows.insert("", "end", iid=str(i), values=(i, e.get("title") or e["id"], e.get("uploader") or "", "待機"))
                count = len(data["entries"])
                self.bar.configure(maximum=count)
                self.status.set(f"{data['name']}  ·  {count} 曲")
            else:
                self.status.set(data[:160])
                if kind == "error" and not self.closing:
                    messagebox.showerror("処理できませんでした", data)
            self.controls(False)
            self.reload()
            if self.closing:
                self.root.destroy()
                return
        self.root.after(90, self.poll)

    def close(self):
        if self.busy:
            self.closing = True
            self.stop.set()
        else:
            self.root.destroy()


def main():
    root = tk.Tk()
    Window(root)
    root.mainloop()


if __name__ == "__main__":
    main()
