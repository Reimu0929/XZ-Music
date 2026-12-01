"""Windows user interface for the iTunes exporter."""
import ctypes
import plistlib
import queue
import shutil
import threading
import tkinter as tk
from pathlib import Path
from tkinter import filedialog, messagebox, ttk

from export_itunes import available_playlists, prepare_selection, write_export


def suggested_folder():
    kernel = ctypes.windll.kernel32
    drives = kernel.GetLogicalDrives()
    cards = []
    for index in range(26):
        if drives & (1 << index):
            root = Path(chr(65 + index) + ":/")
            if kernel.GetDriveTypeW(str(root)) == 2 and root.is_dir():
                cards.append(root)
    return cards[0] / "Music" if len(cards) == 1 else Path.home() / "Music"


class ExportWindow:
    def __init__(self, root):
        self.root = root
        root.title("XZ Music  ·  iTunesから書き出す")
        root.minsize(580, 450)
        pane = ttk.Frame(root, padding=18)
        pane.pack(fill="both", expand=True)
        pane.columnconfigure(0, weight=1)
        pane.rowconfigure(4, weight=1)
        self.xml = Path.home() / "Music/iTunes/iTunes Music Library.xml"
        self.folder = suggested_folder()
        self.events = queue.Queue()
        self.busy = False
        self.library = None
        self.plan = None
        self.xml_text = tk.StringVar()
        self.destination = tk.StringVar()
        self.status = tk.StringVar()
        self.everything = tk.BooleanVar(value=True)
        ttk.Label(pane, text="iTunesライブラリ XML").grid(row=0, column=0, sticky="w")
        ttk.Label(pane, textvariable=self.xml_text, wraplength=440).grid(row=1, column=0, sticky="w")
        self.xml_button = ttk.Button(pane, text="XMLを選ぶ…", command=self.choose_xml)
        self.xml_button.grid(row=1, column=1, padx=(12, 0))
        self.all_button = ttk.Checkbutton(pane, text="ライブラリの全曲を書き出す",
                                         variable=self.everything, command=self.preview)
        self.all_button.grid(row=2, column=0, sticky="w", pady=(16, 4))
        self.verify = tk.BooleanVar(value=True)
        self.verify_button = ttk.Checkbutton(pane, text="転送先の音源を照合", variable=self.verify)
        self.verify_button.grid(row=2, column=1, sticky="w", pady=(16, 4))
        ttk.Label(pane, text="プレイリスト（クリックで複数選択）").grid(row=3, column=0, sticky="w")
        frame = ttk.Frame(pane)
        frame.grid(row=4, column=0, columnspan=2, sticky="nsew", pady=4)
        self.lists = tk.Listbox(frame, selectmode="multiple", exportselection=False, height=9)
        scroll = ttk.Scrollbar(frame, orient="vertical", command=self.lists.yview)
        self.lists.configure(yscrollcommand=scroll.set)
        scroll.pack(side="right", fill="y")
        self.lists.pack(fill="both", expand=True)
        self.lists.bind("<<ListboxSelect>>", lambda _: self.preview())
        ttk.Label(pane, text="書き出し先").grid(row=5, column=0, sticky="w", pady=(10, 0))
        ttk.Label(pane, textvariable=self.destination, wraplength=440).grid(row=6, column=0, sticky="w")
        self.folder_button = ttk.Button(pane, text="保存先を選ぶ…", command=self.choose_folder)
        self.folder_button.grid(row=6, column=1)
        ttk.Label(pane, textvariable=self.status, wraplength=540).grid(row=7, column=0, columnspan=2, sticky="w", pady=8)
        self.bar = ttk.Progressbar(pane, maximum=100)
        self.bar.grid(row=8, column=0, sticky="ew", padx=(0, 12))
        self.start = ttk.Button(pane, text="書き出す", command=self.save)
        self.start.grid(row=8, column=1, sticky="ew")
        root.protocol("WM_DELETE_WINDOW", self.close)
        root.after(60, self.poll)
        self.reload()

    def close(self):
        if self.busy and self.writing:
            messagebox.showinfo("書き出し中", "書き出しが完了してから閉じてください。")
        else:
            self.root.destroy()

    def controls(self):
        for widget in (self.xml_button, self.folder_button, self.all_button, self.verify_button):
            widget.configure(state="disabled" if self.busy else "normal")
        self.lists.configure(state="disabled" if self.busy else "normal")
        self.start.configure(state="normal" if self.plan and self.plan[0] and not self.busy else "disabled")

    def task(self, work, finished, writing=False):
        self.busy = True
        self.writing = writing
        self.controls()
        def run():
            try:
                self.events.put(("done", finished, work()))
            except Exception as exc:
                self.events.put(("error", str(exc)))
        threading.Thread(target=run, daemon=True).start()

    def poll(self):
        while not self.events.empty():
            event = self.events.get()
            if event[0] == "progress":
                self.bar["value"] = 100 * event[1] / event[2]
                self.status.set(f"確認 {event[1]} / {event[2]} 曲　コピー {event[3]} 曲　スキップ {event[1]-event[3]} 曲")
            else:
                self.busy = False
                if event[0] == "error":
                    self.status.set("読み書きできませんでした。 " + event[1])
                else:
                    event[1](event[2])
                self.controls()
        self.root.after(60, self.poll)

    def choose_xml(self):
        value = filedialog.askopenfilename(filetypes=[("iTunes XML", "*.xml")])
        if value:
            self.xml = Path(value)
            self.reload()

    def reload(self):
        self.plan = self.library = None
        self.xml_text.set(str(self.xml))
        self.destination.set(str(self.folder / "XZMusic"))
        self.lists.configure(state="normal")
        self.lists.delete(0, "end")
        self.status.set("ライブラリを読み込んでいます…")
        def load():
            with self.xml.open("rb") as stream:
                return plistlib.load(stream)
        def loaded(lib):
            self.library = lib
            self.lists.configure(state="normal")
            self.playlists = available_playlists(lib)
            for index, playlist in enumerate(self.playlists):
                standard = bool(playlist.get("Distinguished Kind"))
                name = playlist.get("Name", "")
                self.lists.insert("end", name + ("（iTunes標準）" if standard else ""))
                if not standard:
                    self.lists.selection_set(index)
            self.preview()
        self.task(load, loaded)

    def choose_folder(self):
        value = filedialog.askdirectory(title="保存先を選択（SDカードならドライブまたはMusicフォルダー）")
        if value:
            folder = Path(value)
            if folder == Path(folder.anchor):
                folder = folder / "Music"
            if folder.name.lower() == "xzmusic":
                folder = folder.parent
            self.folder = folder
            self.destination.set(str(folder / "XZMusic"))
            self.preview()

    def preview(self):
        if self.busy:
            return
        self.plan = None
        self.bar["value"] = 0
        self.controls()
        if self.library is None:
            return
        selected = [self.playlists[i] for i in self.lists.curselection()]
        all_tracks = self.everything.get()
        if not all_tracks and not selected:
            self.status.set("書き出すプレイリストを選んでください。")
            return
        self.status.set("音源と保存先の空き容量を確認しています…")
        def inspect():
            plan = prepare_selection(self.library, selected, all_tracks)
            size = sum(source.stat().st_size for source in plan[1].values())
            existing = next(p for p in (self.folder, *self.folder.parents) if p.is_dir())
            return plan, size, shutil.disk_usage(existing).free
        def ready(result):
            self.plan, size, free = result
            tracks, _, lists, skipped = self.plan
            self.status.set(f"{len(tracks)} 曲 · {len(lists)} リスト · 対象外 {skipped} 件\n"
                            f"音源の合計 {size / 2**30:.2f} GiB　／　保存先の空き {free / 2**30:.2f} GiB")
        self.task(inspect, ready)

    def save(self):
        if self.busy or not self.plan:
            return
        self.status.set("書き出しています…")
        self.bar["value"] = 0
        verify = self.verify.get()
        def copy():
            return write_export(self.plan, self.folder, lambda i, n, c: self.events.put(("progress", i, n, c)), verify=verify)
        def finished(copied):
            self.status.set(f"完了　コピー {copied} 曲　スキップ {len(self.plan[0])-copied} 曲。Xperiaで「再読込」を押してください。")
        self.task(copy, finished, writing=True)


def main():
    root = tk.Tk()
    ExportWindow(root)
    root.mainloop()
