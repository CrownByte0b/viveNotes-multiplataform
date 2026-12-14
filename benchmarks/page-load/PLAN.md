# Page and notebook load: baseline and improvement plan — 2026-12-13

Review of opening pages, sections, notebooks and the launch's last page at `8d0a2e5` (branch
`optimizer`). The numbers are the "before" of a before/after. Re-run the same benchmark after
each change ([USAGE.md](USAGE.md)). Raw medians and settings:
[`results/2026-12-13-page-load-before`](../results/2026-12-13-page-load-before) and its
[`-spelling-off`](../results/2026-12-13-page-load-before-spelling-off) twin.

**Status, 2026-12-14:** P1–P4 are done (`369c395`). Their results are in
[RESULTS.md](RESULTS.md), against a before measured again the same day. P5 is done for the
AppImage and both Flatpaks, with the cache recorded on the user's computer instead of shipped
(below); Windows is not. P6 is not needed.

## In short

1. **Ink decoding runs on one thread.** It costs ~0.1–0.15 ms per stroke, and every page not in
   memory waits for it before it shows: 2,512 strokes ≈ 250 ms, 9,555 ≈ 1.4 s. ByteInk can
   already decode in parallel; the desktop never asks it to.
2. **Only the last two pages keep their decoded ink, and never a dense big page.** Going back to
   anything older decodes it again, so the second walk over the same pages is barely faster than
   the first. The cache's 1M-sample budget is smaller than the 9,555-stroke page, so that page is
   never kept.
3. **At launch, the page's ink waits behind the first workspace frame and the page text.** The
   ~370 ms ink decode starts only after both, though it could run while the window builds.
4. **Spelling reads every opened page in full and keeps nothing.** It is not on the display path:
   with spelling off, pages show just as fast. But it is most of the CPU and memory:
   - The 26-page walk takes 57 s of CPU with spelling and 15.5 s without.
   - The app ends the walk at 2.1 GB resident memory with spelling and 1.2 GB without.
   - One visit to the 9,555-stroke page burns 14–17 s of CPU, with the graphics card doing
     inference.
   - A relaunch on the same page reads it again in full.
   - Every launch, and every visit after 8 other pages, starts over: the stored readings from
     before the Dec 12 engine bump (`ink-lines/1`) are all ignored, and spelling never stores its
     own.
5. **The first workspace frame takes ~350 ms**, mostly cold JVM (class loading and linking).

Notebook and section switching itself is fast: listing a section's pages takes 11–17 ms. What
the user waits for after a section click is that section's first page, which is findings 1–4.

## How it was measured

- The real app, in process, on a private Xvfb display (software Skia), with no network and a
  fresh scratch profile per run.
- Production profile layout, with the frozen copy of `devdb`: 74 pages, 39.6k strokes,
  pictures, typed text.
- Recognition runs on the graphics card, as configured in that profile (RTX 4080 SUPER).
- Clicks are simulated through the session exactly as the UI does it.
- 5 launches. Each launch reopens a 2,512-stroke page, then walks 13 page and section steps
  twice, then the app is launched again on the same profile (relaunch).
- The spelling-off twin: 3 launches, same walk.
- Machine: Ryzen 9 7900X (24 threads), Zulu 27+35, Fedora 44.
- Timings agree within 1–3% between runs; resident memory varies more (±10%). Values below are
  medians.

### Launch (reopening the last page)

| Launch, ms from JVM start | spelling on | spelling off |
| --- | ---: | ---: |
| database open, session starting | 530 | 544 |
| first frame of the window | 920 | 935 |
| workspace ready (notebook tree) | 957 | 972 |
| page text in the state | 1,393 | 1,400 |
| page shown (text + ink) | 1,760 | 1,766 |
| first frame with the page | 1,784 | 1,784 |
| spelling checked | 3,294 | — |
| longest frame until shown | 349 | 341 |
| process CPU by the end | 9,180 | 4,910 |
| resident memory, MB | 1,064 | 483 |

### Relaunch on the same profile, after the walk

| Relaunch on the same profile, ms from JVM start | spelling on |
| --- | ---: |
| database open, session starting | 538 |
| first frame of the window | 900 |
| workspace ready (notebook tree) | 913 |
| page text in the state | 1,357 |
| page shown (text + ink) | 1,719 |
| first frame with the page | 1,742 |
| spelling checked | 2,959 |
| longest frame until shown | 358 |
| process CPU by the end | 8,590 |
| resident memory, MB | 998 |

The relaunch reads the launch page's handwriting again in full (170 regions, ~1.25 s): nothing from the first session is reused.

### Page and section steps

| Step (cycle) | strokes | text | shown | first frame | spelling checked | CPU, s (off) | resident MB (off) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| c1 page ink-1497 same section | 1,497 | 22 | 185 | 196 | 657 | 2.2 (0.7) | 1,220 (505) |
| c1 page ink-2512 back | 2,512 | 18 | 35 | 41 | 95 | 0.7 (0.5) | 1,230 (520) |
| c1 section chapter-3 first page ink-211 | 211 | 39 | 98 | 109 | 246 | 0.5 (0.5) | 1,237 (557) |
| c1 page ink-1942 text-12k | 1,942 | 21 | 242 | 253 | 889 | 1.9 (0.7) | 1,303 (581) |
| c1 page ink-826 text-11k | 826 | 17 | 125 | 133 | 365 | 1.8 (0.7) | 1,348 (602) |
| c1 section other notebook first page empty | 0 | 28 | 39 | 43 | 50 | 0.9 (0.3) | 1,350 (604) |
| c1 page ink-9555 | 9,555 | 14 | 1,382 | 1,388 | 7,860 | 16.8 (1.8) | 1,633 (755) |
| c1 section other section first page ink-115 | 115 | 28 | 71 | 77 | 157 | 0.6 (0.4) | 1,636 (762) |
| c1 page pictures-3 rich text | 0 | 13 | 29 | 86 | 104 | 0.7 (0.7) | 1,661 (827) |
| c1 section chapter-2 first page ink-578 | 578 | 30 | 96 | 103 | 393 | 1.2 (0.5) | 1,686 (840) |
| c1 page ink-901 text-15k | 901 | 16 | 110 | 117 | 331 | 0.9 (0.6) | 1,712 (875) |
| c1 section chapter-5 first page ink-686 | 686 | 18 | 88 | 93 | 222 | 0.6 (0.3) | 1,725 (891) |
| c1 page ink-2512 | 2,512 | 11 | 251 | 256 | 1,123 | 2.5 (0.6) | 1,773 (929) |
| c2 page ink-1497 same section | 1,497 | 11 | 148 | 153 | 607 | 1.6 (0.7) | 1,789 (966) |
| c2 page ink-2512 back | 2,512 | 11 | 24 | 29 | 80 | 0.4 (0.2) | 1,790 (970) |
| c2 section chapter-3 first page ink-211 | 211 | 16 | 41 | 48 | 173 | 0.4 (0.1) | 1,801 (975) |
| c2 page ink-1942 text-12k | 1,942 | 12 | 198 | 206 | 816 | 2.7 (0.6) | 1,823 (1,007) |
| c2 page ink-826 text-11k | 826 | 12 | 102 | 109 | 295 | 1.2 (0.5) | 1,855 (1,026) |
| c2 section other notebook first page empty | 0 | 15 | 25 | 28 | 37 | 0.3 (0.2) | 1,855 (1,029) |
| c2 page ink-9555 | 9,555 | 12 | 1,368 | 1,373 | 7,603 | 14.3 (2.6) | 2,068 (1,169) |
| c2 section other section first page ink-115 | 115 | 14 | 50 | 54 | 132 | 0.4 (0.3) | 2,068 (1,169) |
| c2 page pictures-3 rich text | 0 | 11 | 24 | 32 | 50 | 0.3 (0.3) | 2,068 (1,170) |
| c2 section chapter-2 first page ink-578 | 578 | 19 | 79 | 86 | 334 | 0.7 (0.5) | 2,073 (1,174) |
| c2 page ink-901 text-15k | 901 | 10 | 98 | 104 | 419 | 0.8 (0.4) | 2,072 (1,175) |
| c2 section chapter-5 first page ink-686 | 686 | 14 | 81 | 85 | 210 | 0.7 (0.1) | 2,073 (1,176) |
| c2 page ink-2512 | 2,512 | 10 | 244 | 248 | 1,077 | 2.1 (0.5) | 2,095 (1,176) |

Step names: `c1`/`c2` = first/second time through the walk; `ink-N` = N strokes; `text-Nk` =
typed text of N thousand characters. "text" = page text in the state, "shown" = text and ink
in the state, "first frame" = the first frame drawn after that, all in ms from the click. CPU is
the whole process during the step, all threads. Values in parentheses come from the
spelling-off twin.

## Where the time goes

### 1. Single-threaded stroke decoding (every uncached page open)

- **Evidence.** In a JFR profile of the walk, 82% of the ink-loading thread time is
  `StrokeNative.createWithBrushAndInputs` under `ViveInkCodec.decode`: androidx.ink building each
  stroke's mesh.
- **Cause.** `InkPageReader.read`
  (`shared/src/jvmMain/kotlin/com/vivenotes/ink/InkPageReader.kt:16`) calls `ViveInkPage.load`
  without an `executor`. ByteInk decodes in chunks of 512 strokes, up to 4 at once, when it is
  given one (`byteink-kit/.../ViveInkPage.kt:145`), as Android does. ByteInk's own test
  (`decodingOnAnExecutorGivesTheSamePage`) checks that the parallel result has the same strokes
  and bounds as the sequential one.
- **Not the cause.** Scene building for both palettes (~60 ms sampled over the whole walk), the
  storage read and the page text (10–22 ms) are all small.

### 2. Two decoded pages in memory

- **Cause.** `LoadedInkCache(maxPages = 2)`
  (`shared/src/jvmMain/kotlin/com/vivenotes/data/LoadedInkCache.kt:80`). Its other budgets are
  80k rows, 32 MB stored ink, 1M input samples and 120k projections.
- **Evidence.** The A→B→A return shows the cache at work: the 2,512-stroke page shows in ~35 ms
  instead of ~250 ms. Every page visited 3+ pages ago is decoded again: `c2` ≈ `c1`.
- **The sample budget is smaller than one dense real page.** A page is kept only if it fits the
  budgets on its own (`LoadedInkCache.kt:144-145`). The 9,555-stroke page holds 1.22M input
  samples (~127 per stroke), so it is never kept, not even for an A→B→A return. The walk's 12
  pages hold 18.8k strokes and 1.9M samples in total. The October 40,000-stroke benchmark page
  fitted because its synthetic strokes had few samples.

### 3. Launch: text, then ink, after the first frame

- **Cause.** `WorkspaceSession.load`
  (`shared/src/commonMain/kotlin/com/vivenotes/workspace/WorkspaceSession.kt:1014-1066`) runs in
  the ordered queue on the UI dispatcher. It waits for the page text's first emission, accepts
  it, and only then calls `loadInk`.
- **Launch timeline.** The workspace is ready at ~957 ms. The first workspace frame holds the UI
  thread ~349 ms. The text is accepted at ~1,393 ms. Ink decoding starts only then and is shown
  at ~1,760 ms. The ~370 ms decode could have run during the first frame.

### 4. Spelling re-reads unchanged pages

- **When it reads.** `DesktopInkSpelling`
  (`shared/src/jvmMain/kotlin/com/vivenotes/spelling/DesktopInkSpelling.kt:120-137`) reads the open
  page as soon as its ink is shown.
- **What it starts from.** Its own 8-page memory, or Search's stored reading when that has the
  current engine (`…/ink-lines/2`) and layout hash.
- **Why the stored readings don't help.**
  - All 35 stored readings in this profile are `…/ink-lines/1`, from before the Dec 12 bump.
  - Search writes readings only while a search runs
    (`shared/src/jvmMain/kotlin/com/vivenotes/search/DesktopContentSearch.kt:181-183`).
  - Spelling never writes `ink_text`, by design (`memory/spelling.md`).
  - So every relaunch, and every revisit after 8 other pages, reads the page in full again: up to
    1,789 regions and 6.4 s for the 9,555-stroke page.
- **Extra costs of each read.**
  - Line images rebuild every stroke's mesh at a normalized width
    (`shared/src/jvmMain/kotlin/com/vivenotes/ai/HandwritingRecognition.kt:411-414`,
    `stroke.copy(brush)`). That is a second full mesh build per read: ~1.6 s sampled over the
    walk.
  - Every read computes SHA-256 fingerprints of every stroke's inputs.
- **At launch.** The launch page's read takes ~1.25 s, starting right after the page shows. About
  0.3 s of it registers the GPU runtime and opens the recognition sessions. The launch then ends
  with twice the CPU and resident memory of a spelling-off launch: 9.2 s vs 4.9 s, and 1.06 GB vs
  0.48 GB. This brings back the recognition start-up that the October lazy-ONNX work had moved
  out of launch.
- **On machines without a usable graphics card** this inference runs on the CPU and competes
  with the next page's decode. That case was not measured here.

### 5. Cold JVM in the first frame

- **Evidence.** In the ~480 ms between the window attaching and the page text, JFR's Java
  samples account for only ~140 ms of UI-thread work, though one frame alone took ~335 ms in
  that run. ~12.6k classes have loaded 2.2 s after JVM start.
- **Cause.** The packaged app uses no class-data sharing or AOT cache:
  `desktopApp/build.gradle.kts` passes none.

## Plan

Each step is independent, has its own tests, and is measured on its own (`capture --label
after-pN --runs 5 --relaunch`, then `compare` with `before`). Order: P1 and P2 first, because
they are small and give the largest display gain. Then P3, the largest CPU and memory gain. Then
P4 for launch. P5 and P6 only if still needed.

### P1 — decode ink in parallel (small, app-only, no ByteInk release)

- **Change.** `InkPageReader.read` passes an executor to `ViveInkPage.load`. Use a dedicated
  daemon pool of `min(4, cores - 1)` threads (`vivenotes-ink-decode`), not
  `Dispatchers.Default`. `load` blocks its caller in `join()` while chunks run, so sharing the
  Default pool could starve it on 2–4 core machines.
- **Expect.** "Shown" for pages over 512 strokes:

  | Page | Now | Expected |
  | --- | ---: | ---: |
  | 9,555 strokes | ~1.38 s | ~0.6 s |
  | 2,512 strokes | ~250 ms | ~130 ms |
  | 1,942 strokes | ~240 ms | ~100 ms |
  | 1,497 strokes | ~185 ms | ~90 ms |

  The estimate uses the 82% decode share and 512-stroke chunks, 4 at once. Pages under 512
  strokes are unchanged. Launch "shown" drops by roughly the same as the 2,512-stroke page.
- **Tests.**
  - `InkPageReader` parallel result equals sequential on a page with erases and moves: ids, draw
    order, operations, unreadable ids.
  - An unreadable row stays unreadable.
  - The existing `LoadedInkCache` and ink tests still pass.
- **Later, only if asked.** A smaller chunk or more jobs is a ByteInk change and needs a release.

### P2 — keep more decoded pages (small)

- **Change.** `LoadedInkCache` defaults: `maxPages` from 2 to 12, and `maxSamples` from 1M to
  4M, so a dense real page can be kept at all. The other budgets stay as they are.
- **Expect.**
  - The walk's 12 pages (1.9M samples) all fit, so every `c2` step becomes a cache hit: ~25–100 ms
    instead of a full decode. For example, the 9,555-stroke page goes from ~1.37 s to ~0.1 s.
  - The A→B→A return to that page becomes a hit too.
- **Watch.** `residentMb`: 1.18 GB at the end of the spelling-off walk today. If the end-of-walk
  value grows by more than ~200 MB, lower the page count or the sample budget.
- **Tests.**
  - 12 pages are kept.
  - A page with 1.2M samples is kept.
  - The row and sample budgets evict before the page count does.
  - A changed stored row still forces a reload.

### P3 — stop re-reading unchanged pages for spelling (medium)

- **a. Store the open page's reading as the page's reading.** Write it to `ink_text` with engine
  `SearchInkIndex.ENGINE` and the page's layout hash, through
  `NotesRepository.saveInkText(row, generation)`: the generation-guarded write Search already
  uses. Take the generation when the read ink was loaded, so an edit made during the read
  refuses the write.
  - Store `Read` and `Empty` readings, never `Failed`.
  - This reverses the port's "never writes `ink_text`" choice. The default is to write, because
    then Search also finds every page that was opened.
- **b. Wait 1.5 s before reading a page that has no stored or recent reading.** This is the
  existing `settle`. Flipping through unread pages then reads nothing, and a page read before
  still gets its marks at once.
- **c. No recognition at launch for a page already read.** With (a), a relaunch on a page read
  before needs no recognition. The GPU runtime and recognition sessions then open only when
  there is unread ink, which restores the October launch.
- **d. Optional, lowest priority.** Draw line images from the already-decoded strokes instead of
  rebuilding meshes. Only do it with an accuracy check against today's readings (Android
  parity).
- **Expect.**
  - Relaunch: spelling checked ~0.1 s after the page shows instead of ~1.24 s. Launch CPU and
    resident memory near the spelling-off launch: ~4.9 s and ~0.5 GB instead of 8.6 s and
    1.0 GB.
  - `c2` steps: CPU near spelling-off. For example, the 9,555-stroke page goes from ~14 s to
    ~2.6 s.
  - The first-ever read of a page costs the same and starts 1.5 s later, deliberately. After the
    `ink-lines/2` bump every page needs one such read, once.
  - `settledMs` stops at the spelling check, so it moves with the new timing. Judge display by
    "shown" and "first frame".
- **Tests.** `DesktopInkSpelling` with a counting fake engine:
  - a finished reading is stored;
  - a new instance (a restart) on the same page calls the engine 0 times;
  - an edit during the read leaves the row unwritten;
  - leaving an unread page within 1.5 s calls the engine 0 times;
  - a page with a stored reading is checked without the 1.5 s wait;
  - Search returns a hit from a stored spelling reading.

### P4 — launch: ink alongside the text, during the first frame (medium)

- **a. Read the ink concurrently with the text.** `WorkspaceSession.load` starts
  `inkSource.loadInk(pageId)` alongside the text observation, accepts the text, then awaits the
  ink. Keep the ordered queue and the token checks.
- **b. Warm the cache at launch.** Load the last page's ink into `LoadedInkCache` as soon as the
  database is open, off the UI thread, before the window composes. The session's `loadInk` then
  hits the cache.
- **Expect.**
  - Launch "shown": ~1.76 s → ~1.4 s, because the decode hides under the ~350 ms first frame.
  - Page steps: −10–20 ms, because the text read overlaps the decode.
- **Tests.** `WorkspaceSession`:
  - ink is accepted only after the text;
  - leaving the page during either read drops both;
  - a text failure accepts no ink;
  - an ink failure shows the page with today's error;
  - the launch warm-up registers as a cache hit.
- **Verify.** Fresh launches in the real app on X11 and Wayland.

### P5 — JVM start-up: AOT cache for the packaged app (larger, separate)

- **Change.** A JDK 25+ AOT cache: `-XX:AOTCacheOutput` from a training run at packaging,
  `-XX:AOTCache` at launch. Needed for AppImage, Flatpak and Windows.
- **Constraints.** The cache must match the bundled runtime and classpath exactly. JBR on native
  Wayland is a different runtime and needs its own cache.
- **Expect.** The ~530 ms before the database opens and much of the ~350 ms first frame are cold
  JVM. Measure the gain before committing to it.
- **Done differently (2026-12-14).** Shipping the cache would add about 110 MB to each package, so
  the first launch of each build records it on the user's computer and later launches map it
  (`packaging/flatpak/aot-cache.sh`, sourced by the AppImage's and both Flatpaks' launchers).
  Windows is not done. Results: [RESULTS.md](RESULTS.md#p5-aot-cache).

### P6 — stream big pages without moves (only if P1 is not enough)

- **Change.** `ViveInkPage.load(onPartial)`, as Android does: show the first chunks while the
  rest decode.
- **Cost.** The session and canvas must accept a partial page, and editing waits until the page
  is complete.

## Not measured here

- Opening a closed notebook or a cloud notebook.
- The native Wayland (JBR) path and Windows.
- GPU-less machines, where spelling inference runs on the CPU.
- Pen or touch input during loads.
- Real GPU frame times: Xvfb renders in software. Compare frame times only between captures on
  the same display.
