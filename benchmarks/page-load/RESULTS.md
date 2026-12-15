# Page and notebook load: results of P1–P5 — 2026-12-14

The "after" of [PLAN.md](PLAN.md). P1–P4 are commit `369c395` on `optimizer`. The benchmark,
fixture, plan and run counts are the same as the before's ([USAGE.md](USAGE.md)). Raw medians
and settings:

| | spelling on | spelling off |
| --- | --- | --- |
| before (`3e36b0a`) | [`results/2026-12-14-page-load-before`](../results/2026-12-14-page-load-before) | [`…-before-spelling-off`](../results/2026-12-14-page-load-before-spelling-off) |
| after (`369c395`) | [`results/2026-12-14-page-load-after`](../results/2026-12-14-page-load-after) | [`…-after-spelling-off`](../results/2026-12-14-page-load-after-spelling-off) |

## In short

- **Pages show sooner.** A first visit to a big page shows 54–66% sooner: the 9,555-stroke page
  takes 0.48 s instead of 1.41 s. Every page visited again shows in 13–35 ms, instead of
  25–1,380 ms, because all 12 pages of the walk now stay decoded.
- **The launch shows the reopened page 0.37 s sooner** (1.91 s → 1.54 s), with text and ink
  together. The window, the workspace and the page text arrive at the same time as before, give
  or take 40 ms.
- **Spelling no longer reads pages again.**
  - A relaunch checks the page 1.6 s sooner, with 28% less CPU and half the memory
    (1,006 → 513 MB).
  - The second walk's spelling checks finish in 31–347 ms instead of up to 8.5 s.
- **CPU and memory.**
  - The whole session (launch plus both walks) uses 47.9 s of CPU instead of 67.0 s.
  - It ends at 1.8 GB resident instead of 2.1 GB.
  - With spelling off it uses 16.7 s instead of 20.8 s, and ends at 968 MB instead of 1,200 MB.
- **The one deliberate cost.** A page never read before gets its spelling marks 1.5 s later
  (P3b), so flipping through pages reads nothing. Each page is read once; later visits and
  relaunches reuse the stored reading.
- **P5, done for the AppImage, the Flatpaks and the Windows MSI:** the JVM's AOT cache, recorded
  on the user's computer by the first launch of each build. Packaged Linux launches then show the
  first page at 0.56 s instead of 1.46 s; on the Windows test VM, at 0.79 s instead of 1.99 s.
  The installers stay the same size, give or take a second 0.9 MB launcher. On Windows, the
  recording launch itself is slow: its window appears after about 9–11 s instead of 1.9 s. See
  [P5](#p5-aot-cache).
- **P6 is not needed**: P1 already brings the largest page to 0.48 s.

## How it was measured

As for the before ([PLAN.md](PLAN.md#how-it-was-measured)): the real app on a private Xvfb
display, with no network and a fresh scratch profile per run. 5 launches with relaunches, plus a
3-launch spelling-off twin, all on the frozen fixture. Values are medians.

**The before was measured again on the same day.** On 2026-12-14 the machine ran about 10%
slower than at the 2026-12-13 baseline. The JVM reached `main()` in ~92 ms instead of ~82 ms,
before any app code runs, and every launch milestone was ~10% later. So the before was captured
again from a git worktree of `3e36b0a`, the parent of `369c395`, which has the same benchmark
code. The before and after JVM start times then match: 93 and 92 ms. Every comparison here uses
those same-day captures. The 2026-12-13 numbers in PLAN.md remain as they were measured.

During all four captures a browser used about one core of the 24, sometimes two for a few
seconds. A short package-manager check also ran once. Nothing else ran.

## Launch (reopening the last page)

| Launch, ms from JVM start | before | after | relaunch before | relaunch after |
| --- | ---: | ---: | ---: | ---: |
| database open, session starting | 577 | 586 | 581 | 585 |
| first frame of the window | 1,014 | 1,042 | 987 | 990 |
| workspace ready (notebook tree) | 1,052 | 1,078 | 1,002 | 1,004 |
| page text in the state | 1,519 | 1,540 | 1,477 | 1,515 |
| page shown (text + ink) | 1,910 | **1,541** | 1,856 | **1,515** |
| first frame with the page | 1,934 | **1,626** | 1,881 | **1,615** |
| spelling checked | 3,563 | 4,765 | 3,310 | **1,735** |
| longest frame until shown | 382 | 378 | 371 | 386 |
| process CPU by the end | 9,540 | 10,090 | 9,240 | **6,630** |
| resident memory, MB | 932 | 1,068 | 1,006 | **513** |

- The page's ink is decoded while the window is built (P4b) and is ready when the text arrives.
  Reading it then makes window construction ~15 ms longer. The rows above "page shown" are
  2–38 ms later than before.
- The first launch checks spelling 1.2 s later. This page was never read with the current
  engine, so it waits 1.5 s first (P3b). The launch's CPU and memory are measured at that check,
  which now comes 1.2 s later. Without spelling, the launch uses 5.6 s of CPU and 507 MB,
  against 5.2 s and 492 MB before.
- The relaunch finds the stored reading, so no recognition runtime starts (P3c). Its CPU and
  memory are those of a launch without spelling.
- With spelling off the launch shows the same gain: page shown 1,924 → 1,499 ms, first frame
  with the page 1,946 → 1,585 ms. The window and the text arrive 7–33 ms sooner.

## Page and section steps

| Step (cycle) | strokes | shown | first frame | spelling checked | CPU, s |
| --- | ---: | ---: | ---: | ---: | ---: |
| c1 page ink-1497 same section | 1,497 | 185 → **86** | 200 → 94 | 693 → 2,230 | 2.2 → 2.0 |
| c1 page ink-2512 back | 2,512 | 38 → 25 | 52 → 37 | 115 → 106 | 0.7 → 0.8 |
| c1 section chapter-3 first page ink-211 | 211 | 106 → 64 | 117 → 122 | 218 → 1,805 | 0.6 → 0.6 |
| c1 page ink-1942 text-12k | 1,942 | 252 → **92** | 263 → 102 | 894 → 2,255 | 1.9 → 3.1 |
| c1 page ink-826 text-11k | 826 | 125 → 71 | 138 → 82 | 364 → 1,893 | 1.7 → 3.3 |
| c1 section other notebook first page empty | 0 | 47 → 32 | 51 → 40 | 63 → 56 | 0.3 → 0.3 |
| c1 page ink-9555 | 9,555 | 1,408 → **476** | 1,415 → 482 | 9,071 → 9,660 | 16.9 → 16.9 |
| c1 section other section first page ink-115 | 115 | 77 → 62 | 83 → 69 | 177 → 1,702 | 0.6 → 0.6 |
| c1 page pictures-3 rich text | 0 | 33 → 13 | 93 → 24 | 109 → 104 | 0.7 → 0.7 |
| c1 section chapter-2 first page ink-578 | 578 | 96 → 81 | 104 → 90 | 407 → 1,841 | 1.2 → 1.2 |
| c1 page ink-901 text-15k | 901 | 114 → 61 | 122 → 68 | 344 → 1,886 | 1.0 → 1.4 |
| c1 section chapter-5 first page ink-686 | 686 | 91 → 63 | 97 → 70 | 237 → 1,840 | 0.6 → 1.0 |
| c1 page ink-2512 | 2,512 | 254 → **17** | 263 → 25 | 1,117 → **85** | 2.9 → 0.8 |
| c2 page ink-1497 same section | 1,497 | 153 → **16** | 158 → 24 | 694 → **54** | 1.8 → 0.3 |
| c2 page ink-2512 back | 2,512 | 25 → 16 | 30 → 23 | 84 → 71 | 0.4 → 0.4 |
| c2 section chapter-3 first page ink-211 | 211 | 44 → 18 | 50 → 27 | 140 → 39 | 0.3 → 0.1 |
| c2 page ink-1942 text-12k | 1,942 | 200 → **15** | 208 → 33 | 865 → **70** | 2.3 → 0.6 |
| c2 page ink-826 text-11k | 826 | 105 → 14 | 112 → 28 | 318 → 52 | 0.9 → 0.5 |
| c2 section other notebook first page empty | 0 | 27 → 16 | 30 → 22 | 42 → 32 | 0.3 → 0.2 |
| c2 page ink-9555 | 9,555 | 1,379 → **35** | 1,383 → 40 | 8,537 → **347** | 15.4 → **1.2** |
| c2 section other section first page ink-115 | 115 | 52 → 16 | 57 → 24 | 140 → 35 | 0.4 → 0.3 |
| c2 page pictures-3 rich text | 0 | 27 → 13 | 36 → 21 | 53 → 41 | 0.3 → 0.3 |
| c2 section chapter-2 first page ink-578 | 578 | 77 → 19 | 83 → 29 | 331 → 42 | 0.7 → 0.6 |
| c2 page ink-901 text-15k | 901 | 102 → 13 | 108 → 24 | 406 → 49 | 0.9 → 0.3 |
| c2 section chapter-5 first page ink-686 | 686 | 81 → 17 | 86 → 23 | 223 → 31 | 0.7 → 0.3 |
| c2 page ink-2512 | 2,512 | 238 → **13** | 242 → 19 | 1,079 → **63** | 2.1 → 0.3 |

Columns as in PLAN.md: ms from the click, before → after, spelling on.

- **First visits (c1).** Spelling marks come ~1.5 s later on pages never read before. That is the
  wait, not slower reading: the first walk's CPU is 31.3 s before and 32.3 s after. A single
  step's CPU moves by 1–2 s between runs, depending on which step background work lands in. For example, ink-1942 uses 3.2, 2.0, 3.1, 2.0 and 3.1 s in the five runs. Compare walk
  totals, not single c1 steps.
- **Second visits (c2).** Every page is still decoded (P2), and spelling uses its stored
  reading (P3a). The second walk's CPU drops from 26.8 s to 5.6 s.
- **End of the walk:** 2,145 MB resident before, 1,795 MB after.

### Spelling off

| Step | shown, before → after |
| --- | ---: |
| c1 page ink-1497 same section | 190 → 87 |
| c1 page ink-1942 text-12k | 260 → 92 |
| c1 page ink-9555 | 1,432 → 484 |
| c2 page ink-1942 text-12k | 197 → 12 |
| c2 page ink-9555 | 1,394 → 28 |

- The display gains match the spelling-on walk.
- The session uses 16.7 s of CPU instead of 20.8 s, because nothing is decoded twice.
- The P2 memory check passes.
  - At the end of the walk the Java heap holds 67 MB more: the 12 kept pages.
  - Resident memory is lower: 968 MB instead of 1,200 MB.
  - The plan allowed up to +200 MB.

## Plan vs result

| Step | Expected | Measured |
| --- | --- | --- |
| P1 parallel decode | 9,555 strokes ~1.38 → ~0.6 s; 1,942 ~240 → ~100 ms; 1,497 ~185 → ~90 ms | 1.41 → 0.48 s; 252 → 92 ms; 185 → 86 ms |
| P2 more decoded pages | every c2 step a hit, ~25–100 ms; 9,555 strokes ~1.37 → ~0.1 s; resident memory +200 MB at most | c2 13–35 ms; 1.38 s → 35 ms; resident memory lower, heap +67 MB |
| P3 keep spelling readings | relaunch: checked ~0.1 s after shown; CPU and memory near the spelling-off launch; c2 9,555-stroke CPU ~14 → ~2.6 s | checked 0.22 s after shown; 6.6 s and 513 MB (spelling-off launch: 5.6 s, 507 MB); 15.4 → 1.2 s |
| P4 ink alongside text | launch shown ~1.76 → ~1.4 s | 1.91 → 1.54 s on the same-day baseline (−0.37 s) |

- At launch, text and ink arrive together, so the first frame draws both for the first time. That frame comes 90 ms after "shown" instead of 24 ms. The page is still fully drawn
  0.31 s sooner.
- P1–P4 were also checked in the real app: launch and relaunch on X11, and on native Wayland
  (JetBrains Runtime on a private headless weston). The reopened page shows its ink, and the
  launch's own load of it is a cache hit.

## P5: AOT cache

First measured on the benchmark, before choosing how to ship it:

- The class and resource folders on the benchmark classpath were packed into jars, as in the
  packaged app: AOT caches only store classes from jars.
- One training launch walked the full plan with `-XX:AOTCacheOutput` (Zulu 27). It wrote a
  114 MB cache.
- 7 launches with `-XX:AOTCache=… -XX:AOTMode=on` alternated with 7 without it. All used the same
  jars, spelling off, and a plan that only reopens the last page.

| Launch, ms from JVM start | no cache | AOT cache |
| --- | ---: | ---: |
| `main()` reached | 87 | 8 |
| database open, session starting | 555 | 202 |
| first frame of the window | 993 | 346 |
| workspace ready | 1,028 | 377 |
| page shown (text + ink) | 1,478 | 535 |
| first frame with the page | 1,563 | 552 |
| longest frame until shown | 369 | 93 |
| process CPU by the end | 5,420 | 3,490 |
| resident memory, MB | 508 | 422 |

Most of the launch is cold-JVM work. With classes loaded, linked and profiled ahead of time,
the reopened page is drawn about 1 s sooner. The longest frame drops from 369 ms to 93 ms.

Shipping it would mean a training run in each packaging job and about 110 MB more in each
package, since a cache only fits the runtime build and jars it was recorded with. Instead the
user's computer records it:

- The launchers (AppImage `AppRun`, both Flatpaks' `vivenotes`) source
  `packaging/flatpak/aot-cache.sh`. The first launch of a build runs with `-XX:AOTCacheOutput`.
  When that session ends, the JVM writes the cache to `$XDG_CACHE_HOME/vivenotes/aot` in the few
  seconds after the window closes. Later launches map it with `-XX:AOTCache` and
  `-XX:+VerifySharedSpaces`.
- The build hashes the JVM, its class library, the jars and the launcher into the cache's key. A
  changed build records a new cache and never maps the old one's classes. The AppImage's mount
  point changes at every launch; the JVM accepts the moved jars.
- The checksum check costs about 15 ms on a 99 MB cache. Without it, a cache damaged on disk
  crashed the JVM at start (seen with a zero-filled cache); with it, the JVM skips the cache.
- A recording still running is never touched. One that ended without a cache is retried at most
  three times. Only the running build's cache is kept.

The real AppDir (JBR 25.0.4.1, X11 on Xvfb, a fresh profile), launched by `AppRun` and closed
once the page was ready. Five launches with the cache alternated with five with
`VIVENOTES_AOT_CACHE=0`; medians:

| Packaged launch, ms from start | no cache | AOT cache |
| --- | ---: | ---: |
| workspace ready | 549 | 427 |
| page loaded | 1,460 | 563 |
| text canvas ready | 1,563 | 593 |
| process CPU by then | 4,600 | 2,070 |
| resident memory, MB | 386 | 337 |

The recording launch itself showed its page at 1,819 ms. Closing it took its window away at once
(185 ms), and the process ended 3.4–3.8 s after the close request, once the 105 MB cache was
written. Each later launch of that build is about 0.9 s faster. The smoke tests of the AppImage
and of the release Flatpak launch the app twice and check that the second launch loads the app's
classes from the cache. Both passed on X11 and on Wayland.

JBR 25.0.4.1 prints four `[warning][aot]` lines when it maps the cache: it rejects its saved
copies of two adapter stubs and makes them at launch. Turning that caching off
(`-XX:-AOTAdapterCaching`) changed nothing measurable, but it is a diagnostic option that a later
JBR may drop, and then the JVM would refuse to start, so the launchers leave it on.

### Windows

The MSI's runtime is jlinked without a `java` command and launched by jpackage's `Vive Notes.exe`,
which reads its options from a fixed `.cfg` file. A shell script like `aot-cache.sh` cannot
decide anything before Java starts, so the app does it at the start of `main`
(`desktop/aot/AotCacheLaunch.kt`):

- `Vive Notes.exe` always passes `-XX:AOTCache` for its build's key. When the cache is missing,
  the JVM prints `[error][aot]` lines that no console shows, and runs without it.
- The app then starts a second launcher, `vivenotes-aot.exe`, and exits. That launcher has no
  shortcut and the same options, except that it records with `-XX:AOTCacheOutput`. The hand-over
  takes about 0.2 s.
- To write the cache, the JVM starts `runtime\bin\java.exe`. The build copies `javaw.exe` there
  under that name, so no console window opens.
- The key, the folder (`%LOCALAPPDATA%\ViveNotes\Cache\aot`), the three-recording limit,
  `VIVENOTES_AOT_CACHE=0` and the clean-up of other builds' caches work as on Linux.

Measured on the Windows 11 test VM (KVM, 10 threads, no graphics card of its own; Oracle JDK
27.0.1 runtime; a profile with one notebook). The app image was launched by `Vive Notes.exe
--debug`, its lines timed from the launch, and closed 2 s after the text canvas was ready. Two
rounds of five launches with the cache alternated with five with `VIVENOTES_AOT_CACHE=0` and the
cache moved away. Medians of 14 cached and 10 uncached launches:

| Windows launch, ms from start | no cache | AOT cache |
| --- | ---: | ---: |
| `main()` reached | 207 | 173 |
| window shown | 1,907 | 707 |
| workspace ready | 879 | 673 |
| page loaded | 1,991 | 789 |
| text canvas ready | 2,155 | 856 |

The recording launch is the cost. Its window appeared after 7.9–11.0 s (page loaded at
11.3–13.2 s) in eight recordings, against 1.9 s without a cache, and its JVM used 16–17 s of CPU
instead of 5–6 s. That is the JVM's record mode on Windows, not the hand-over or the runtime:

- `vivenotes-aot.exe` started directly was as slow.
- So was the same classpath under the full Oracle JDK with its default CDS archive, and under
  Zulu 27 and Temurin 25.
- Giving back the GC threads that record mode takes away (`ParallelGCThreads` 9 → 1) changed
  nothing.
- Record mode spent 1.75 s in a `PopulateDumpSharedSpace` safepoint 2.5 s into the launch, and
  twice the C2 compile time (5.2 s instead of 2.4 s).

On Linux the same mode costs 25–40%. The window of the recording launch closed in about 50 ms
after the close request, and its processes ended 5.0–8.0 s later, once the 95–97 MB cache was
written. Each later launch of the build shows its page about 1.2 s sooner, so the slow first
launch pays for itself after about eight launches of a build.

## Not measured here

As in PLAN.md: closed and cloud notebooks, Windows on real hardware (only the AOT cache was
measured, on the test VM), machines without a usable graphics card,
pen input during loads, and real GPU frame times. The Wayland check was functional, not timed, and
so was the Flatpak's AOT cache: its smoke test proves the cache is recorded and mapped.
