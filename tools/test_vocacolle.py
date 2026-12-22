import io
import json
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import Mock

from vocacolle import download, history_tail, parse, Stopped


class HistoryTest(unittest.TestCase):
    def test_tail_reads_only_complete_records_near_end(self):
        records = [json.dumps({"title": "試聴曲" * 20, "position": i}, ensure_ascii=False).encode()
                   for i in range(10000)]
        for newline, final in ((b"\r\n", b"\r\n"), (b"\n", b"")):
            stream = io.BytesIO(newline.join(records) + final)
            stream.read = Mock(wraps=stream.read)
            self.assertEqual(history_tail(stream), records[-500:])
            self.assertLessEqual(stream.read.call_count, 2)
        self.assertEqual(history_tail(io.BytesIO()), [])
        self.assertEqual(history_tail(io.BytesIO(b"1\n2\n"), 0), [])
        self.assertEqual(history_tail(io.BytesIO(b"1\n2\n3"), 2), [b"2", b"3"])


class PlaylistTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.stop = threading.Event()
        self.client = Mock(stop=self.stop, fetch=Mock(side_effect=self.fetch))
        self.plan = dict(name="試聴", url="https://www.nicovideo.jp/mylist/123",
                         entries=[dict(id=v) for v in ("sm1", "sm2", "sm1")])

    def fetch(self, vid, folder):
        path = folder / "track.m4a"
        path.write_bytes(vid.encode())
        return path, dict(title=vid, uploader="投稿者")

    def save(self):
        download(self.plan, self.folder, self.client, lambda *args: None)
        return json.loads((self.folder / "library.json").read_text(encoding="utf-8"))

    def test_links(self):
        self.assertEqual(parse("https://www.nicovideo.jp/my/mylist/123?ref=pc_mypage_mylist")[0],
                         self.plan["url"])
        self.assertEqual(parse("https://www.nicovideo.jp/user/99/mylist/123")[0], self.plan["url"])
        self.assertEqual(parse("https://nico.ms/sm1\nhttps://www.nicovideo.jp/watch/sm2")[1],
                         self.plan["entries"][:2])
        with self.assertRaises(ValueError):
            parse("https://nicovideo.jp.example.com/mylist/123")

    def test_order_reuse_repair(self):
        lib = self.save()
        a, b = lib["tracks"]
        self.assertRegex(a["file"], r"^[0-9A-F]{16}\.m4a$")
        self.assertEqual(lib["playlists"][0]["tracks"], [a["id"], b["id"], a["id"]])
        self.save()
        self.assertEqual(self.client.fetch.call_count, 2)
        (self.folder / "Audio" / a["file"]).write_bytes(b"bad")
        self.plan["entries"].pop()
        self.plan["entries"].reverse()
        self.assertEqual(self.save()["playlists"][0]["tracks"], [b["id"], a["id"]])
        self.assertEqual(self.client.fetch.call_count, 3)
        self.assertEqual(len((self.folder / "history.jsonl").read_text(encoding="utf-8").splitlines()), 8)

    def test_failure_and_stop(self):
        old = self.save()
        self.plan["entries"].insert(0, dict(id="sm3"))
        self.client.fetch.side_effect = ValueError("unavailable")
        self.assertEqual(self.save(), old)
        self.client.fetch.side_effect = Stopped()
        with self.assertRaises(Stopped):
            self.save()
        records = (self.folder / "history.jsonl").read_text(encoding="utf-8").splitlines()
        self.assertEqual(json.loads(records[-1])["status"], "中断")
        self.assertEqual(json.loads(records[3])["status"], "失敗")


if __name__ == "__main__":
    unittest.main()
