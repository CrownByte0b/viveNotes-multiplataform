# Flathub source build

The new-pr

```bash

cp -r net.vivenotes.ViveNotes.yml flathub.json vivenotes maven-sources.json patches/ ~/repos/flathub/

```

`net.vivenotes.ViveNotes.yml` builds Vive Notes for Flathub from source, offline, on Freedesktop
26.08, for x86_64 and aarch64 (`flathub.json`). `packaging/flatpak/` remains the local x86_64
bundle (prebuilt JBR and uv); its desktop entry, MetaInfo, icon and licence notices are reused here.

| Module        | Built from                                                      | Notes                                                                                                                                                                                                                                                                                                                                                            |
| ------------- | --------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `jbr`         | JetBrains Runtime `jbr-release-25.0.4.1b635.75`                 | Same flags as JetBrains' `mkimages_x64.sh`/`mkimages_aarch64.sh` "jbr" bundle (they differ only in output directory, fixed here by `--with-conf-name=release`); boot JDK from the openjdk25 extension. Keeps native Wayland.                                                                                                                                     |
| `math-python` | sympy 1.14.0, mpmath 1.3.0, antlr4 4.11.1 wheels from `uv.lock` | A venv of the runtime's Python 3.14. The app runs it through `-Dvivenotes.mathPython`; nothing is downloaded at runtime.                                                                                                                                                                                                                                         |
| `libink`      | google/ink at ByteInk's pin, abseil, protobuf, zlib, libtess2   | ByteInk's `native/cmake` build with its `native/patches`; see ByteInk's `memory/cmake-build.md`.                                                                                                                                                                                                                                                                 |
| `vivenotes`   | ViveNotes v1.2.5 and ByteInk v0.2.2 (composite build)           | Gradle 9.9.4 `--offline` on the openjdk extension's JDK 27, with every Maven artifact from `maven-sources.json`. ByteInk bundles `linux-x86_64` or `linux-arm64` (`BYTEINK_PLATFORM`). OneNote import packages the vive-converter v1.1.2 JNI library for the build's architecture and the licence from the same tag. |

The manual Flathub workflow builds the tag and commit in the manifest. When updating the app,
read the tagged release's `.github/workflows/flatpak.yml` for the ByteInk version and
`.github/actions/one-note-converter/action.yml` for the converter commit. Match both ByteInk
sources and `-PbyteinkVersion`, the converter sources and archives, and the release's Gradle
wrapper URL and checksum. `-PbyteinkWasm=true` exposes the model variants Kotlin checks while
configuring the shared module. Only the desktop build runs.

The manifest includes the public desktop OAuth client ID. The client secret stays on the sync
server, which exchanges the sign-in code.

`install.py` also installs `packaging/flatpak/aot-cache.sh` with this build's key, for the JVM's
start-up cache that the launcher records and maps (see `packaging/flatpak/BUILDING.md`).

## Build and test locally

```sh
python3 -B packaging/flathub/test_flathub.py
python3 -B packaging/flathub/test_generate_maven_sources.py
python3 -B packaging/flathub/build_local.py --bundle
xvfb-run -a python3 -B packaging/flathub/smoke_test.py
WAYLAND_DISPLAY=<nested compositor> python3 -B packaging/flathub/smoke_test.py --wayland
```

`build_local.py` packs both working trees (tracked and new, non-ignored files) in place of the
manifest's git sources, fills the client id from `local.properties`, and builds with
org.flatpak.Builder into `build/flathub-dev/`. JBR takes the longest; finished modules are cached.

## Regenerate `maven-sources.json`

After changing pins, dependencies or the Gradle command, run the `vivenotes` module's Gradle
command once online with an empty Gradle home on **each** architecture (natively or in the
aarch64 SDK under qemu-user binfmt), without `--offline` and the offline init script. Then list
what the builds downloaded. Files only one architecture fetched get `only-arches`. In v1.2.5
both builds use the same Maven artifacts, including Skiko's combined runtime.

```sh
python3 -B packaging/flathub/generate_maven_sources.py \
  x86_64=<x86_64 Gradle home> aarch64=<aarch64 Gradle home> > packaging/flathub/maven-sources.json
```

A Gradle home on the host needs a JDK 27 for the daemon (`org.gradle.java.installations.paths` in
its `gradle.properties`).
