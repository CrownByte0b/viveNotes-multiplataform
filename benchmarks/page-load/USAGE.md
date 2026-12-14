# Page and notebook load benchmark

Opens the real desktop app in-process on a private X display, then times what a user waits
for: the launch reopening the last page, and clicks on pages and sections. No frame is
requested and no input is synthesized. The probe changes the selection the same way a click
does (`WorkspaceState.selectPage` / `selectSection` through the session) and watches session
state, debug events and frames.

- Probe: `desktopApp/src/test/kotlin/com/vivenotes/desktop/performance/PageLoadProbe.kt`. It is a
  `main`, not a test; its pure rules are covered by `PageLoadProbeTest`.
- Runner: `run.py` (Python 3.11+, standard library only). Its tests:
  `cd benchmarks/page-load && python3 -m unittest test_run`.

## Safety

Every run gets a new profile under `build/perf-load/runs/` and ABSOLUTE `XDG_DATA_HOME`,
`XDG_CONFIG_HOME` and `XDG_CACHE_HOME`. `AppDirectories` ignores relative ones and would open
the real profile in `~/.local/share/vivenotes`. The probe refuses to start unless all three app
directories resolve inside its bench root. Each run also has:

- no network (`bwrap --unshare-net`), so sync and update checks fail fast;
- no session bus (`DBUS_SESSION_BUS_ADDRESS=disabled:`);
- a private `XDG_RUNTIME_DIR`;
- `DISPLAY` set to a private X server (default `:147`), with `WAYLAND_DISPLAY` unset.

## Fixture

`run.py fixture` freezes `devdb` once into `build/perf-load/fixture`:

- a `sqlite3 .backup` of `notes.db`;
- copies of the attachments and of `config/*.properties`;
- hard links to the installed recognition models.

The before and after captures must use the same frozen fixture. Both refuse to compare
otherwise, because they check the fixture's notes.db hash and the plan's hash. The fixture is the
user's own notes, and its `plan.json` names their pages, so both stay in `build/`. Never commit
them. `./gradlew clean` does not remove the root `build/` folder.

Each run's profile starts from the fixture with:

- a database backup dated "now", so launch skips the once-a-day `VACUUM INTO`, as every launch
  but the day's first does;
- `math_engine/removed`, so there is no Python runtime;
- `last-page.properties` set to the plan's `launchPage`;
- `spelling.properties` with `enabled=false`, only when `--spelling off` is given.

Recognition settings (`ai.properties`) come from the fixture. On this machine, spelling reads
pages on the graphics card.

## Plan

`build/perf-load/fixture/plan.json`:

```json
{
  "launchPage": {"label": "ink-2512", "sectionId": "<section id>", "pageId": "<page id>"},
  "cycles": 2, "quietMillis": 500, "settleTimeoutMillis": 60000,
  "steps": [
    {"kind": "page", "label": "ink-1497 same section", "id": "<page id>"},
    {"kind": "section", "label": "chapter-3 first page ink-211", "id": "<section id>"}
  ]
}
```

- Labels describe the page: stroke count, typed text, pictures. They never contain titles.
- A `page` step must name a page whose section is already listed. A `section` step opens that
  section's first page.
- The steps run `cycles` times in a row. Cycle 2 shows what the in-memory caches keep.

## Running

```sh
Xvfb :147 -screen 0 1920x1200x24 -nolisten tcp &      # once, private display
python3 benchmarks/page-load/run.py fixture            # once
python3 benchmarks/page-load/run.py capture --label before --runs 5 --relaunch
# ... change the code ...
python3 benchmarks/page-load/run.py capture --label after --runs 5 --relaunch
python3 benchmarks/page-load/run.py compare build/perf-load/captures/before build/perf-load/captures/after
python3 benchmarks/page-load/run.py publish build/perf-load/captures/after benchmarks/results/<date>-page-load-after
```

Capture the before and the after on the same day. The machine's speed drifts: on 2026-12-14
the JVM reached `main()` 10% later than the day before, with no code change. To capture an
earlier commit's before again, use a worktree next to the repository. There, the build finds
the OneNote converter at the same `../converter/vive-converter`:

```sh
git worktree add --detach ../vive-before <base-commit>
mkdir -p ../vive-before/build/perf-load && cp -al build/perf-load/fixture ../vive-before/build/perf-load/
(cd ../vive-before && python3 benchmarks/page-load/run.py capture --label before --runs 5 --relaunch)
python3 benchmarks/page-load/run.py compare ../vive-before/build/perf-load/captures/before build/perf-load/captures/after
git worktree remove ../vive-before
```

Other options:

- `--spelling off`: the same workload with spelling switched off. Compare it only with another
  `--spelling off` capture.
- `--jvm-arg=-XX:StartFlightRecording=filename=<abs>.jfr,settings=profile`: adds a JFR profile.
  Use it only in separate captures, because it slows the app.
- `--relaunch`: after each run's walk, launches the app again on the same profile, on the same
  page, and times that launch too (`relaunch` in the summary). This is the everyday launch:
  whatever the first session kept, such as stored readings, is there. The baseline uses it.
- `--keep-profiles`: keeps each run's scratch profile.

`capture` builds the app and probe classes, without the configuration cache. The probe runs on
the app's runtime classpath plus its own classes only. `kotlinx-coroutines-test` would replace
the Swing dispatcher.

## What is measured

Launch times are in ms from JVM start. Step times are in ms from the click.

| Metric | Meaning |
| --- | --- |
| `workspaceReadyMs` | `[session] workspace ready` (launch only) |
| `pagesListedMs` | the clicked section's pages are in the state (section steps) |
| `docLoadedMs` | the page's typed content is in the state |
| `inkReadyMs` | the page is shown: content loaded and its ink accepted |
| `firstInkFrameMs` | end of the first frame that began after `inkReadyMs` |
| `settledMs` | end of the frame burst after `inkReadyMs`; the burst ends at the first gap of at least `quietMillis`, or at the spelling check when that comes first |
| `spellingCheckedMs` | `[spelling] checked:`, the open page's handwriting was read and checked |
| `processCpuMs` | process CPU over the whole step, all threads (recognition included) |
| `maxFrameMs` | longest frame callback up to `settledMs` |
| `residentMb` | process resident memory at the end of the step |

`inkReadyMs` and `firstInkFrameMs` are the page-display metrics. `settledMs` stops at the
spelling check, so it moves whenever spelling's timing moves, even if display does not. Compare it
only between captures whose spelling timing did not change.

Frame times come from wrapping each Skia layer's render delegate. On Xvfb, Skia renders in
software. Compare frame times only with another capture on the same display, never with GPU
rendering on a desktop.
