"""Public Nico playlists and audio for the XZ Music companion."""
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
from datetime import datetime
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
VIDEO = re.compile(r"(?:sm|so|nm)?[0-9]+")
SITE = "https://www.nicovideo.jp"


def parse(text):
    urls = re.findall(r"https?://[^\s　]+", text)
    items = []
    for url in urls:
        u = urlsplit(url)
        if u.hostname not in ("www.nicovideo.jp", "nicovideo.jp", "sp.nicovideo.jp", "nico.ms"):
            raise ValueError("ニコニコの公開マイリストか動画のURLを指定してください。")
        path = u.path.rstrip("/")
        if path == "/mylist" and u.fragment.startswith("/"):
            path += u.fragment
        match = re.fullmatch(r"/(?:user/[0-9]+/|my/)?mylist/([0-9]+)", path)
        if match and len(urls) == 1:
            return SITE + "/mylist/" + match[1], []
        vid = path.split("/")[-1]
        if not VIDEO.fullmatch(vid) or not (path == "/watch/" + vid or
                                            (u.hostname == "nico.ms" and path == "/" + vid)):
            raise ValueError("公開マイリスト1件、または動画URLを1行ずつ入力してください。")
        items.append({"id": vid})
    if not items:
        raise ValueError("URLを入力してください。")
    return "", items


def binaries():
    folder = ROOT / "yt-dlp"
    settings = ROOT / "yt-dlp.EX" / "appsettings.json"
    choices = [folder]
    if settings.is_file():
        try:
            path = json.loads(settings.read_text(encoding="utf-8-sig"))["ytDlp"]["binaryDir"]
            if Path(path).is_absolute():
                choices.append(Path(path))
        except (OSError, ValueError, KeyError, TypeError):
            pass
    found = shutil.which("yt-dlp.exe")
    if found:
        choices.append(Path(found).parent)
    for path in choices:
        if all((path / exe).is_file() for exe in ("yt-dlp.exe", "ffmpeg.exe", "ffprobe.exe")):
            return path
    raise ValueError("yt-dlp フォルダーに yt-dlp.exe、ffmpeg.exe、ffprobe.exe を配置してください。")


class Stopped(Exception):
    pass


class Downloader:
    def __init__(self, stop):
        self.stop = stop
        self.bin = binaries()

    def run(self, *args):
        if self.stop.is_set():
            raise Stopped()
        command = [str(self.bin / "yt-dlp.exe"), "--ignore-config", "--no-cache-dir",
                   "--encoding", "utf-8", "--ffmpeg-location", str(self.bin),
                   "--socket-timeout", "20", "--retries", "2", "--abort-on-error",
                   "--no-progress", *args]
        with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              stdin=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW) as p:
            while True:
                try:
                    out, err = p.communicate(timeout=.35)
                    break
                except subprocess.TimeoutExpired:
                    if self.stop.is_set():
                        subprocess.run([str(Path(os.environ["SystemRoot"]) / "System32/taskkill.exe"),
                                        "/PID", str(p.pid), "/T", "/F"], capture_output=True,
                                       creationflags=subprocess.CREATE_NO_WINDOW)
                        if p.poll() is None:
                            p.kill()
                        p.communicate()
                        raise Stopped()
        if p.returncode:
            message = err.decode("utf-8", "replace").strip().splitlines()
            raise ValueError(message[-1][:350] if message else "yt-dlp の取得に失敗しました。")
        return json.loads(out.decode("utf-8").strip())

    def inspect(self, text, name):
        url, entries = parse(text)
        if url:
            info = self.run("--flat-playlist", "--dump-single-json", "--", url)
            entries = info.get("entries") or []
            name = name or info.get("title") or url.split("/")[-1]
        if not entries or not all(e and VIDEO.fullmatch(str(e.get("id", ""))) for e in entries):
            raise ValueError("取得できる曲がありません。公開設定とURLを確認してください。")
        return dict(url=url, name=name or "ボカコレ", entries=entries)

    def fetch(self, vid, temp):
        # Keep yt-dlp's template interpolation away from the chosen folder name.
        meta = self.run("--no-playlist", "-f", "ba[ext=m4a]/ba/b", "-x", "--audio-format", "m4a",
                        "--embed-metadata", "--embed-thumbnail", "--no-simulate",
                        "--print", "after_move:%(.{title,uploader,artist})j",
                        "-P", str(temp), "-o", "track.%(ext)s", "--", SITE + "/watch/" + vid)
        return temp / "track.m4a", meta


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for data in iter(lambda: f.read(1024 * 1024), b""):
            h.update(data)
    return h.hexdigest()


def history_tail(stream, limit=500):
    """Read only the final records of an append-only binary JSONL stream."""
    if limit <= 0:
        return []
    end = stream.seek(0, os.SEEK_END)
    blocks = []
    lines = 0
    # One extra newline ensures the first selected record is complete.
    while end and lines <= limit:
        size = min(end, 64 * 1024)
        end -= size
        stream.seek(end)
        block = stream.read(size)
        blocks.append(block)
        lines += block.count(b"\n")
    return b"".join(reversed(blocks)).splitlines()[-limit:]


def save_json(path, data):
    with tempfile.TemporaryDirectory(dir=path.parent) as staging:
        tmp = Path(staging) / "index"
        tmp.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
        os.replace(tmp, path)


def download(plan, folder, client, report):
    import msvcrt
    folder.mkdir(parents=True, exist_ok=True)
    # Windows releases the byte-range lock even if the process exits unexpectedly.
    with (folder / ".save.lock").open("a+b") as lock:
        lock.seek(0)
        try:
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError as exc:
            raise ValueError("この保存先は別のウィンドウで使用中です。") from exc
        return _download(plan, folder, client, report)


def _download(plan, folder, client, report):
    audio = folder / "Audio"
    audio.mkdir(parents=True, exist_ok=True)
    index = folder / "library.json"
    lib = json.loads(index.read_text(encoding="utf-8")) if index.exists() else {
        "source": "XZVocacolle", "tracks": [], "playlists": []}
    if lib.get("source") != "XZVocacolle":
        raise ValueError("他のライブラリが存在するため保存を中止しました。")
    tracks = {t["id"]: t for t in lib["tracks"]}
    lists = lib["playlists"]
    key = plan["url"] or "manual:" + plan["name"]
    ids, done = [], set()
    failures = 0
    with (folder / "history.jsonl").open("a", encoding="utf-8") as log:
        for i, entry in enumerate(plan["entries"], 1):
            if client.stop.is_set():
                raise Stopped()
            vid = entry["id"]
            pid = hashlib.sha256(("nico:" + vid).encode()).hexdigest()[:16].upper()
            dest = audio / (pid + ".m4a")
            title = entry.get("title") or vid
            status, error = "保存済み", ""
            report(i, "確認中", title)
            try:
                old = tracks.get(pid)
                if old and old["video"] != vid:
                    raise ValueError("曲IDが重複しています。")
                if pid not in done and not (old and dest.is_file() and digest(dest) == old["sha256"]):
                    report(i, "取得中", title)
                    with tempfile.TemporaryDirectory(dir=folder) as staging:
                        tmp, meta = client.fetch(vid, Path(staging))
                        if not tmp.stat().st_size:
                            raise ValueError("音源が空です。")
                        if client.stop.is_set():
                            raise Stopped()
                        artist = meta.get("artist") or meta.get("uploader") or entry.get("uploader") or "不明な投稿者"
                        track = dict(id=pid, video=vid, file=dest.name, title=meta.get("title") or title,
                                     artist=artist, album="ボカコレ", albumArtist=artist, sha256=digest(tmp))
                        os.replace(tmp, dest)
                        tracks[pid] = track
                        lib["tracks"] = list(tracks.values())
                        save_json(index, lib)
                    status = "保存完了"
                title = tracks[pid]["title"]
                done.add(pid)
                ids.append(pid)
            except Stopped:
                status = "中断"
                raise
            except (ValueError, FileNotFoundError) as exc:
                status, error = "失敗", str(exc)
                failures += 1
            except Exception as exc:
                status, error = "失敗", str(exc)
                raise
            finally:
                record = dict(time=datetime.now().astimezone().isoformat(timespec="seconds"),
                              playlist=plan["name"], source=plan["url"], position=i,
                              title=title, url=SITE + "/watch/" + vid, status=status, error=error)
                log.write(json.dumps(record, ensure_ascii=False) + "\n")
                log.flush()
                report(i, status, error or title)
    if ids:
        new = dict(key=key, name=plan["name"], tracks=ids)
        for pos, previous in enumerate(lists):
            if previous["key"] == key:
                if failures:
                    return "一部失敗のため以前のリストを維持しました。再実行してください。"
                lists[pos] = new
                break
        else:
            lists.append(new)
        save_json(index, lib)
    return f"保存済みを含む {len(ids)} 曲 ／ 失敗 {failures} 曲"
