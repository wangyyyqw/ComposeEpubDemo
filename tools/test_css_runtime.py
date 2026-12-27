from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest

from css_probe import encode
from css_runtime import Job, plan, read_response, summarize, suite_jobs


class CssRuntimeTest(unittest.TestCase):
    def test_manifest_verifies_book_bytes_and_selects_inclusive_width_probes(self):
        with TemporaryDirectory() as temp:
            suite = Path(temp)
            epub = suite / "115-media.epub"
            epub.write_bytes(b"epub")
            manifest = {"cases": [{"id": "115", "name": "115-media", "epub": epub.name,
                                   "epubSha256": sha256(b"epub").hexdigest(), "presets": [f"media-{w}" for w in range(399, 402)]}],
                        "presets": {f"media-{w}": {"contentWidth": w, "contentHeight": 812} for w in range(399, 402)}}
            (suite / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            self.assertEqual([399, 400, 401], [job.width for job in suite_jobs(suite, ["115"], None, False)])
            epub.write_bytes(b"edited")
            with self.assertRaisesRegex(ValueError, "摘要"):
                list(suite_jobs(suite, ["115"], None, False))

    def test_real_books_require_chapter_selection_and_hide_local_path(self):
        with TemporaryDirectory() as temp:
            book = Path(temp) / "private.epub"
            book.write_bytes(b"private")
            args = SimpleNamespace(suite=None, case=[], preset=[], book=[book], chapter=None, width=[400],
                                   height=812, dark=False, max_jobs=1)
            with self.assertRaisesRegex(ValueError, "--chapter"):
                plan(args)
            args.chapter = [3]
            job, = plan(args)
        self.assertEqual(3, job.metadata()["chapter"])
        self.assertNotIn("private", str(job.metadata()))
        self.assertNotIn("private", job.request(0, 1000, 50))

    def test_all_chapters_expands_actual_counts_by_width_without_truncation(self):
        with TemporaryDirectory() as temp:
            books = [Path(temp) / name for name in ("first.epub", "second.epub")]
            for book in books:
                book.write_bytes(b"epub")
            args = SimpleNamespace(suite=None, case=[], preset=[], book=[books[0], books[0], books[1]],
                                   chapter=None, all_chapters=True, width=[320, 400, 320], height=812,
                                   dark=False, max_jobs=10)
            counts = {book.resolve(): count for book, count in zip(books, (2, 3))}
            jobs = plan(args, counts)
            self.assertEqual(10, len(jobs))
            self.assertEqual({(0, 320), (0, 400), (1, 320), (1, 400)},
                             {(job.chapter, job.width) for job in jobs if job.path == books[0].resolve()})
            self.assertEqual({0, 1, 2}, {job.chapter for job in jobs if job.path == books[1].resolve()})
            args.max_jobs = 9
            with self.assertRaisesRegex(ValueError, "10 个采集作业"):
                plan(args, counts)
            args.max_jobs = 10
            failed_book, = plan(SimpleNamespace(**{**vars(args), "book": [books[0]], "width": [320],
                                                    "max_jobs": 1}), {books[0].resolve(): 0})
            self.assertEqual(0, failed_book.chapter)

    def test_all_chapters_requires_actual_runtime_counts_and_is_exclusive(self):
        with TemporaryDirectory() as temp:
            book = Path(temp) / "private.epub"
            book.write_bytes(b"private")
            args = SimpleNamespace(suite=None, case=[], preset=[], book=[book], chapter=None, all_chapters=True,
                                   width=None, height=812, dark=False, max_jobs=1)
            with self.assertRaisesRegex(ValueError, "EpubBook.open"):
                plan(args)
            with self.assertRaisesRegex(ValueError, "互斥"):
                plan(SimpleNamespace(**{**vars(args), "chapter": [0]}), {book.resolve(): 1})

    def test_response_distinguishes_conditions_rule_hits_and_budget_limits(self):
        jobs = [Job(Path("x.epub"), "same-book", 0, width, 812, False, "115-media", f"media-{width}")
                for width in (400, 401)]
        rows = [(0, "condition", "a.css", "media", "(max-width:400px)", "true"),
                (0, "rule", "1", "a.css", ".media", "parsed", "2", "", "Color,Color,BackgroundColor"),
                (0, "hits", "1", "2", "1"), (0, "media-style", "0/1", "ffff0000", "ffddeeff"),
                (0, "status", "500", "complete"),
                (1, "rule", "1", "a.css", ".media", "parsed", "1", "", "Color"),
                (1, "status", "1001", "limited", "checkpoints")]
        with TemporaryDirectory() as temp:
            response = Path(temp) / "response.tsv"
            response.write_text("".join(f"{index}\t" + "\t".join(map(encode, fields)) + "\n"
                                        for index, *fields in rows), encoding="ascii")
            records = read_response(response, jobs)
        self.assertTrue(records[0]["mediaBoundary"]["passed"])
        self.assertIsNone(records[1]["mediaBoundary"]["passed"])
        summary = summarize(records)
        self.assertEqual({"命中": 1, "未验证": 1}, summary["rules"])
        self.assertEqual({"成立": 1}, summary["conditions"])
        self.assertEqual({"books": 1, "chapters": 1, "matchingSelectorCount": 2}, summary["matchedProperties"]["Color"])


if __name__ == "__main__":
    unittest.main()
