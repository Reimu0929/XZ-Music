"""Build an XZMusic transfer folder from a Windows iTunes XML export."""
import argparse
import hashlib
import json
import os
import plistlib
import re
import shutil
import tempfile
import sqlite3
import sys
from contextlib import closing
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import url2pathname

FORMATS = {".mp3", ".m4a", ".aac", ".wav", ".flac", ".ogg", ".3gp", ".mp4"}


def location(track):
    url = urlsplit(track.get("Location", ""))
    if url.scheme != "file" or url.netloc.lower() not in ("", "localhost"):
        return None
    return Path(url2pathname(url.path))


def available_playlists(library):
    return [p for p in library.get("Playlists", []) if not p.get("Folder") and not p.get("Master")]


def prepare(library, names, mappings=()):
    playlists = available_playlists(library)
    if names:
        playlists = [p for p in playlists if p.get("Name") in names]
        missing = set(names) - {p["Name"] for p in playlists}
        if missing:
            raise ValueError("Unknown playlist: " + ", ".join(sorted(missing)))
    return prepare_selection(library, playlists, not names, mappings)


def prepare_selection(library, playlists, all_tracks, mappings=()):
    wanted = {str(i["Track ID"]) for p in playlists for i in p.get("Playlist Items", [])}
    records, sources, ids = [], {}, {}
    skipped = 0
    for key, track in library.get("Tracks", {}).items():
        if not all_tracks and key not in wanted:
            continue
        path = location(track)
        if path and not path.is_file():
            for old, new in mappings:
                if path.is_relative_to(old):
                    candidate = new / path.relative_to(old)
                    if candidate.is_file():
                        path = candidate
                        break
        pid = str(track.get("Persistent ID", "")).upper()
        if (not re.fullmatch("[0-9A-F]{16}", pid) or not path or path.suffix.lower() not in FORMATS
                or track.get("Protected") or track.get("Has Video") or not path.is_file()):
            skipped += 1
            continue
        ids[key] = pid
        if pid in sources:
            continue
        sources[pid] = path
        records.append(dict(id=pid, file=pid + path.suffix.lower(), title=track.get("Name") or path.stem,
                            artist=track.get("Artist") or "不明なアーティスト", album=track.get("Album") or "不明なアルバム",
                            albumArtist=track.get("Album Artist") or track.get("Artist") or "",
                            disc=track.get("Disc Number", 1), number=track.get("Track Number", 0)))
    lists = [dict(name=p.get("Name", ""), tracks=[ids[str(i["Track ID"])] for i in p.get("Playlist Items", [])
             if str(i["Track ID"]) in ids]) for p in playlists]
    return records, sources, lists, skipped


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.digest()


def write_export(plan, output, progress=None, *, verify=True):
    records, sources, lists, _ = plan
    if not records:
        raise ValueError("No accessible audio files. Check the media drive or specify --map OLD NEW.")
    folder = output / "XZMusic"
    media = folder / "Audio"
    media.mkdir(parents=True, exist_ok=True)
    index_path = folder / "library.json"
    copied = 0
    with closing(sqlite3.connect(folder / "transfer.db", timeout=60)) as db, tempfile.TemporaryDirectory(dir=folder) as staging:
        db.execute("""CREATE TABLE IF NOT EXISTS files (
            name TEXT PRIMARY KEY, size INTEGER NOT NULL, mtime_ns INTEGER NOT NULL, sha256 BLOB NOT NULL
        )""")
        for number, entry in enumerate(records, 1):
            source = sources[entry["id"]]
            name = entry["file"]
            dest = media / name
            digest = sha256_file(source)
            entry["sha256"] = digest.hex()
            try:
                saved = dest.stat()
            except FileNotFoundError:
                saved = None
            cached = db.execute("SELECT size, mtime_ns, sha256 FROM files WHERE name=?", (name,)).fetchone()
            dest_digest = None
            if saved and saved.st_size == source.stat().st_size:
                if not verify and cached and cached[:2] == (saved.st_size, saved.st_mtime_ns):
                    dest_digest = cached[2]
                else:
                    dest_digest = sha256_file(dest)
            if digest != dest_digest:
                tmp = Path(staging) / name
                shutil.copy2(source, tmp)
                if sha256_file(tmp) != digest:
                    raise OSError(f"コピー中に内容が変わりました。再度書き出してください: {source.name}")
                # A failed run must not leave the old digest attached to a replacement file.
                if cached:
                    with db:
                        db.execute("DELETE FROM files WHERE name=?", (name,))
                os.replace(tmp, dest)
                saved = dest.stat()
                copied += 1
            fingerprint = (saved.st_size, saved.st_mtime_ns, digest)
            if cached != fingerprint:
                with db:
                    db.execute("INSERT OR REPLACE INTO files VALUES (?, ?, ?, ?)", (name, *fingerprint))
            if progress:
                progress(number, len(records), copied)
        index = Path(staging) / "library.json"
        index.write_text(json.dumps(dict(tracks=records, playlists=lists), ensure_ascii=False), encoding="utf-8")
        os.replace(index, index_path)
    return copied


def export(xml, output, names, preview, mappings=(), *, verify=True):
    with xml.open("rb") as stream:
        plan = prepare(plistlib.load(stream), names, mappings)
    records, _, lists, skipped = plan
    print(f"{len(records)} tracks, {len(lists)} playlists, {skipped} unavailable or unsupported")
    if not preview:
        write_export(plan, output, verify=verify)


if __name__ == "__main__":
    if len(sys.argv) == 1:
        from export_gui import main
        main()
        sys.exit(0)
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--xml", type=Path, default=Path.home() / "Music/iTunes/iTunes Music Library.xml")
    cli.add_argument("--output", type=Path, default=Path.cwd())
    cli.add_argument("--playlist", action="append", help="Exact playlist name (repeatable)")
    cli.add_argument("--preview", action="store_true")
    cli.add_argument("--map", dest="mappings", metavar=("OLD", "NEW"), nargs=2,
                     type=Path, action="append", default=[], help="Relocate a missing media directory")
    cli.add_argument("--fast", action="store_true", help="Trust cached destination hashes when size and modification time match")
    args = cli.parse_args()
    export(args.xml, args.output, args.playlist, args.preview, args.mappings, verify=not args.fast)
