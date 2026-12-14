# Linux AppImage packaging

A single-file Linux x86_64 package, `ViveNotes-<version>-x86_64.AppImage`, with the same
checksum-verified JBR 25 and uv as the Flatpak (`packaging/flatpak/build.py` pins both). It runs
on the host, not in a sandbox: notes live in the usual XDG directories, file dialogs use the host
GTK, and the window class is the app's own `vivenotes` (the desktop entry's `StartupWMClass`).

## Build and test

Install Python 3.12+, the project's build JDK 27, `squashfs-tools` 4.4+, `appstreamcli`,
`desktop-file-validate`, and FUSE 3 (`fusermount3`) to run the result. ByteInk must resolve through
local Maven or authenticated GitHub Packages, as for normal desktop builds.

```sh
xvfb-run -a ./gradlew lint :shared:jvmTest :desktopApp:test --continue
python3 -B packaging/appimage/build.py
xvfb-run -a python3 -B packaging/appimage/smoke_test.py
```

`build.py` stages `desktopApp/build/appimage/AppDir` (Gradle's `:desktopApp:stageAppImage` jars,
JBR, uv, `AppRun`, desktop entry, icons, MetaInfo and licence notices). It then writes the pinned
[type 2 runtime](https://github.com/AppImage/type2-runtime), with the update information below in
its `.upd_info` section, followed by a root-owned, xattr-free
zstd SquashFS of that directory. This is the image `appimagetool -u` would produce, without running a
downloaded tool. A `.sha256` file is written next to it. `--jbr-archive`, `--uv-archive` and
`--runtime-file` take local copies of the pinned downloads, which are still checksum verified.
`--version` and `SOURCE_DATE_EPOCH` behave as for the Flatpak. `--stage-only` stops after the AppDir.

The smoke test runs the real image through its runtime with a disposable `test-home`, kept offline
by the same seeded math/model markers as the Flatpak smoke test. A Java agent compiled from
`AppImageSmoke.java` and attached through `JAVA_TOOL_OPTIONS` checks the bundled JBR and uv, the
window class and the database, then closes the window. The agent is never packaged. It launches
twice: the first launch must leave a finished start-up cache, and the second must load the app's
classes from it (`-Xlog:class+load`). Pass `--wayland` to use the current `WAYLAND_DISPLAY` (point
it at a disposable nested compositor) instead of X11.

The GitHub **Linux AppImage** workflow runs manually and on `v*` tags: JVM tests, lint, build, the
X11 smoke test, then an Actions artifact with the AppImage and its checksum. **Attach release
artifacts** copies both into a manually saved release draft, as it does for the MSI and Flatpak.

## Start-up cache

The first launch of each build records which classes the app loads, and when that session ends
the JVM writes an ahead-of-time cache of them (JDK 25; about 100 MB, written in the few seconds
after the window closes) to `$XDG_CACHE_HOME/vivenotes/aot` (`~/.cache/vivenotes/aot`). Later
launches of that build map it: on a fresh profile the first page showed after 0.56 s instead of
1.46 s, with less than half the CPU. Nothing of it ships in the image. `AppRun` sources
`usr/lib/vivenotes/aot-cache.sh` (`packaging/flatpak/aot-cache.sh`, shared with both Flatpaks),
which names the cache after `usr/lib/vivenotes/aot-cache.key`: `build.py` hashes the JVM, its
class library, the jars and `AppRun` into it. The cache therefore belongs to the build, not to the
image's mount point, which changes at every launch, and a new build records again. Only the
running build's cache is kept, and three recordings that end without one (a full disk, a session
always cut short) stop the attempts for that build. `VIVENOTES_AOT_CACHE=0` turns it off; deleting
the folder starts over.

JBR 25.0.4.1 prints four `[warning][aot]` lines on each launch that maps the cache ("Failed to link
AdapterHandlerEntry"). It rejects its saved copies of two adapter stubs and makes those at launch,
as it does without a cache.

## Updates

The image carries the update information
`gh-releases-zsync|CrownByte0b|viveNotes-multiplataform|latest|ViveNotes-*-x86_64.AppImage.zsync`
(`UPDATE_INFORMATION` in `build.py`; print it with `--appimage-updateinfo`, which the smoke test
checks). AppImageUpdate and other tools that follow the AppImage update specification read it,
look in the newest published GitHub release for the asset matching that name, and download only
the blocks that differ from the image they already have.

That asset is `ViveNotes-<version>-x86_64.AppImage.zsync`. **Attach release artifacts** generates
it with `zsyncmake` from the tested image and uploads it beside the image, so a release published
without running that workflow offers these tools nothing to update to. There is no signature yet.

The app updates itself too. Run from an AppImage (`APPIMAGE` set and its JVM inside `APPDIR`) with
a release version, it asks GitHub's latest release a few seconds after it opens, and Settings ▸
About shows the result and checks again on request; the dialog, **Later** and **Skip this version**
work as on Windows. Installing reads the release's `.sha256` and `.zsync`, rebuilds the new image
from the running one plus HTTP range requests for the blocks that changed (a day of code changes
fetched 6.5 of 316 MB), checks the whole file against both, then saves and closes the notes. The
new image replaces the old one by a rename in the same folder: an image still named
`ViveNotes-<version>-x86_64.AppImage` takes the new release's name and the old file is removed;
a renamed one (as AppImage managers do) is replaced at its own path. A shell script waits for the
old process to end and opens the new image with the same `--x11`/`--debug` options; its output is
`reopen-appimage.log` in the app's cache `updates` folder. A folder the user cannot write to is
reported instead of downloading. Without a `.zsync` asset, or when the server will not serve
ranges or the result does not verify, the whole image is downloaded.

To test end to end, serve a release object shaped like GitHub's API from this computer, with the
image, its checksum and `zsyncmake` output, and start the older image with `VIVENOTES_UPDATE_FEED`
pointing at it (plain HTTP only to `localhost`/`127.x`/`[::1]`).
