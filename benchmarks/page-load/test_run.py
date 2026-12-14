import argparse
import json
import os
from pathlib import Path
import tempfile
import time
import unittest

import run


def step(cycle, label, ink, cpu=1000.0, rss=900):
    return {"cycle": cycle, "kind": "page", "label": label, "strokes": 10, "outlines": 0,
            "inkReadyMs": ink, "docLoadedMs": 5.0, "processCpuMs": cpu, "residentMb": rss,
            "pageId": "00000000-0000-0000-0000-000000000001", "events": ["1.0 [ink] load complete"]}


def report(ink, launch_ink):
    return {"spellingEnabled": True,
            "launch": {"inkReadyMs": launch_ink, "pageId": "00000000-0000-0000-0000-000000000002"},
            "steps": [step(1, "ink-10", ink), step(2, "ink-10", ink / 2)]}


class SummaryTest(unittest.TestCase):
    def test_medians_per_step_and_launch_with_the_relaunch_kept_apart(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            for index, (ink, launch) in enumerate([(100.0, 1000.0), (300.0, 3000.0), (200.0, 2000.0)], 1):
                (directory / f"run-{index}.json").write_text(json.dumps(report(ink, launch)))
            (directory / "relaunch-1.json").write_text(json.dumps(report(0.0, 900.0)))
            summary = run.summarize(directory)
        self.assertEqual(3, summary["runs"])
        self.assertEqual(2000.0, summary["launch"]["inkReadyMs"]["median"])
        self.assertEqual(900.0, summary["relaunch"]["inkReadyMs"]["median"])
        self.assertEqual(200.0, summary["steps"]["c1 page ink-10"]["inkReadyMs"])
        self.assertEqual(100.0, summary["steps"]["c2 page ink-10"]["inkReadyMs"])

    def test_no_relaunch_block_without_relaunches(self):
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / "run-1.json").write_text(json.dumps(report(100.0, 1000.0)))
            self.assertIsNone(run.summarize(Path(tmp))["relaunch"])


class ProfileTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        fixture = root / "fixture"
        (fixture / "data" / "attachments").mkdir(parents=True)
        (fixture / "data" / "notes.db").write_bytes(b"db")
        (fixture / "data" / "attachments" / "a.png").write_bytes(b"png")
        (fixture / "data" / "ai_models" / "slot").mkdir(parents=True)
        (fixture / "data" / "ai_models" / "slot" / "model.onnx").write_bytes(b"model")
        (fixture / "data" / "ai_models" / "slot" / ".verified").write_text("model.onnx:5:x\n")
        (fixture / "config").mkdir()
        (fixture / "config" / "ai.properties").write_text("useGraphicsCard=true\n")
        self.original = run.FIXTURE
        run.FIXTURE = fixture
        self.addCleanup(setattr, run, "FIXTURE", self.original)
        self.root = root
        self.page = {"pageId": "p", "sectionId": "s"}

    def test_profile_is_absolute_and_never_shares_a_rewritten_file_with_the_fixture(self):
        profile = run.make_profile(self.root / "run-1", self.page, spelling=True)
        data, config = profile / "data" / "vivenotes", profile / "config" / "vivenotes"
        self.assertTrue(profile.is_absolute())
        self.assertEqual(b"db", (data / "notes.db").read_bytes())
        self.assertNotEqual(os.stat(data / "notes.db").st_ino,
                            os.stat(run.FIXTURE / "data" / "notes.db").st_ino)
        model = data / "ai_models" / "slot" / "model.onnx"
        self.assertEqual(os.stat(model).st_ino, os.stat(run.FIXTURE / "data" / "ai_models" / "slot" / "model.onnx").st_ino)
        marker = data / "ai_models" / "slot" / ".verified"
        self.assertNotEqual(os.stat(marker).st_ino,
                            os.stat(run.FIXTURE / "data" / "ai_models" / "slot" / ".verified").st_ino)
        self.assertTrue((data / "math_engine" / "removed").is_file())
        backups = list((data / "database_backups").iterdir())
        self.assertEqual(1, len(backups))
        self.assertLess(abs(time.time() * 1000 - int(backups[0].name.split("-")[1])), 60_000)
        self.assertEqual("pageId=p\nsectionId=s\n", (config / "last-page.properties").read_text())
        self.assertFalse((config / "spelling.properties").exists())
        self.assertTrue((profile / "cache" / "vivenotes").is_dir())

    def test_spelling_off_is_written_only_when_asked(self):
        profile = run.make_profile(self.root / "run-2", self.page, spelling=False)
        self.assertEqual("enabled=false\n", (profile / "config" / "vivenotes" / "spelling.properties").read_text())


class PublishAndCompareTest(unittest.TestCase):
    def capture(self, root, label, fixture="f", runs=1):
        directory = root / label
        directory.mkdir()
        plan = {"launchPage": {"label": "ink-10", "pageId": "00000000-0000-0000-0000-000000000003",
                               "sectionId": "00000000-0000-0000-0000-000000000004"},
                "cycles": 2, "quietMillis": 500,
                "steps": [{"kind": "page", "label": "ink-10", "id": "00000000-0000-0000-0000-000000000005"}]}
        manifest = {"label": label, "commit": "abc", "java": "/home/someone/.gradle/jdks/zulu-27/bin/java",
                    "plan": plan, "planSha256": "p", "fixtureNotesDbSha256": fixture, "spelling": "on", "runs": runs,
                    "dirtyFiles": ["benchmarks/page-load/"],
                    "jvmArgs": ["-XX:StartFlightRecording=filename=/home/someone/x.jfr,settings=profile"]}
        (directory / "manifest.json").write_text(json.dumps(manifest))
        (directory / "run-1.json").write_text(json.dumps({"runtime": "27+35", "processors": 24, **report(10.0, 100.0)}))
        (directory / "summary.json").write_text(json.dumps(run.summarize(directory)))
        return directory

    def test_publish_keeps_no_page_ids_or_local_paths(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            run.publish(self.capture(root, "before"), root / "published")
            text = (root / "published" / "manifest.json").read_text() + (root / "published" / "summary.json").read_text()
            manifest = json.loads((root / "published" / "manifest.json").read_text())
        self.assertNotIn("00000000-", text)
        self.assertNotIn("/home/", text)
        self.assertEqual("zulu-27", manifest["java"])
        self.assertEqual(["page ink-10"], manifest["plan"]["steps"])
        self.assertEqual(["-XX:StartFlightRecording=filename=x.jfr,settings=profile"], manifest["jvmArgs"])

    def test_compare_refuses_captures_of_different_fixtures(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            before = self.capture(root, "before", fixture="one")
            after = self.capture(root, "after", fixture="two")
            with self.assertRaises(SystemExit):
                run.compare(argparse.Namespace(before=str(before), after=str(after)))


if __name__ == "__main__":
    unittest.main()
