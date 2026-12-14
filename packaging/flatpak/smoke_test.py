#!/usr/bin/env python3
"""
Open and close the packaged UI, started by its own launcher, with disposable sandbox storage and no
host filesystem access; twice: the first launch records the JVM's AOT cache and the second must
load the app's classes from it.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
ARCH = "x86_64"
MARKER = "FLATPAK_SMOKE_WINDOW_OK"


def runtime_location(manifest):
    """The installed runtime of the bundle's arch; without --arch, flatpak info may pick another arch."""
    return Path(subprocess.check_output(["flatpak", "info", "--show-location", f"--arch={ARCH}",
        manifest["runtime"] + "//" + manifest["runtime-version"]], text=True).strip())


def agent(folder):
    subprocess.run(["javac", "--release", "25", "-d", folder, HERE / "FlatpakSmoke.java"], check=True)
    jar = folder / "flatpak-smoke.jar"
    with zipfile.ZipFile(jar, "w") as output:
        output.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nPremain-Class: FlatpakSmoke\n\n")
        for compiled in folder.glob("*.class"):
            output.write(compiled, compiled.name)
    return jar


def launch(command, env, log, title):
    """Runs one launch to its end, appending its output to [log]; returns that output."""
    with log.open("a") as stream:
        stream.write(f"== {title}\n")
        stream.flush()
        start = stream.tell()
        result = subprocess.run(command, env=env, stdout=stream, stderr=subprocess.STDOUT, timeout=90)
    with log.open() as stream:
        stream.seek(start)
        text = stream.read()
    print(f"== {title}\n{text}")
    if result.returncode or MARKER not in text or "[app] closed" not in text:
        raise SystemExit("Packaged UI smoke test failed")
    # The JVM's own errors too, such as an AOT cache it cannot use: "[0.01s][error][aot] ...".
    if "Exception" in text or "Error:" in text or re.search(r"\]\[error *\]\[", text):
        raise SystemExit("Packaged UI reported an error")
    return text


def recorded_cache(folder, key):
    """The cache the first launch of build [key] has recorded: complete once the app has exited."""
    recordings = [path for path in folder.glob(f"{key}.*") if path.is_dir()]
    cache = recordings[0] / "app.aot" if len(recordings) == 1 else None
    if not cache or not cache.is_file() or not cache.stat().st_size or cache.with_name("app.aot.config").exists():
        found = sorted(path.name for path in folder.iterdir()) if folder.is_dir() else []
        raise SystemExit(f"The first launch recorded no AOT cache: {found}")
    return cache.stat().st_size


def class_logs(folder):
    """
    The -Xlog option that has each JVM write its classes' sources to its own file in [folder]: the
    app's helper JVMs inherit JAVA_TOOL_OPTIONS, and one shared file would be rotated by each.
    """
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    return f"-Xlog:class+load=info:file={folder}/%p.log"


def check_mapped(folder, key, size, classes):
    """The second launch keeps that cache as the build's and loads the app from it, not from the jars."""
    cache = folder / f"{key}.aot"
    # Besides the folder's .lock, which stays.
    kept = sorted(path.name for path in folder.iterdir() if path.name != ".lock")
    if kept != [cache.name] or cache.stat().st_size != size:
        raise SystemExit(f"The second launch did not keep the recorded cache: {kept}")
    logs = [path.read_text() for path in classes.glob("*.log")]
    if not any(re.search(r"\bcom\.vivenotes\.desktop\.MainKt source: shared objects file\b", log) for log in logs):
        raise SystemExit(f"The second launch did not load the app from the AOT cache (see {classes})")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--wayland", action="store_true", help="Use the current Wayland display instead of X11")
    args = parser.parse_args()
    output = ROOT / "desktopApp/build/flatpak"
    manifest = json.loads((HERE / "net.vivenotes.ViveNotes.json").read_text())
    env = os.environ.copy()
    # Expose the already installed runtime read-only as a system installation to the isolated user.
    env["FLATPAK_SYSTEM_DIR"] = str(runtime_location(manifest).parents[4])
    env["FLATPAK_USER_DIR"] = str(output / "test-installation")
    env["HOME"] = str(output / "test-home")
    Path(env["HOME"]).mkdir(exist_ok=True)
    bundles = list(output.glob(f"ViveNotes-*-{ARCH}.flatpak"))
    if len(bundles) != 1:
        raise SystemExit("Expected one built .flatpak bundle")
    subprocess.run(["flatpak", "install", "--user", "--noninteractive", "--no-deps", "--reinstall",
                    str(bundles[0])], env=env, check=True)
    # The sandbox's cache folder, the same path inside: every run starts without an AOT cache.
    cache = Path(env["HOME"]) / ".var/app" / manifest["id"] / "cache"
    shutil.rmtree(cache / "vivenotes/aot", ignore_errors=True)
    key = (output / "payload/lib/vivenotes/aot-cache.key").read_text().strip()
    log = output / "smoke-test.log"
    log.unlink(missing_ok=True)
    with tempfile.TemporaryDirectory(prefix="probe-", dir=output) as folder:
        jar = agent(Path(folder))
        command = ["flatpak", "run", "--user", f"--filesystem={folder}:ro"]
        if args.wayland:
            command += ["--env=XDG_SESSION_TYPE=wayland", "--env=WAYLAND_DISPLAY=" + os.environ["WAYLAND_DISPLAY"]]
        else:
            command += ["--nosocket=wayland", "--nosocket=fallback-x11", "--socket=x11", "--unset-env=WAYLAND_DISPLAY", "--env=XDG_SESSION_TYPE=x11"]
        options = f"-javaagent:{jar}={'wayland' if args.wayland else 'x11'} -Dskiko.renderApi=SOFTWARE"
        app = [manifest["id"] + "//devel", "--debug"] + ([] if args.wayland else ["--x11"])
        launch(command + [f"--env=JAVA_TOOL_OPTIONS={options}"] + app, env, log, "first launch: records the AOT cache")
        recorded = recorded_cache(cache / "vivenotes/aot", key)
        classes = cache / "class-load"
        launch(command + [f"--env=JAVA_TOOL_OPTIONS={options} {class_logs(classes)}"] + app, env, log,
               "second launch: maps it")
    check_mapped(cache / "vivenotes/aot", key, recorded, classes)


if __name__ == "__main__":
    main()
