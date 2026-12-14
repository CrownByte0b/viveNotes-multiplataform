#!/usr/bin/env python3
"""
Launch the built AppImage through its runtime with disposable storage, then close it again; twice:
the first launch records the JVM's AOT cache and the second must load the app's classes from it.
"""
import argparse
import importlib.util
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
MARKER = "APPIMAGE_SMOKE_WINDOW_OK"
spec = importlib.util.spec_from_file_location("appimage_build", HERE / "build.py")
build = importlib.util.module_from_spec(spec)
spec.loader.exec_module(build)
# Its AOT cache checks.
spec = importlib.util.spec_from_file_location("flatpak_smoke_test", HERE.parent / "flatpak/smoke_test.py")
flatpak_smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(flatpak_smoke)


def agent(folder):
    subprocess.run(["javac", "--release", "25", "-d", folder, HERE / "AppImageSmoke.java"], check=True)
    jar = folder / "appimage-smoke.jar"
    with zipfile.ZipFile(jar, "w") as output:
        output.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nPremain-Class: AppImageSmoke\n\n")
        for compiled in folder.glob("*.class"):
            output.write(compiled, compiled.name)
    return jar


def environment(home, jar, wayland):
    inherited = {"PATH", "LANG", "LC_ALL", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS"}
    inherited |= {"WAYLAND_DISPLAY"} if wayland else {"DISPLAY", "XAUTHORITY"}
    env = {name: value for name, value in os.environ.items() if name in inherited}
    env |= {"HOME": str(home), "XDG_CONFIG_HOME": str(home / ".config"), "XDG_DATA_HOME": str(home / ".local/share"),
            "XDG_CACHE_HOME": str(home / ".cache"), "XDG_STATE_HOME": str(home / ".local/state"),
            "XDG_SESSION_TYPE": "wayland" if wayland else "x11",
            "JAVA_TOOL_OPTIONS": f"-javaagent:{jar} -Dskiko.renderApi=SOFTWARE"}
    if ("WAYLAND_DISPLAY" if wayland else "DISPLAY") not in env:
        raise SystemExit("No display for the selected window system")
    return env


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--wayland", action="store_true", help="Use the current Wayland display instead of X11")
    args = parser.parse_args()
    output = ROOT / "desktopApp/build/appimage"
    images = list(output.glob("ViveNotes-*-x86_64.AppImage"))
    if len(images) != 1:
        raise SystemExit("Expected one built AppImage")
    # What an updater reads from the file to find the next release; the runtime prints its own copy.
    update = subprocess.run([str(images[0]), "--appimage-updateinfo"], capture_output=True, text=True, timeout=30)
    if update.returncode or update.stdout.rstrip("\0\n") != build.UPDATE_INFORMATION:
        raise SystemExit(f"The AppImage does not carry its update information: {update.stdout!r} {update.stderr!r}")
    home = output / "test-home"
    if home.exists():
        shutil.rmtree(home)
    # This test checks the UI and SQLite without triggering a Python or model download.
    (home / ".local/share/vivenotes/math_engine").mkdir(parents=True)
    (home / ".local/share/vivenotes/math_engine/removed").write_text("")
    (home / ".config/vivenotes").mkdir(parents=True)
    (home / ".config/vivenotes/ai.properties").write_text("deletedFormulaModels=UniMerNetSmall\n")
    log = output / "smoke-test.log"
    log.unlink(missing_ok=True)
    key = (output / "AppDir/usr/lib/vivenotes/aot-cache.key").read_text().strip()
    with tempfile.TemporaryDirectory(prefix="probe-", dir=output) as folder:
        env = environment(home, agent(Path(folder)), args.wayland)
        launch(images[0], env, home, log, args.wayland, "first launch: records the AOT cache")
        recorded = flatpak_smoke.recorded_cache(home / ".cache/vivenotes/aot", key)
        classes = home / "class-load"
        env["JAVA_TOOL_OPTIONS"] += " " + flatpak_smoke.class_logs(classes)
        launch(images[0], env, home, log, args.wayland, "second launch: maps it")
    flatpak_smoke.check_mapped(home / ".cache/vivenotes/aot", key, recorded, classes)


def launch(image, env, home, log, wayland, title):
    command = [str(image), "--debug"] + ([] if wayland else ["--x11"])
    with log.open("a") as stream:
        stream.write(f"== {title}\n")
        stream.flush()
        start = stream.tell()
        result = subprocess.run(command, env=env, cwd=home, stdout=stream, stderr=subprocess.STDOUT, timeout=90)
    with log.open() as stream:
        stream.seek(start)
        text = stream.read()
    print(f"== {title}\n{text}")
    marker = next((line.split() for line in text.splitlines() if line.startswith(MARKER + " ")), None)
    if result.returncode or not marker or "[app] closed" not in text:
        raise SystemExit("AppImage UI smoke test failed")
    # The JVM's own errors too, such as an AOT cache it cannot use: "[0.01s][error][aot] ...".
    if "Exception" in text or "Error:" in text or re.search(r"\]\[error *\]\[", text):
        raise SystemExit("AppImage reported an error")
    mounts = Path("/proc/self/mounts").read_text().split()
    if marker[2] in mounts:
        raise SystemExit(f"The AppImage runtime left {marker[2]} mounted")


if __name__ == "__main__":
    main()
