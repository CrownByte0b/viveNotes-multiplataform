#!/usr/bin/env python3
"""Page and notebook load benchmark of the real desktop app. Python standard library only.

  run.py fixture                      freeze devdb into build/perf-load/fixture (once)
  run.py capture --label before       N fresh app processes on the frozen fixture
  run.py compare DIR_BEFORE DIR_AFTER medians side by side
  run.py publish DIR DEST             summary and a manifest without page ids or local paths

The fixture holds the user's own notes and its plan.json names their pages: both stay in build/.

Every run gets a new scratch profile under build/perf-load/runs/ with ABSOLUTE XDG_*_HOME (the app
ignores relative ones and would open the real profile), no network (bwrap --unshare-net), and the
fixture's notes, pictures, configuration and recognition models (hard links; markers copied).
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / "build" / "perf-load"
FIXTURE = WORK / "fixture"
HERE = Path(__file__).resolve().parent
PROBE = "com.vivenotes.desktop.performance.PageLoadProbe"


def sha256(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def freeze_fixture(source: Path) -> None:
    if FIXTURE.exists():
        sys.exit(f"{FIXTURE} exists; the fixture is frozen so before/after compare the same notes")
    (FIXTURE / "data").mkdir(parents=True)
    subprocess.run(["sqlite3", "-readonly", str(source / "notes.db"), f".backup {FIXTURE / 'data' / 'notes.db'}"], check=True)
    shutil.copytree(source / "attachments", FIXTURE / "data" / "attachments")
    shutil.copytree(source / "config", FIXTURE / "config",
                    ignore=lambda _d, names: [n for n in names if not n.endswith(".properties")])
    # Recognition models as installed (spelling reads every opened page with them): hard links.
    if (source / "ai_models").is_dir():
        link_tree(source / "ai_models", FIXTURE / "data" / "ai_models")
    manifest = {"createdAt": datetime.now(timezone.utc).isoformat(), "source": str(source),
                "notesDbSha256": sha256(FIXTURE / "data" / "notes.db")}
    (FIXTURE / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(json.dumps(manifest, indent=2))


def classpath() -> tuple[str, str]:
    """Compiles main and test classes and returns (java, classpath).

    The app's own runtime classpath plus only the probe's compiled classes: the test runtime
    classpath would bring kotlinx-coroutines-test, whose TestMainDispatcher wraps the EDT
    dispatcher (and throws a Throwable per dispatch) where the real app has plain Swing.
    """
    init = WORK / "classpath.init.gradle"
    init.write_text("""
gradle.projectsEvaluated {
    def desktop = gradle.rootProject.project(':desktopApp')
    desktop.tasks.register('pageLoadClasspath') {
        dependsOn(desktop.tasks.named('testClasses'))
        outputs.upToDateWhen { false }
        doLast {
            def dir = new File(desktop.rootProject.projectDir, 'build/perf-load')
            def ss = desktop.extensions.getByName('sourceSets')
            new File(dir, 'runtime-classpath.txt').text = ss.getByName('main').runtimeClasspath.files.findAll { it.exists() }.collect { it.canonicalPath }.join('\\n') + '\\n'
            new File(dir, 'probe-classes.txt').text = ss.getByName('test').output.classesDirs.files.findAll { it.exists() }.collect { it.canonicalPath }.join('\\n') + '\\n'
            def launch = desktop.tasks.named('test', org.gradle.api.tasks.testing.Test).get().javaLauncher.get()
            new File(dir, 'java.txt').text = launch.executablePath.asFile.canonicalPath + '\\n'
        }
    }
}
""")
    subprocess.run(["./gradlew", "--offline", "-q", "--no-configuration-cache", "-I", str(init),
                    ":desktopApp:pageLoadClasspath"], cwd=ROOT, check=True)
    java = (WORK / "java.txt").read_text().strip()
    entries = (WORK / "runtime-classpath.txt").read_text().split() + (WORK / "probe-classes.txt").read_text().split()
    if any("kotlinx-coroutines-test" in entry for entry in entries):
        sys.exit("kotlinx-coroutines-test is on the probe classpath; it replaces the EDT dispatcher")
    return java, os.pathsep.join(entries)


def link_tree(source: Path, target: Path) -> None:
    """Hard links every file; markers the app rewrites in place are copied instead."""
    for path in source.rglob("*"):
        destination = target / path.relative_to(source)
        if path.is_dir():
            destination.mkdir(parents=True, exist_ok=True)
        elif path.name == ".verified":
            shutil.copy2(path, destination)
        else:
            destination.parent.mkdir(parents=True, exist_ok=True)
            os.link(path, destination)


def make_profile(run_dir: Path, launch_page: dict, spelling: bool) -> Path:
    profile = run_dir / "profile"
    data, config = profile / "data" / "vivenotes", profile / "config" / "vivenotes"
    (profile / "cache" / "vivenotes").mkdir(parents=True)
    data.mkdir(parents=True)
    subprocess.run(["cp", "--reflink=auto", str(FIXTURE / "data" / "notes.db"), str(data / "notes.db")], check=True)
    link_tree(FIXTURE / "data" / "attachments", data / "attachments")
    models = FIXTURE / "data" / "ai_models"
    if models.is_dir():
        link_tree(models, data / "ai_models")
    (data / "math_engine").mkdir()
    (data / "math_engine" / "removed").touch()
    # A backup made "today": a launch skips the daily VACUUM INTO, as every launch but the day's first does.
    backups = data / "database_backups"
    backups.mkdir()
    (backups / f"notes-{int(time.time() * 1000)}-fixture.db").touch()
    shutil.copytree(FIXTURE / "config", config)
    (config / "last-page.properties").write_text(
        f"pageId={launch_page['pageId']}\nsectionId={launch_page['sectionId']}\n")
    if not spelling:
        (config / "spelling.properties").write_text("enabled=false\n")
    return profile


def capture(args: argparse.Namespace) -> None:
    if not (FIXTURE / "manifest.json").is_file():
        sys.exit("No frozen fixture: run `run.py fixture` first")
    plan_path = Path(args.plan).resolve()
    plan = json.loads(plan_path.read_text())
    output = (WORK / "captures" / args.label).resolve()
    if output.exists():
        sys.exit(f"{output} exists; use a new label")
    output.mkdir(parents=True)
    java, cp = classpath()
    head = subprocess.run(["git", "rev-parse", "HEAD"], cwd=ROOT, capture_output=True, text=True).stdout.strip()
    dirty = subprocess.run(["git", "status", "--porcelain"], cwd=ROOT, capture_output=True, text=True).stdout
    manifest = {
        "label": args.label, "capturedAt": datetime.now(timezone.utc).isoformat(), "commit": head,
        "dirtyFiles": [line[3:] for line in dirty.splitlines()], "runs": args.runs, "spelling": args.spelling,
        "display": args.display, "java": java, "plan": plan, "planSha256": sha256(plan_path),
        "fixtureNotesDbSha256": json.loads((FIXTURE / "manifest.json").read_text())["notesDbSha256"],
        "cpu": next((l.split(":", 1)[1].strip() for l in Path("/proc/cpuinfo").read_text().splitlines()
                     if l.startswith("model name")), None),
        "kernel": os.uname().release, "jvmArgs": args.jvm_arg, "relaunch": args.relaunch,
    }
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    runs_root = (WORK / "runs" / args.label).resolve()
    for run in range(1, args.runs + 1):
        run_dir = runs_root / f"run-{run}"
        if run_dir.exists():
            shutil.rmtree(run_dir)
        profile = make_profile(run_dir, plan["launchPage"], args.spelling == "on")
        assert profile.is_absolute()
        plan_file = run_dir / "plan.json"
        plan_file.write_text(json.dumps(plan))
        print(f"run {run}/{args.runs}", flush=True)
        launch_app(args, java, cp, profile, plan_file, output / f"run-{run}.json", output / f"run-{run}.log", run)
        if args.relaunch:
            # The next day: the same profile, launched again on the same page, nothing else done.
            (profile / "config" / "vivenotes" / "last-page.properties").write_text(
                f"pageId={plan['launchPage']['pageId']}\nsectionId={plan['launchPage']['sectionId']}\n")
            relaunch_plan = run_dir / "relaunch-plan.json"
            relaunch_plan.write_text(json.dumps({**plan, "steps": [], "cycles": 1}))
            launch_app(args, java, cp, profile, relaunch_plan, output / f"relaunch-{run}.json",
                       output / f"relaunch-{run}.log", run)
        if not args.keep_profiles:
            shutil.rmtree(run_dir / "profile")
    summary = summarize(output)
    (output / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    print(render(summary))


def launch_app(args: argparse.Namespace, java: str, cp: str, profile: Path, plan_file: Path, report: Path,
               log_file: Path, run: int) -> dict:
    assert profile.is_absolute()
    runtime_dir = Path(tempfile.gettempdir()) / f"vivenotes-page-load-{os.getuid()}" / f"run-{run}"
    runtime_dir.mkdir(parents=True, exist_ok=True)
    runtime_dir.chmod(0o700)
    env = {
        "HOME": os.environ["HOME"], "PATH": os.environ["PATH"], "LANG": os.environ.get("LANG", "en_US.UTF-8"),
        "DISPLAY": args.display, "XDG_SESSION_TYPE": "x11", "DBUS_SESSION_BUS_ADDRESS": "disabled:",
        "XDG_RUNTIME_DIR": str(runtime_dir),
        "XDG_DATA_HOME": str(profile / "data"), "XDG_CONFIG_HOME": str(profile / "config"),
        "XDG_CACHE_HOME": str(profile / "cache"),
    }
    command = ["bwrap", "--dev-bind", "/", "/", "--unshare-net", "--",
               java, "--enable-native-access=ALL-UNNAMED", "--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED",
               "--add-exports=java.desktop/sun.awt=ALL-UNNAMED", "-Dvivenotes.profile=production",
               f"-Dvivenotes.bench.root={profile}", f"-Dvivenotes.bench.plan={plan_file}",
               f"-Dvivenotes.bench.out={report}", *args.jvm_arg, "-cp", cp, PROBE]
    with log_file.open("w") as log:
        completed = subprocess.run(command, cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT,
                                   timeout=args.timeout)
    if completed.returncode != 0 or not report.is_file():
        sys.exit(f"{report.stem} failed ({completed.returncode}); see {log_file}")
    result = json.loads(report.read_text())
    if "error" in result:
        sys.exit(f"{report.stem} failed: {result['error']}")
    return result


LAUNCH_KEYS = ["notesOpenedMs", "firstObservedFrameEndMs", "workspaceReadyMs", "docLoadedMs", "inkReadyMs",
               "firstInkFrameMs", "settledMs", "spellingCheckedMs", "maxFrameMs", "processCpuMsAtEnd", "residentMb"]
STEP_KEYS = ["pagesListedMs", "docLoadedMs", "inkReadyMs", "firstInkFrameMs", "settledMs", "spellingCheckedMs",
             "frames", "frameCallbackTotalMs", "maxFrameMs", "processCpuMs", "gcMs", "residentMb"]


def median(values: list) -> float | None:
    present = [v for v in values if v is not None]
    return round(statistics.median(present), 1) if present else None


def summarize(directory: Path) -> dict:
    runs = [json.loads(p.read_text()) for p in sorted(directory.glob("run-*.json"))]
    launch = {key: {"median": median([r["launch"].get(key) for r in runs]),
                    "values": [r["launch"].get(key) for r in runs]} for key in LAUNCH_KEYS}
    steps: dict[str, dict] = {}
    for r in runs:
        for step in r["steps"]:
            name = f"c{step['cycle']} {step['kind']} {step['label']}"
            entry = steps.setdefault(name, {"strokes": step["strokes"], "outlines": step["outlines"],
                                            **{k: [] for k in STEP_KEYS}})
            for key in STEP_KEYS:
                entry[key].append(step.get(key))
    relaunches = [json.loads(p.read_text()) for p in sorted(directory.glob("relaunch-*.json"))]
    relaunch = {key: {"median": median([r["launch"].get(key) for r in relaunches]),
                      "values": [r["launch"].get(key) for r in relaunches]} for key in LAUNCH_KEYS} if relaunches else None
    return {"runs": len(runs), "spellingEnabled": runs[0]["spellingEnabled"] if runs else None,
            "launch": launch, "relaunch": relaunch,
            "steps": {name: {"strokes": e["strokes"], "outlines": e["outlines"],
                             **{k: median(e[k]) for k in STEP_KEYS}, "settledValues": e["settledMs"]}
                      for name, e in steps.items()}}


def render(summary: dict) -> str:
    lines = [f"runs={summary['runs']} spelling={summary['spellingEnabled']}", "", "launch (ms from JVM start, medians)"]
    for key, value in summary["launch"].items():
        lines.append(f"  {key:26} {value['median']}")
    if summary.get("relaunch"):
        lines += ["", "relaunch on the same profile (ms from JVM start, medians)"]
        for key, value in summary["relaunch"].items():
            lines.append(f"  {key:26} {value['median']}")
    lines += ["", f"{'step':44} {'strk':>5} {'listed':>7} {'doc':>7} {'ink':>7} {'frame':>7} {'settle':>7} "
                  f"{'spell':>7} {'cpu':>7} {'maxfr':>6}"]
    for name, s in summary["steps"].items():
        lines.append(f"{name[:44]:44} {s['strokes']:>5} {s['pagesListedMs'] or '':>7} {s['docLoadedMs'] or '':>7} "
                     f"{s['inkReadyMs'] or '':>7} {s['firstInkFrameMs'] or '':>7} {s['settledMs'] or '':>7} "
                     f"{s['spellingCheckedMs'] or '':>7} {s['processCpuMs'] or '':>7} {s['maxFrameMs'] or '':>6}")
    return "\n".join(lines)


def compare(args: argparse.Namespace) -> None:
    before_dir, after_dir = Path(args.before), Path(args.after)
    mb = json.loads((before_dir / "manifest.json").read_text())
    ma = json.loads((after_dir / "manifest.json").read_text())
    for key in ["fixtureNotesDbSha256", "planSha256", "spelling", "runs"]:
        if mb.get(key) != ma.get(key):
            sys.exit(f"Captures differ in {key}: {mb.get(key)} vs {ma.get(key)}")
    sb = json.loads((before_dir / "summary.json").read_text())
    sa = json.loads((after_dir / "summary.json").read_text())
    rows = [f"{'metric':52} {'before':>9} {'after':>9} {'change':>8}"]

    def row(name: str, b, a) -> None:
        change = f"{(a - b) / b * 100:+.1f}%" if b and a is not None else ""
        rows.append(f"{name[:52]:52} {b if b is not None else '':>9} {a if a is not None else '':>9} {change:>8}")

    for key in LAUNCH_KEYS:
        row(f"launch {key}", sb["launch"][key]["median"], sa["launch"][key]["median"])
    if sb.get("relaunch") and sa.get("relaunch"):
        for key in LAUNCH_KEYS:
            row(f"relaunch {key}", sb["relaunch"][key]["median"], sa["relaunch"][key]["median"])
    for name, s in sb["steps"].items():
        other = sa["steps"].get(name, {})
        for key in ["inkReadyMs", "settledMs", "spellingCheckedMs", "processCpuMs", "maxFrameMs"]:
            row(f"{name} {key}", s.get(key), other.get(key))
    print(f"before {mb['label']} @ {mb['commit'][:10]}  after {ma['label']} @ {ma['commit'][:10]}")
    print("\n".join(rows))


def publish(directory: Path, destination: Path) -> None:
    """Copies what can be committed: medians and settings, never page ids, logs or local paths."""
    manifest = json.loads((directory / "manifest.json").read_text())
    plan = manifest.pop("plan")
    manifest["java"] = Path(manifest["java"]).parents[1].name
    manifest["plan"] = {"launchPage": plan["launchPage"].get("label"), "cycles": plan.get("cycles"),
                        "quietMillis": plan.get("quietMillis"),
                        "steps": [f"{step['kind']} {step.get('label', '')}" for step in plan["steps"]]}
    manifest["dirtyFiles"] = [f for f in manifest.get("dirtyFiles", []) if not f.startswith("/")]
    manifest["jvmArgs"] = [re.sub(r"/[^,=\s]*/", "", arg) for arg in manifest.get("jvmArgs", [])]
    runs = [json.loads(p.read_text()) for p in sorted(directory.glob("run-*.json"))]
    manifest["runtime"] = runs[0].get("runtime") if runs else None
    manifest["processors"] = runs[0].get("processors") if runs else None
    destination.mkdir(parents=True, exist_ok=True)
    (destination / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    shutil.copy2(directory / "summary.json", destination / "summary.json")
    print(f"published {directory.name} to {destination}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    fixture = sub.add_parser("fixture")
    fixture.add_argument("--source", default=str(ROOT / "devdb"))
    cap = sub.add_parser("capture")
    cap.add_argument("--label", required=True)
    cap.add_argument("--runs", type=int, default=5)
    cap.add_argument("--plan", default=str(FIXTURE / "plan.json"))
    cap.add_argument("--spelling", choices=["on", "off"], default="on")
    cap.add_argument("--display", default=":147")
    cap.add_argument("--timeout", type=int, default=900)
    cap.add_argument("--keep-profiles", action="store_true")
    cap.add_argument("--relaunch", action="store_true",
                     help="after each run's walk, launch again on the same profile and time that launch too")
    cap.add_argument("--jvm-arg", action="append", default=[])
    cmp = sub.add_parser("compare")
    cmp.add_argument("before")
    cmp.add_argument("after")
    summary = sub.add_parser("summary")
    summary.add_argument("directory")
    pub = sub.add_parser("publish")
    pub.add_argument("directory")
    pub.add_argument("destination")
    args = parser.parse_args()
    if args.command == "fixture":
        freeze_fixture(Path(args.source).resolve())
    elif args.command == "capture":
        capture(args)
    elif args.command == "compare":
        compare(args)
    elif args.command == "publish":
        publish(Path(args.directory), Path(args.destination))
    else:
        result = summarize(Path(args.directory))
        print(render(result))


if __name__ == "__main__":
    main()
