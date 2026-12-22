"""Exercise folder remapping, duplicate playlist entries and repeated exports."""
import hashlib
import json
import os
import math
import plistlib
import struct
import sqlite3
import tempfile
import unittest
import wave
from pathlib import Path
from unittest.mock import patch
from export_itunes import export, inspect_selection, sha256_file, write_export


def fixture(root):
    audio = root / "Source"
    audio.mkdir()
    tracks = {}
    for n, hz in enumerate([330, 440], 1):
        name = f"テスト {n}.wav"
        with wave.open(str(audio / name), "wb") as wav:
            wav.setparams((1, 2, 8000, 0, "NONE", ""))
            pulse = b"".join(struct.pack("<h", int(1000 * math.sin(2*math.pi*hz*t/8000))) for t in range(8000))
            wav.writeframes(pulse * 30)
        tracks[str(n)] = {"Name":name[:-4], "Persistent ID":f"{n:016X}", "Album":"試聴盤",
                          "Artist":"サンプル", "Location":(root / "old" / name).as_uri()}
    playlist = {"Name":"試聴順", "Playlist Items":[{"Track ID":n} for n in (2,1,2)]}
    xml = root / "test.xml"
    xml.write_bytes(plistlib.dumps({"Tracks":tracks, "Playlists":[playlist]}))
    return xml, audio


class TransferTest(unittest.TestCase):
    def test_preview_counts_only_distinct_accessible_sources(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            xml, audio = fixture(root)
            data = plistlib.loads(xml.read_bytes())
            data["Tracks"]["3"] = dict(data["Tracks"]["1"])
            data["Tracks"]["4"] = dict(data["Tracks"]["2"], Location=audio.as_uri())
            data["Playlists"][0]["Playlist Items"].extend([{"Track ID": 3}, {"Track ID": 4}])
            plan, size = inspect_selection(data, data["Playlists"], False, [(root / "old", audio)])
            self.assertEqual(size, sum(p.stat().st_size for p in audio.iterdir()))
            self.assertEqual(len(plan[0]), 2)
            self.assertEqual(plan[2][0]["tracks"], [f"{n:016X}" for n in (2, 1, 2, 1)])
            self.assertEqual(plan[3], 1)

    def test_new_and_resized_files_are_hashed_while_copying(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "source.wav"
            entry = dict(id="1", file="0000000000000001.wav")
            plan = ([entry], {"1": source}, [], 0)
            dest = root / "XZMusic" / "Audio" / entry["file"]
            for data in (b"music" * 450000, b"short"):
                source.write_bytes(data)
                with patch("export_itunes.sha256_file", wraps=sha256_file) as hashed, \
                        patch("export_itunes.shutil.copy2", side_effect=AssertionError("second copy")):
                    self.assertEqual(write_export(plan, root), 1)
                self.assertEqual(sum(c.args[0] == source for c in hashed.call_args_list), 1)
                self.assertEqual(dest.read_bytes(), data)
                self.assertEqual(entry["sha256"], hashlib.sha256(data).hexdigest())
                self.assertEqual(dest.stat().st_mtime_ns, source.stat().st_mtime_ns)
                with patch("export_itunes.sha256_file", wraps=sha256_file) as hashed:
                    self.assertEqual(write_export(plan, root, verify=False), 0)
                hashed.assert_called_once_with(source)

    def test_copy_failure_preserves_existing_audio_and_index(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "source.wav"
            entry = dict(id="1", file="0000000000000001.wav")
            plan = ([entry], {"1": source}, [], 0)
            source.write_bytes(b"old")
            write_export(plan, root)
            folder = root / "XZMusic"
            index = (folder / "library.json").read_bytes()
            for damage_source in (False, True):
                source.write_bytes(b"new music")

                def damage(src, staged):
                    if damage_source:
                        src.write_bytes(b"changed")
                    else:
                        staged.write_bytes(b"bad music")

                with patch("export_itunes.shutil.copystat", side_effect=damage):
                    with self.assertRaises(OSError):
                        write_export(plan, root, verify=False)
                self.assertEqual((folder / "library.json").read_bytes(), index)
                self.assertEqual((folder / "Audio" / entry["file"]).read_bytes(), b"old")

    def test_embedded_art_changed_with_identical_name_size_and_time(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "song.mp3"
            name = "0000000000000001.mp3"
            entry = {"id": "0000000000000001", "file": name}
            plan = ([entry], {entry["id"]: source}, [], 0)
            # ID3v2.3 APIC frame with a one-pixel GIF; change its palette only.
            gif = bytes.fromhex("47494638396101000100800000ff0000ffffff2c00000000010001000002024401003b")
            picture = b"\x00image/gif\x00\x03\x00" + gif
            frame = b"APIC" + len(picture).to_bytes(4, "big") + b"\0\0" + picture
            original = b"ID3\x03\0\0\0\0\0" + bytes([len(frame)]) + frame
            source.write_bytes(original)
            dest = root / "XZMusic" / "Audio" / name
            dest.parent.mkdir(parents=True)
            dest.write_bytes(original)
            self.assertEqual(write_export(plan, root), 0)
            stamp = source.stat()
            updated = original.replace(gif, gif[:13] + b"\x00\xff\x00" + gif[16:])
            source.write_bytes(updated)
            os.utime(source, ns=(stamp.st_atime_ns, stamp.st_mtime_ns))
            self.assertEqual(source.stat().st_mtime_ns, stamp.st_mtime_ns)
            self.assertEqual(len(original), len(updated))
            self.assertEqual(write_export(plan, root), 1)
            self.assertEqual(dest.read_bytes(), updated)
            self.assertEqual(write_export(plan, root), 0)

    def test_repair_destination_with_unchanged_size_and_time(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "song.wav"
            source.write_bytes(b"AAAA")
            name = "0000000000000001.wav"
            plan = ([{"id": "1", "file": name}], {"1": source}, [], 0)
            self.assertEqual(write_export(plan, root), 1)
            dest = root / "XZMusic" / "Audio" / name
            stamp = dest.stat()
            dest.write_bytes(b"BBBB")
            os.utime(dest, ns=(stamp.st_atime_ns, stamp.st_mtime_ns))
            self.assertEqual(write_export(plan, root), 1)
            self.assertEqual(dest.read_bytes(), source.read_bytes())
            self.assertEqual(write_export(plan, root), 0)

    def test_batch_and_interrupted_replacement(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "source.wav"
            source.write_bytes(b"AAAA")
            records = [dict(id=str(i), file=f"{i:016X}.wav") for i in range(65)]
            plan = (records, {r["id"]: source for r in records}, [], 0)
            self.assertEqual(write_export(plan, root), 65)
            folder = root / "XZMusic"
            db = sqlite3.connect(folder / "transfer.db")
            try:
                self.assertEqual(db.execute("SELECT COUNT(*) FROM files").fetchone()[0], 65)
            finally:
                db.close()
            old_index = (folder / "library.json").read_bytes()
            stamp = source.stat()
            source.write_bytes(b"BBBB")
            os.utime(source, ns=(stamp.st_atime_ns, stamp.st_mtime_ns))

            def interrupt(*args):
                raise RuntimeError("interrupted")

            with self.assertRaises(RuntimeError):
                write_export(plan, root, interrupt, verify=False)
            self.assertEqual((folder / "library.json").read_bytes(), old_index)
            # Restoring the old source must repair the replaced file even in fast mode.
            source.write_bytes(b"AAAA")
            self.assertEqual(write_export(plan, root, verify=False), 1)
            self.assertEqual((folder / "Audio" / records[0]["file"]).read_bytes(), b"AAAA")

    def test_export(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            xml, audio = fixture(root)
            output = root / "out"
            for repeat in range(2):
                export(xml, output, ["試聴順"], False, [(root / "old", audio)])
            folder = output / "XZMusic"
            self.assertEqual(len(list((folder / "Audio").iterdir())), 2)
            index = folder / "library.json"
            manifest = json.loads(index.read_text(encoding="utf-8"))
            self.assertEqual(manifest["playlists"][0]["tracks"], [f"{n:016X}" for n in (2,1,2)])
            with self.assertRaises(ValueError):
                export(xml, output, None, False)
            self.assertEqual(manifest, json.loads(index.read_text(encoding="utf-8")))


if __name__ == "__main__":
    unittest.main()
