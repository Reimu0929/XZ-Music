"""Exercise folder remapping, duplicate playlist entries and repeated exports."""
import json
import os
import math
import plistlib
import struct
import tempfile
import unittest
import wave
from pathlib import Path
from export_itunes import export, write_export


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
