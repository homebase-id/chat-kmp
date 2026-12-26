# Performance: how we measure, what we found, what we tried

The record of performance work, so the same ground isn't covered twice. Every entry has a
date, a commit, the platform, and numbers. Record failed ideas too: knowing why something
didn't help is worth as much as a win.

## How to measure

### DB benchmark (desktop JVM, headless)

```bash
DB_BENCH=1 ./gradlew :homebase-api:jvmTest --tests '*DbPerfBench*' --rerun -q
# DB_BENCH_ITERATIONS=100 for tighter numbers
# DB_BENCH_DRIVER=legacy runs SQLDelight's connection-per-statement driver for an A/B
```

- `ChatDbFixture` builds a synthetic SQLCipher database through the production sync upsert
  path (`performBaseUpsert`): 150 conversations, 57K messages spread Zipf-style (largest
  ~12.6K), 3K files on another drive, 15% of messages with payload thumbnails, 10% with
  reactions. About 192 MB, about 1.9 KB of `jsonHeader` per row. It's generated once into
  `homebase-api/build/db-bench/` and reused; delete the file to regenerate it.
- `DbPerfBench` opens it with the same URL and connection properties desktop production uses,
  and times the queries behind each user flow (open conversation, scroll up, conversation list,
  unread counts, orphan scan, incoming upsert). It prints median / p95 / min, then the
  `EXPLAIN QUERY PLAN` of every SQL statement it ran. The report is also written to
  `homebase-api/build/db-bench/results-*.md`.
- Skipped unless `DB_BENCH=1`, so CI never runs it.
- Absolute numbers move with machine load (the same build measured unread counts at 30 ms and
  later 67 ms). Only compare runs made back to back.
- Close to production but not identical: real headers carry fields the fixture doesn't
  (transfer history, link previews). Compare runs with each other, not with a device.

### DB operations per flow (JVM, deterministic, runs in CI)

```bash
./gradlew :homebase-chat:jvmTest --tests '*DbOpsBaselineTest*'
DB_OPS_UPDATE=1 ./gradlew :homebase-chat:jvmTest --tests '*DbOpsBaselineTest*'   # accept a change
```

- `CountingSqlDriver` (homebase-chat `jvmTest`) records every statement a flow runs, whether it
  ran inside a transaction, and the three app frames that issued it ("helper < caller < entry
  point"). The flow runs on runTest's own dispatcher, `ChatMessageStream`'s `mapDispatcher`
  included, so the callers stay on the thread's stack and nothing leaves virtual time.
- `DbOpsBaselineTest` drives each flow through the real services on an in-memory database and
  compares the statements with `homebase-chat/src/jvmTest/resources/db-ops/<flow>.txt`. A change
  fails the test; the diff in the PR shows what changed and why.
- Counts, not time: they don't move with machine load, so CI can hold them.
- Covered so far: opening a conversation (fresh, and around a saved message), an incoming
  message, a read receipt, sending a message (offline outbox), a background wake (drive sync).
  Not covered yet: ConversationListViewModel's own reads when opening (it needs Koin), the
  push-tap path, mark-as-read, typed messages (polls, events) that auto-pin.

### Chat UI benchmarks (desktop JVM, headless)

```bash
CHAT_UI_BENCH=1 ./gradlew :homebase-chat:jvmTest --tests '*bench.*Bench*' --rerun
# CHAT_UI_BENCH_RUNS=30 for tighter timings
```

- `ChatMarkdownPerfBench`: `parseChatMarkdown` per message kind and per synthetic 50/100-message
  conversation, cold and through `ChatMarkdownParseCache`; the cache's retained heap at 256
  entries; `highlightCode` per block. Timings are the median of 15 timed runs after a JIT warm-up.
- `ComposerRecompositionBench`: restart scopes entered per keystroke in `MessageInputBar`, counted
  with the runtime's `CompositionObserver` (every composition, subcompositions included) and
  attributed to the composable that first entered each scope; plus an A/B of the editor's
  `onFormat` argument. Counts are deterministic.
- Results go to the test's stdout (`homebase-chat/build/test-results/jvmTest/TEST-*Bench.xml`).
  Skipped unless `CHAT_UI_BENCH=1`, so CI never runs them.
- A warm desktop JVM is the best case. A phone, and the first open on a cold process, are slower.

### Payload hasher throughput (JVM, web, iOS simulator)

```bash
HASHER_BENCH=1 ./gradlew :homebase-api:jvmTest --tests '*HasherThroughputBench*' --rerun -i
HASHER_BENCH=1 ./gradlew :homebase-api:wasmJsBrowserTest --tests '*HasherThroughputBench*' --rerun -i
```

- BLAKE3 and SHA-256 MB/s over at most 300 ms each (the browser runner fails a test after 2 s).
- Excluded from every test task unless `HASHER_BENCH=1` (`homebase-api/build.gradle.kts`): CI
  runner speed varies too much for a timing test to gate a build.
- CI's debug builds, 2026-11-10: JVM BLAKE3 81 MB/s, SHA-256 75 MB/s; web BLAKE3 5 MB/s, SHA-256
  16 MB/s.

### Server history page decode (desktop JVM, headless)

```bash
QUERY_BATCH_BENCH=1 ./gradlew :homebase-api:jvmTest --tests '*QueryBatchDecodeBench*' --rerun
```

- `QueryBatchDecodeBench` builds a query-batch response of 335 encrypted message headers (the page the
  iPhone fetched scrolling to the top of a windowed-synced chat) and times the envelope decrypt, the header
  decode (`mapQueryBatchResponse`) and the DB upsert. It also measures the CPU a single "main" thread spends
  when `queryBatch` runs on it versus inside `withContext(Dispatchers.Default)`.
- Results go to the test's stdout (`homebase-api/build/test-results/jvmTest/TEST-*QueryBatchDecodeBench.xml`).
  Skipped unless `QUERY_BATCH_BENCH=1`.

### On a device

`homebase.log` already carries:

- `StartupLogger checkpoint: …` markers for cold start (diff the timestamps).
- `SlowDbRead queueWait=… sql=… mapper=…` for any read over 50 ms. `queueWait` is waiting
  for a read slot, `sql` is SQLite, `mapper` is row mapping and JSON.
- `SlowMessageFetch` when a conversation's fetch plus mapping takes over 200 ms.

### Release code on an Android phone (benchmark build)

The debug build is debuggable, so it runs interpreted: a background start cost 13.3 CPU-s on the Pixel 5 there and
1.6 s in release code. Measure on the `benchmark` build type instead: release code (R8, not debuggable, profileable)
on the debug app's id and key, so it installs over a signed-in debug app and keeps its data. Its logs are in logcat;
`run-as` doesn't work on it. Install it the way Play does, so only the baseline profile is compiled:

```bash
./gradlew androidApp:assembleBenchmark
adb install -r androidApp/build/outputs/apk/benchmark/androidApp-benchmark.apk
adb shell cmd package compile --reset id.homebase.feed.debug
adb shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE \
  id.homebase.feed.debug/androidx.profileinstaller.ProfileInstallReceiver
adb shell cmd package compile -m speed-profile -f id.homebase.feed.debug
```

`simpleperf record --app id.homebase.feed.debug` profiles it. R8 merges lambda classes, so a lambda's name in a
profile can belong to another class: check what runs under it.

**Re-recording the baseline profile** (`androidApp/src/main/baseline-prof.txt`), about once a release, since each
recording adds about 11 MB of text to git history:

1. Build with `-PrecordProfile` (no R8, so the profile has source names) and `adb install -r` it.
2. Launch the app once, then `adb shell cmd package compile --reset id.homebase.feed.debug`. The first launch writes
   the shipped profile into the app's (once only); the reset clears it, so lines no longer used drop out.
3. Use the app: cold starts, switching tabs, scrolling the Photos grid, opening a conversation, and background wakes
   left alive about a minute each. For a wake, send the app home, `adb shell am kill id.homebase.feed.debug`, then
   `adb shell cmd jobscheduler run -f -n androidx.work.systemjobscheduler id.homebase.feed.debug <id>` with an id of
   one of its jobs from `adb shell dumpsys jobscheduler | grep "systemjobscheduler:u0a.*id.homebase.feed.debug"`.
4. `adb shell cmd package dump-profiles --dump-classes-and-methods id.homebase.feed.debug` and copy
   `/data/misc/profman/id.homebase.feed.debug-primary.prof.txt` over the file.

Keep the library lines: dropping the androidx ones cost about 40 ms of cold start.

### Media on a phone

Video compression, segmenting, hashing, reading a photo's or video's metadata and stripping it are measured in
[`MEDIA_BENCHMARKS.md`](MEDIA_BENCHMARKS.md), with its own method, results and decisions.

### Image pipeline on an Android phone

`ImagePipelinePerfBench` (androidDeviceTest) generates 12 MP and 48 MP JPEG and HEIC fixtures on the
phone and times `createMediaImages` at Standard and HD, plus the bare Lanczos step, with peak native
and Java-heap growth. It's skipped unless asked for. Run it with `am instrument` rather than through
Gradle, so a Gradle stop elsewhere or a dropped USB link doesn't kill it, and read the results from the phone:

```bash
./gradlew :homebase-api:assembleAndroidDeviceTest
adb install -r -t homebase-api/build/outputs/apk/androidTest/homebase-api-androidTest.apk
adb shell am instrument -r -e class id.homebase.api.image.ImagePipelinePerfBench -e imageBench true \
  id.homebase.api.test/androidx.test.runner.AndroidJUnitRunner
# about 2-4 minutes; the last line is "done"
adb shell cat /sdcard/Android/data/id.homebase.api.test/cache/image-bench.txt
```

For a before/after comparison, copy the bench into a worktree of the base commit and run both APKs back to back, letting the phone cool in between.

### Photos database on an Android phone

The Photos grid and album queries have their own record: [`PHOTOS_OPTIMIZE.md`](PHOTOS_OPTIMIZE.md).

### Media on an iPhone

`MediaBenchmarks` (homebase-api nativeMain), run from Xcode by `iosAppTests/MediaBenchmarkTests`, takes the iPhone's
share of MEDIA_BENCHMARKS.md:
- BLAKE3 (homebase-blake3's C, as on Android; the Kotlin port only if it fails its self-check);
- the image pipeline on generated 12 and 48 MP JPEG and HEIC photos at Standard, HD and Original, as Android's
  `ImagePipelinePerfBench`;
- for each file in the app's `Documents/bench`: a whole send of a video at Standard and HD, every shrink step of a
  GIF, and the image pipeline on a real photo.

Each line comes out as `measured: …`. The test is skipped unless `MEDIA_BENCH=1`. It must run the release Kotlin
framework: the debug one is 6–8× slower at the Kotlin parts (segmenting, the GIF codec). Three things get it there:

- **`-configuration Dev`, never `Debug`.** The Kotlin Gradle plugin takes the build type from Xcode's
  `CONFIGURATION` first and reads `KOTLIN_FRAMEWORK_BUILD_TYPE` only when that isn't `Debug` or `Release`, so
  `-configuration Debug` links the debug framework whatever `Dev.xcconfig` says. Check the build log for
  `linkReleaseFrameworkIosArm64`. Until 2026-12-03 this command said `Debug`, so earlier iPhone rows are debug.
- **`ENABLE_TESTABILITY=YES`.** Only Debug turns it on, and `iosAppTests` uses `@testable import Homebase`.
- **CI's release-link settings.** The release link of `homebase-core` runs out of memory without them
  (IOS_RELEASE_LINK_OOM.md). Append them to `gradle.properties` for the run and remove them after. The first link
  is long; a later run with the same settings reuses the framework.

```bash
# Once, so the app and its container exist: build and run iosApp on the iPhone from Xcode.
xcrun devicectl list devices
for f in ~/media-bench/*; do
  xcrun devicectl device copy to --device <device id> --domain-type appDataContainer \
    --domain-identifier id.homebase.feed.dev --source "$f" --destination "Documents/bench/$(basename "$f")"
done
cp gradle.properties /tmp/gradle.properties.bak
cat >> gradle.properties <<'EOF'
kotlin.native.gradle.workers.max=1
kotlin.incremental.native=false
kotlin.native.disableCompilerDaemon=true
kotlin.native.jvmArgs=-Xmx12g
homebase.native.disableDevirtualization=true
EOF
TEST_RUNNER_MEDIA_BENCH=1 xcodebuild test -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Dev \
  ENABLE_TESTABILITY=YES -destination 'id=<device UDID>' -only-testing:iosAppTests/MediaBenchmarkTests \
  > /tmp/bench.log 2>&1
cp /tmp/gradle.properties.bak gradle.properties
grep -o 'link[A-Za-z]*FrameworkIosArm64' /tmp/bench.log | sort -u   # must say linkReleaseFrameworkIosArm64
grep 'measured:' /tmp/bench.log
```

`-configuration Debug` links the debug framework: the HDR photo rows of 2026-11-20 came out about 4× too slow that way.
`ENABLE_TESTABILITY=YES` is needed because the tests `@testable import` the app. The release link needs CI's settings
in `gradle.properties` for the run, added and restored above (IOS_RELEASE_LINK_OOM.md), or it can run out of memory.

The inputs are MEDIA_BENCHMARKS.md's (its "Inputs" table has the ffmpeg commands), `homebase-api/src/nativeTest/test_videos`, and
the iPhone's own camera videos, GIFs and photos. Plug in, keep the screen on and let the phone cool between runs: each
line ends with iOS's thermal state (0 is nominal). On the simulator (`TEST_RUNNER_MEDIA_BENCH_DIR` names a folder on
the Mac), the numbers only prove the bench runs.

## Baselines

### 2026-10-23, d0bbc2e18, desktop JVM (Linux), synthetic fixture v1

Median / p95 in ms. The desktop driver opens a new JDBC connection per statement (see below).

| Flow | median | p95 |
|---|---|---|
| open `DatabaseManager` | 13.1 | 13.3 |
| open conversation, first 75 (largest, 12.6K msgs) | 7.4 | 8.1 |
| open conversation, first 75 (median, 493 msgs) | 7.3 | 7.4 |
| open conversation, first 75 (small, 54 msgs) | 3.2 | 3.3 |
| scroll up, next 75 (largest) | 7.2 | 7.7 |
| conversation list + last message | 16.9 | 21.6 |
| unread counts | 30.5 | 62.9 |
| orphaned-at-rest scan | 238.8 | 344.4 |
| incoming message upsert (1 row) | 13.5 | 18.5 |

All plans use indexes. The chat fetch seeks `idx_chatmessage_convid_userDate`, so conversation
size barely matters. The per-conversation SQL isn't the slow part of opening a conversation
on desktop.

### 2026-10-26, 6ee395a35, desktop JVM (macOS, Apple M1 Pro, 16 GB), chat UI benches

Temurin 21.0.12 test JVM, 8 cpus. Two runs back to back agreed within 10%; the first is shown.
Fixtures are synthetic (`MarkdownFixtures`): mostly short text, some emoji, mentions, links,
inline formatting, multi-line, lists, a few fenced Kotlin blocks and tables.

| Measurement | Result | Verdict |
|---|---|---|
| `parseChatMarkdown`, one short message (plain / emoji / mention / link) | 1.8 / 2.3 / 2.4 / 3.9 µs | |
| one message: inline formatting / bullet list / 10-line code block / table | 7.0 / 12.1 / 6.7 / 21.9 µs | |
| one ~4 KB message | 110 µs | |
| 50-message conversation (3.1K chars), cold / all cache hits | 0.26 / 0.003 ms | no action |
| 100-message conversation (7.6K chars), cold / all cache hits | 0.54 / 0.008 ms | no action: 3% of a 16 ms frame on JVM |
| `ChatMarkdownParseCache`, 256 typical messages (avg 67 chars) | 0.19 MiB (of which 0.03 MiB the strings) | no action |
| `ChatMarkdownParseCache`, 256 ~4 KB messages | 4.8 MiB (of which 1.0 MiB the strings) | no action: that ceiling needs every entry to be a 4 KB message |
| `highlightCode`, 10-line Kotlin block | 0.15 ms | no action |
| `highlightCode`, 200-line Kotlin block | 4.8 ms | worth fixing: paid again every time the item scrolls back in |
| `MessageInputBar`, restart scopes entered per keystroke | 59 (incl. `MessageInputBar` 1, `MessageTextFieldCompact` 1) | see below |
| scopes from `onFormat = state::applyFormatShortcut` | 0 | no action |

Memory method: `System.gc()` until used heap stops falling, then the used-heap delta of holding
8 filled caches, divided by 8; 5 samples, median. Spread across samples: 0.18–0.24 MiB (typical),
4.82–4.83 MiB (long). The parse result's lazy render state is built as rendering would. The
message strings are counted because the cache key keeps them alive; their share is measured
separately.

Highlight per scroll-back-in: the highlighted string is `remember`ed inside the bubble, so it's
dropped when the item leaves the LazyColumn and recomputed on return, even though the parse
itself comes from the cache. A bubble pays the sum over its fenced blocks.

`onFormat` A/B (parent recomposes, nothing else changes; editor subtree scopes per parent
recomposition): bound reference 15, remembered lambda 15, no `onFormat` 15, no
`composerKeyHandler` at all 1. The reference costs nothing extra: what defeats skipping is
`composerKeyHandler` itself: it builds a new `onPreviewKeyEvent` lambda on
every call, so `RichTextEditor`'s modifier is never equal and its whole subtree re-runs whenever
its parent does. In the real bar the parent does recompose on every keystroke (`MessageInputBar`
and `MessageTextFieldCompact` each enter once per character), so the editor subtree runs anyway.
Not measured as time; check a keystroke frame on a phone before acting on it.

Still needs the iPhone: the share of the 400–700 ms conversation open spent in
`parseChatMarkdown` versus layout, cold and warm, and the one-time SQLCipher in-place encryption
of a large database on an old device.

### 2026-11-07, image pipeline (#2221), desktop JVM (macOS), test fixtures, not phone photos

`IMAGE_BENCH=1 ./gradlew :homebase-api:jvmTest --tests '*ThumbnailPerfBench*' --rerun -i`, median of
5 runs of `createThumbnails`, run back to back against unmodified main.

| Fixture | Time before | Time after | 320px before | 320px after | 640px before | 640px after | Tiny before | Tiny after |
|---|---|---|---|---|---|---|---|---|
| 5760x4320 JPEG | 270 ms | 215 ms | 1 KB | 1 KB | 2 KB | 3 KB | 62 B | 550 B |
| waterhouse.jpg | 256 ms | 204 ms | 18 KB | 14 KB | 59 KB | 48 KB | 240 B | 654 B |
| 800x600 JPEG | 80 ms | 73 ms | 16 KB (q44) | 22 KB (q84) | 97 KB | 82 KB | 286 B | 678 B |
| dice.png | 111 ms | 115 ms | 14 KB | 15 KB | 37 KB | 36 KB | 368 B | 764 B |

Tiny previews grew mostly because Skia was writing a 456-byte sRGB colour profile into each one, which is now stripped. No phone numbers yet: time, memory and
bytes on a real iPhone and Android phone for 12 MP and 48 MP HEIC and JPEG are still open in #2221.

### 2026-11-07, media table (#2230), desktop JVM (macOS), test fixtures, not phone photos

`createMediaImages` from the same bench. These fixtures are already compressed and small, so treat them
as a shape, not as real byte counts. #2230's q60 and q70 still need checking on real photos, faces
included.

| Fixture | Setting | Thumbnails | Final image |
|---|---|---|---|
| waterhouse.jpg | Standard | 427x240 q70 16 KB, 853x480 q70 54 KB, 1439x810 q70 133 KB | 2048x1153 q60 236 KB |
| waterhouse.jpg | HD | 427x240 q80 20 KB, 853x480 q80 69 KB, 1439x810 q76 147 KB, 2048x1153 q70 262 KB | 2048x1153 q80 339 KB |
| waterhouse.jpg | Original | 427x240 q80 20 KB, 853x480 q80 69 KB, 1439x810 q80 170 KB, 2048x1153 q76 288 KB | The file |
| 800x600 JPEG | Standard | 320x240 q70 15 KB, 640x480 q70 57 KB, 800x600 q70 101 KB | 800x600 q70 101 KB |

### 2026-11-07, Photobase thumbnail cache size, from the media table measurements above

Small on Original was 14-20 KB across these fixtures, so a 1 GiB cache holds about 50,000 photos. The
fixtures are small and already compressed, so real photos will probably cost more and hold fewer.
Measure on a real library before trusting this.

### 2026-11-20, 5a2c13b42 (ios-media-benchmarks), iPhone 15 (iPhone15,4, iOS 27.2.1, Xcode 27.2), debug Kotlin framework (#2566; the command said `-configuration Debug`, #2587)

First real-iPhone run of `MediaBenchmarks`; all tables are in MEDIA_BENCHMARKS.md. Run 2, after the phone cooled; run 1 (same code) gave the same shape. Thermal state: 21 lines at 0, 61 at 1, none at 2, so even from cool the phone reaches 1 within a run. Two runs per video setting; GIF steps ran twice. `PhotoLibraryCheckTests` failed (#2569); `DisplayDecodeCheckTests` and `MediaBenchmarkTests` passed.

| Case | Result |
|---|---|
| BLAKE3, Kotlin port, 256 MB | 43–45 MB/s |
| Video, Standard, 1080p 10 s synthetic | 0.98 s end to end, MP4 3.3 MB |
| Video, Standard, 1080p 83 s synthetic | 7.85 s, HLS 27.4 MB |
| Video, HD, 1080p 83 s synthetic | 15.2 s, HLS 53.2 MB |
| Video, iPhone SDR clip 65 s, Standard / HD | 12.95 s, 21.9 MB / 22.66 s, 42.2 MB |
| Video, iPhone HDR clip 12.7 s, Standard / HD | 4.6–4.8 s, 4.4 MB / 6.1 s, 8.4 MB |
| Video compress memory | footprint peak 140–157 MB (+1 to +5 MB), every input |
| GIF 800×450, 300 frames, 512 px / 384 px / 384 px 64 colours 12 fps | 13.9–15.1 s / 11.8–12.6 s / 8.4–8.5 s |
| GIF sticker 320×320, 30 frames | 0.33 s (228 kB), 0.30 s (148 kB at 64 colours, 12 fps) |
| 12 MP generated photo, Standard / HD | JPEG 320 / 1274 ms, HEIC 325 / 1226 ms, footprint +96–138 MB |
| 48 MP generated photo, Standard / HD | JPEG 378 / 1542 ms (+149 / +424 MB), HEIC 400 / 1277 ms (+110 / +287 MB) |
| Real 48 MP HEIC, Standard / HD | 381–394 / 1429–1503 ms, +93–132 / +281–282 MB |
| Display: 48 MP JPEG full-size decode | peak +563 MB |
| Display: 480 px thumbnail from 48 MP | JPEG +6 MB, HEIC +7 MB, PNG +1 MB |

Not measured: a night shot, a panorama. One unexplained result, to look into: `stand_in_720p.mp4` (27 MB, 2.5 Mbps) compresses at Standard to 27430 kB (no shrink, sent as HLS) and at HD to 24566 kB, smaller than Standard, in both runs. The 1080p inputs behave. The Kotlin GIF codec takes about 10× the desktop JVM's time at the same step. The #2365 table below (Xcode's gauge, debug framework, ±300 MB) isn't comparable with these footprints.

### 2026-11-11, native resizing on Android (#2301), Galaxy S23+ (SM-S916U, Android 17), synthetic fixtures

`ImagePipelinePerfBench`, median of 3 after one warm-up. Before is main at 209aaad45 (shared Kotlin
Lanczos on Java heap copies); after is `stb_image_resize2` on the bitmaps' native pixels. Run back to
back, battery at 25 °C and 29 °C at the start of each. App heap limit 256 MB.

| Case | Before | After | Java heap before | Java heap after |
|---|---|---|---|---|
| 12 MP JPEG, Standard | 4072 ms | 592 ms | +100 MB | +0 MB |
| 12 MP JPEG, HD | 5324 ms | 1965 ms | +99 MB | +4 MB |
| 12 MP HEIC, Standard | 4276 ms | 975 ms | +99 MB | +0 MB |
| 12 MP HEIC, HD | 5576 ms | 2388 ms | +99 MB | +7 MB |
| 48 MP JPEG, Standard | 4146 ms | 719 ms | +111 MB | +1 MB |
| 48 MP JPEG, HD | 3141 ms (bilinear) | 2397 ms | +32 MB | +3 MB |
| 48 MP HEIC, Standard | 2528 ms | 1695 ms | +30 MB | +1 MB |
| 48 MP HEIC, HD | 3898 ms (bilinear) | 3180 ms | +31 MB | +2 MB |
| Lanczos 4000×3000 → 2048×1536 | 2569 ms | 99 ms | +81 MB | +0 MB |
| Lanczos 2048×1536 → 1080×810 | 693 ms | 37 ms | +21 MB | +0 MB |

Before, every 48 MP HD run logged "Not enough heap for Lanczos at 5656x4242 -> 4096x3072; using the
platform filter": those photos got the aliasing bilinear filter, which is why they look fast. Peak
native memory is the same before and after (60–477 MB), because the decoded bitmaps dominate it. No
iPhone numbers yet.

### 2026-11-11, Android decode over 24 MP (#2302), Galaxy S23 (SM-S916U), Android 17

`LargeDecodeAndroidTest`, peak native heap during the decode alone, read with `adb logcat -s LargeDecode`.
"Before" is the `setTargetSize` memory guard; "after" decodes HEIC, PNG and WebP at full size and
JPEG by sample size only. A plain full decode peaks at the "after" figure in every row.

| Source | For | Before: decoded at, peak | After: decoded at, peak |
|---|---|---|---|
| 48 MP HEIC, 8064×6048 | 2048 | 4096×3072, 358 MB | 8064×6048, 304 MB |
| 48 MP HEIC | 4096 | 5656×4242, 408 MB | 8064×6048, 301 MB |
| 50 MP JPEG, 8160×6120 | 4096 | 5656×4242, 302 MB | 8160×6120, 201 MB |
| 28 MP PNG, 7000×4000 | 2048 | 4096×2340, 159 MB | 7000×4000, 117 MB |
| 28 MP PNG | 4096 | 6480×3703, 218 MB | 7000×4000, 117 MB |

1-pixel stripes from the 28 MP PNG straight out of the guard's decode had a spread of about 74,
full contrast, so the aliasing happened before any resampler ran.

### 2026-11-12, Lanczos for the last 2–4× (#2369), desktop JVM (macOS), test fixtures

`ThumbnailPerfBench`, as above, against unmodified main. Halving only while 4× too big means the
Kotlin Lanczos runs on bigger images with wider windows; Pillow and libvips pay the same.

| Fixture | Before | After (two runs) | Why |
|---|---|---|---|
| 5760x4320 JPEG | 608 ms | 1480–2061 ms | 2048 from 5760 is 2.81×: Lanczos with 19 taps on 25 MP, instead of a halving and 11 taps on 6 MP |
| waterhouse.jpg | 443 ms | 395–421 ms | No change in the chain's expensive steps |
| 800x600 JPEG | 94 ms | 88–106 ms | |
| dice.png | 128 ms | 125–141 ms | |

Thumbnail bytes are unchanged to the KB. Phones resize natively and weren't measured. Folding the
horizontal pass's four channel loops into one gained about 10%, within noise, so it wasn't kept.

### 2026-11-18, Lanczos for the last 2–4× (#2369) on a phone, Pixel 5 (Android 14)

The same change measured where it matters, against main at b9a61a2f2 (halve while 2× too big) and a
variant that never halves. Run back to back on one phone, battery 23–25 °C.

**Quality.** Three real 12 MP Pixel 5 photos, upright, each also cropped to 16:9, through
`createMediaImages` at Standard. Each output is compared with Pillow's Lanczos straight from the
source (luma PSNR, mean of 3); only the sizes that changed are listed:

| Output | Halve while 2× (main) | Halve while 4× | Never halve |
|---|---|---|---|
| 480×854 (from 1152×2048, 2.4×) | 33.57 dB | 34.95 dB | 34.95 dB |
| 240×427 (from 480×854, 2×) | 33.23 dB | 35.16 dB | 35.16 dB |
| 240×320 (from 480×640, 2×) | 33.14 dB | 35.20 dB | 35.20 dB |

2048, 1080 and 640 outputs are identical under all three. A chart of 0.40 and 0.30 cycles/px
detail, which should come out flat grey, keeps a pattern with main at 854×480 and 427×240 (standard
deviation 4.5 and 3.6) and none with the change (0.5). "Never halve" is byte-identical to "halve
while 4×" for every output: no step in these chains is 4× or more.

**Cost.** `ImagePipelinePerfBench`, median of 3. Every case was within 1% across the three, except:

| Case | Halve while 2× (main) | Halve while 4× | Never halve |
|---|---|---|---|
| 48 MP HEIC, Standard | 3166 ms, native +241 MB | 3298 ms, native +207 MB | 3315 ms, native +207 MB |

Android decodes HEIC at full size, so 8000 → 2048 (3.9×) is now one Lanczos pass instead of a
halving and a pass: 4% slower, and 34 MB lower at peak because the halved copy is gone. 12 MP JPEG
and HEIC, and 48 MP JPEG, are unchanged at Standard and HD. iOS and web weren't measured.

### 2026-11-19, a decoder's shrink leaves Lanczos the last 2× (Pixel 5, Android 14)

**A decoder's 2× is a block average.** 3-pixel stripes, 854 → 427 through the decoder: a PNG (which
Android decodes in full, so Lanczos makes the step) comes out at a spread of 5.7; a JPEG, which
Android's decoder halves itself (sample size 2), at 60.2. A plain 2×2 average gives 59.9. libvips
("shrink-on-load is a simple block shrink and will add quite a bit of extra sharpness") and Pillow
(`reducing_gap`, 2.0 by default for thumbnails) let a decoder shrink only while it leaves the
resampler at least 2×; Android let its JPEG decoder shrink right down to the largest output.

**Rejected first: plan HD at exactly half a 48–50 MP photo** (8064 → 4032 instead of 4096) so the
decoder makes the whole step. It saved memory (48 MP JPEG at HD: 231 → 73 MB, 3447 → 2780 ms), but
made the decoder's block shrink the final step: on real 12 MP photos, the same step as the final
image cost 0.9 dB against Lanczos. It would have brought back the aliasing #2369 removed.

**Adopted: the decoder leaves Lanczos at least 2×.** Android's JPEG sample size now stops while the
decoded size is still at least twice the largest output; iOS asks ImageIO for twice the output only
when the source is at least 4× too big (below that, a full decode), except over the memory guard.

Quality, real photo content at 24 MP (two 12 MP photos side by side) and 48 MP (2×2), luma PSNR
against Pillow's Lanczos from the source, mean of 3:

| Output | Change |
|---|---|
| 24 MP, Standard final (2048) | +0.45 dB |
| 24 MP, Original's largest thumbnail (2048) | +0.54 dB |
| 48 MP, Standard final (2048) | +0.13 dB |
| 48 MP, Original's largest thumbnail (2048) | +0.22 dB |

HD and every smaller output were unchanged. Cost, `ImagePipelinePerfBench`, median of 3:

| Case | Before | After |
|---|---|---|
| 48 MP JPEG, Standard | 1085 ms, native +58 MB | 1493 ms, native +195 MB |
| 48 MP JPEG, Original | 1123 ms, native +58 MB | 1525 ms, native +195 MB |

Everything else (12 MP JPEG and HEIC, 48 MP HEIC, 48 MP JPEG at HD) was within noise. The highest
peak in any case stays 231 MB (48 MP at HD), so a 48 MP JPEG now costs what a 48 MP HEIC always did.
The iOS memory guard was at 24 MP, which let ImageIO halve and, at HD, shrink 1.43× (#2365). On an iPhone 15 (6 GB, iOS's 3072 MB
per-app limit, debug Kotlin framework, peaks from Xcode's memory gauge, so about ±300 MB), three 48 MP photos
from the gallery strip:

| Build | Standard | HD | Decoded at (Standard / HD) |
|---|---|---|---|
| Before the on-screen fix (#2558) | about 2.75 GB; the app could die while picking | about 2.75 GB | 3024×4032 / 4243×5657 |
| With it, guard as is (24 MP) | 471–600 MB | 949 MB | 3024×4032 / 4243×5657 |
| With it, guard 100 MP (full decodes) | 1.09 GB | about 0.8 GB | 6048×8064 / 6048×8064 |

The 2.75 GB, and a run with a 100 MP guard that got killed at the limit, were the gallery strip and the
editor decoding each picture at full size for the screen (#2553), not the send. So full decodes look
affordable on a 6 GB iPhone, and the guard is now 100 MP (#2365): a fixed pixel count rather than
`os_proc_available_memory()`, so a photo's images don't depend on what else the phone is doing.

Still to measure, same three 48 MP photos:

| Build | Standard | HD |
|---|---|---|
| iPhone 15, release framework, guard 100 MP | | |
| 4 GB iPhone, release framework, guard 100 MP | | |

One photo at a time, from `MediaBenchmarks` (iPhone 15 Plus, debug framework (#2587), 2026-11-20, footprint peak;
before `ce6f4e731`, after `836763240`; full lines on #2566). Generated 8000×6000 photos, no gain map:
- **HD:** JPEG 1443 → 1286 ms and 1021 → 1112 MB; HEIC 1302 → 1395 ms and 820 → 1273 MB.
- **Standard:** it decodes in full too (8000 → 2048 is under 4×). JPEG 590 → 1007 MB, HEIC 651 → 1222 MB, about 190 ms
  slower.

A single 48 MP photo peaks at about 1.0–1.4 GB. The three-at-once rows above are still to measure.

### Photos database (PhotoGridDbBench)

Moved to [`PHOTOS_OPTIMIZE.md`](PHOTOS_OPTIMIZE.md), with the album queries.

### 2026-11-25, shrinking images for the screen (display-lanczos), desktop JVM (Windows 10)

Coil's own Skia decoder shrinks with nearest-neighbour on desktop and iOS. Each mode below decoded the
same photos in the running app (`desktopApp:run`, mode switched through a local experiment). The times
include the JPEG decode itself, because Skia reads the pixels only when the shrink starts.

| Decode | Mitchell | Mipmaps (linear) | Lanczos (`scaleDown`) |
|---|---|---|---|
| 1152x2048 to 547x973 | 35–63 ms | 57–67 ms | 235–258 ms |
| 2268x4032 to 547x974 | 100–126 ms | 138–175 ms | 306–323 ms |
| Thumbnails and avatars (240–490 px) | – | 1–7 ms | 2–30 ms |

By eye, Mitchell looked as jagged as nearest-neighbour; mipmaps looked smooth, softer than Lanczos.
On the stripe test, mipmaps fail (see "Tried").

Memory, from a throwaway JVM test that polls heap use, 8000x6000 JPEG through `decodeForDisplay`:

| Shown at | Heap peak | Time |
|---|---|---|
| 4096x3072 | +344 MB | 4.5 s |
| 1920x1440 | +71 MB | 1.1 s |

Under 4× nothing halves first, so the Kotlin Lanczos copies all 48 MP to the heap; the native full
decode comes on top. So decodes in which Lanczos reads more than 24 MP run one at a time.

## Findings

- **SQLite mode is right.** WAL, `synchronous=NORMAL`, `busy_timeout=5000`,
  `temp_store=MEMORY`, shared as `SQLITE_JOURNAL_MODE` and `SQLITE_CONNECTION_PRAGMAS`. No better journal
  mode exists for one writer and many readers. `mmap_size` doesn't apply: SQLCipher pages are
  encrypted.
- **`adb shell dumpsys dbinfo` doesn't list the app's database.** It only shows databases
  opened through `android.database.sqlite`; SQLCipher has its own pool. The
  `DB pragmas: …` line in `homebase.log` shows the pragmas of one connection, not how many
  are open, so check concurrency with `DatabaseConnectionContractAndroidTest`.
- **A passphrase costs a key derivation per connection.** SQLCipher runs PBKDF2 × 256,000 on
  every connection it opens with a passphrase, and Android's pool opens readers one at a time.
  Desktop and Android hand it a raw key derived once (`SqlCipherKeyMode`); iOS has only ever
  had a random raw key (`openKeyedNativeSqliteDriver`).
- **Desktop prepares every statement again.** `JdbcDriver` ignores the statement
  `identifier`; Android's and iOS's drivers cache prepared statements per connection. Now that
  desktop connections live long, a per-connection cache keyed by `identifier` would save a
  prepare per statement. Not measured.
- **Tag `DELETE`s per synced row** (not tried): one `DELETE … WHERE fileId IN (…)` per tag table
  for a batch's written rows, chunked under SQLite's variable limit, would keep the UNIQUE safety
  and drop most of the 2 statements per row. Measure with DbPerfBench first.
- **`cache_size` is unset** (default about 2 MB per connection).
- **Comments on followed posts are cached, never stored in `OdinDatabase`** (2026-12-01).
  They live on the author's drive and never reach us through sync, so they are volatile.
  `PostCommentsService` keeps a small memory layer, `CommentThreadCache` (LRU of 10 threads), in
  front of `PeerCommentsDiskCache` (Coil's `DiskCache`, like the profile and file caches, 20 MB,
  directory `homebase-feed-comments-v1`). Opening a thread shows memory, else disk, and refetches
  in the background, so the screen doesn't blank; a thread under 2 minutes old in memory isn't
  refetched. Unobserved memory threads go at 30 minutes; an observed one is never evicted.
  - **What goes to disk:** only public posts' threads; a secured post's comments arrive
    decrypted and stay in memory. A post older than 30 days (by the older of its created and
    user dates) is not written, and its old copy is dropped.
  - **Expiry:** a thread not read or written for 7 days is deleted by the sweep on the first use
    after launch (an index entry holds each thread's last access; `DiskCache` can't list keys).
  - **Clearing:** logout (`SessionEnded`, and the logout cache sweep, since the directory is in
    `CacheAudit.KNOWN_CACHE_DIRS`) and the Storage screen's "Clear caches". A clear bumps a
    generation, so a fetch in flight at logout can't write the thread back.
  - **Web:** `systemFileSystem` is in memory there, so the disk layer lasts as long as the page.
  - **Merging:** comments from our own drives stay in a separate map that sync keeps live, so a
    refetch can't drop a comment the user just posted. For an own comment both copies exist: our
    file's text, versionTag (an edit checks it) and threading win, the author's copy routes media
    and reactions. Ids deleted here are filtered out of refetches and disk reads.
- **Desktop cold start.** The 2026-10-18 log showed about 12 s on an empty DB (DB→Koin
  3.5 s), but that was a cold JVM. On 2026-10-23, with a warm build and the pooled driver:
  `main()`→DB 0.4 s, →Koin 1.3 s, →Compose entered 1.9 s. Measure on a packaged build before
  chasing Koin.
- **Opening a conversation is more than its fetch** (code trace, 2026-10-23; not yet
  measured on a device). `ConversationListViewModel.loadMessagesForConversation` only
  starts collecting `observeMessages` after `loadConversation` /
  `loadConversationAroundMessage` return. Before returning, those run `onMessagesSurfaced`
  (auto-pin: a tag write on the single writer lane plus an outbox enqueue, serially, for each
  unvoted poll, unfinished event or live location that isn't pinned or dismissed yet, so
  usually none; and the view-once sweep, which strips opened or expired view-once media) and
  `refreshPinnedFor` (the pinned query, which
  `unpinExpiredPins` already ran once). So the first frame can queue behind DriveSync writes.
  A saved scroll anchor (the common reopen) takes `loadAround`: one single-row read plus two
  sequential 37-row fetches. `mapToMessageData` does no crypto; content is plaintext in the
  header. The tap → first-messages time is already logged at Info:
  `messages first emission id=… sinceSelected=…` (ConversationListViewModel). Check that on
  the phone before changing anything.

- **Feed article opens on the iOS simulator: UI automation adds ~1.5–2.5 s per new WebView** (2026-12-09,
  0b8899253, iPhone 18 Pro simulator, iOS 27, dev build, debug framework). An automation tool that reads the
  accessibility tree (argent's `describe` / `await-ui-element`, XCUITest) sets `ApplicationAccessibilityEnabled`
  in the simulator. Every new WebContent process then runs `WebProcess::unblockServicesRequiredByAccessibility`,
  which `dlopen`s WebCore's accessibility bundle through dyld_sim on its main thread: 1478 of 1614 samples during
  the stall. The page's navigation waits behind it. The slow iOS rows in #3131 were all measured this way.
  - **Same tap, accessibility on vs off:** WebView `loadRequest` → main resource starts, 2.77 s → 1.25 s. A
    background page from creation to loaded, 3.2–4.2 s → 1.96 s. Tap the moment the Feed tab shows, to heading
    visible, 5231 / 5428 ms → 2891 ms (one run off; the host's load average was 14).
  - **Where an early tap's 2.9 s goes with accessibility off:** WebView created +259 ms; process launch until the
    page starts +1061; HTML, DOM ready and load +1724; then the feed web app: verify-token (240 ms), first render,
    the post query (720 ms) and the heading +2828. The last 1.1 s is odin-js work, done in sequence.
  - **To measure without it:** `xcrun simctl spawn <udid> defaults write com.apple.Accessibility
    ApplicationAccessibilityEnabled -bool false` (and `AccessibilityEnabled`), launch the app with
    `xcrun simctl launch`, drive it with taps and fixed delays only (no tree reads), then set both back. Check the
    log shows `WebContent[…] Application accessibility enabled: 0`.
  - **Real users** pay this only with an assistive technology on (VoiceOver, Voice Control, Switch Control), and
    a phone loads the bundle from the dyld shared cache, so less. Not measured on a phone.
  - **Not fixed:** an early tap still starts a second WebView beside the one warming in the background. Both
    finished loading within 10 ms of each other in every run, so adopting the in-flight page wasn't shown to save
    time.

- **DB operations per flow**, snapshot of 2026-10-24 (the live counts head each
  `homebase-chat/src/jvmTest/resources/db-ops/*.txt`), 100-message conversation:

  | Flow | reads | writes | transactions |
  |---|---|---|---|
  | open a conversation | 2 | 0 | 0 |
  | open around a saved message | 4 | 0 | 0 |
  | incoming message (conversation open) | 1 | 3 | 1 |
  | read receipt, newer `modified` | 1 | 3 | 1 |
  | read receipt, equal `modified` (server-owned fields adopted) | 2 | 2 | 1 |
  | send a text message | 1 | 5 | 1 |
  | background wake, 3 new messages | 1 | 10 | 1 |

  Every incoming batch, read receipt and send re-reads the pinned bar (`refreshPinnedFor`)
  for the open conversation, whether or not anything pin-related changed. A send's outbox insert
  runs outside the transaction of its optimistic write. Opening a conversation at the service
  level is the message page and the pinned bar; the ViewModel adds `unpinExpiredPins` and the
  pinned observer on top (not measured yet).

- **A chat's moments viewer scans the conversation for replies.** A reply names the message it answers only
  in its encrypted content (`replyPreview.replyUniqueId`), so there is no index to ask. `MomentStream.repliesTo`
  pages the whole conversation newest first back to the oldest moment's source and groups the replies: the cost
  grows with the history behind that moment, once per open viewer and again on each change in the conversation
  (a batch for it, a reply in its window). Not measured. Idea: a `replyUniqueId` column on the main index, written
  when the content is decrypted, and an index on it.

## Tried

| Date | Change | Result | Kept? |
|---|---|---|---|
| 2026-10-23 | Desktop: `PooledJdbcSqliteDriver` keeps connections open. SQLDelight's `JdbcSqliteDriver` closed the connection after every statement outside a transaction, so each one re-read the schema, re-applied pragmas and started with a cold page cache. Back-to-back A/B, median ms legacy → pooled: open DB 16.8 → 3.6, open largest conversation 10.8 → 4.4, small 7.1 → 1.7, conversation list 14.9 → 8.0, incoming insert 17.5 → 3.0. Unread counts (~30) and orphan scan unchanged: CPU-bound, not connection-bound | Desktop only; Android/iOS already keep connections open | Yes |
| 2026-10-23 | Bound the WAL: `journal_size_limit` = 4 MB in the shared pragmas, plus `wal_checkpoint(TRUNCATE)` after `VACUUM`. Kept connections never delete the `-wal`, and a `VACUUM` writes the whole database into it | Desktop and Android (Android was 10 KB from SQLCipher's default); iOS from the connection contract below | Yes |
| 2026-10-23 | Orphan scan (runs once per database lifetime, delayed past boot): its `NOT EXISTS` probe searched `idx_unread_cover (identityId, fileType)`, which lacks `uniqueId`, so every message row walked the conversation headers (240–390 ms). Tried: add `h.driveId = m.driveId` so the header probe seeks the UNIQUE(identityId, driveId, uniqueId) index | **925 ms**, about 3x worse. The probe seeks, but the outer 57K-row scan is no longer covered by `idx_unread_cover` (no `driveId`), so every row costs a table lookup into ~2 KB rows. Lesson: on this table a covering scan beats a faster probe | No |
| 2026-10-23 | Orphan scan: `GROUP BY` in a subquery first, then `NOT EXISTS` per group (about 150 probes instead of 57K). Same rows, since the probe depends only on `groupId` | 340 → 28 ms | Yes |
| 2026-10-23 | One connection contract (`DatabaseDriverFactory.createDriver`): one writer plus `SQLITE_READER_CONNECTIONS` (4) readers under WAL, every connection carrying `SQLITE_CONNECTION_PRAGMAS`. Android had a single connection: `SupportOpenHelperFactory(password)` leaves `enableWriteAheadLogging` off, so SQLCipher caps the pool at 1 whatever the file's journal mode, and every read, opening a conversation included, waited for the open sync write transaction. Now the WAL flag is on, the pool is 5, a per-connection hook sets the pragmas on readers and `onConfigure` re-applies them on the writer (SQLCipher overwrites `journal_size_limit` to 10 KB after the hook). iOS gets the pragmas it lacked (`temp_store`, `journal_size_limit`) through sqliter's per-connection callback | `DatabaseConnectionContractAndroidTest` on an API 36 emulator: before, "reads waited for the open write transaction" (15 s timeout); after, passes in 1.6 s. Without the hook readers had `busy_timeout` 2500; without `onConfigure` the writer had `journal_size_limit` 10000. Not yet measured on a phone | Yes |
| 2026-10-24 | Android raw-key mode: the shared `SqlCipherKeyMode` (`javaMain`, desktop and Android) hands SQLCipher a cached raw key. The first launch after the update opens with the passphrase and derives the raw key on a background thread, because Android's PBKDF2 runs in Java: 3,261 ms on the main thread when tried inline, 1,705 ms in the background on an API 36 emulator. The database opens once; the old separate key probe also checkpointed the WAL on the main thread. The file isn't rewritten | Per fresh driver, passphrase → raw key: open plus first read 220–307 → 2–6 ms; 4 first reads during a write 766–988 → 5–9 ms (the pool opened 3 readers one after another, each deriving the key). Upgrade from the previous build on the emulator: migrated, salt unchanged, next launch silent | Yes |
| 2026-10-24 | Sync batch: save the drive cursor once per batch, not once per file (`performBaseUpsert`) | `background-wake.txt` 12 → 10 writes for 3 files. Linux, Python's sqlite3 (no SQLCipher): 1,000 redundant upserts cost 6.8 ms per batch, plus serializing the cursor each time | Yes |
| 2026-11-11 | Android memory guard over 24 MP: `ImageDecoder.setTargetSize` to shrink the decode | Decodes at full size, then scales bilinearly: aliased (stripe spread 74 straight out of the decoder) and peaked 18–86% above a full decode. Replaced by a full decode, with JPEG still shrunk by sample size | No |
| 2026-10-24 | Skip the two tag `DELETE`s (`DriveTagIndex`, `DriveLocalTagIndex`) for new rows | Same setup: 2,000 no-match deletes over 57K tag rows cost 4.0 ms per 1,000-file batch. Skipping needs proof that no tag rows exist for the fileId; if that is wrong, the tag `INSERT` breaks UNIQUE and the batch fails | No: risk outweighs 4 ms |
| 2026-10-26 | iOS encrypts its database: SQLCipher 4.19.0 (Zetetic's `SQLCipher.swift` package in iosApp; the same xcframework, fetched by checksum, for the simulator test binary) replaces the system `libsqlite3`, which ignored `PRAGMA key`. Raw-key mode from the start: a random 32-byte key under the same SecureStorage name as Android and desktop, set first in sqliter's `onCreateConnection` on every connection. An existing plaintext file is checkpointed, copied with `sqlcipher_export` into an encrypted file (plus `user_version`), checked, and renamed over the original; if that fails the plaintext file opens unencrypted and the next launch tries again | Phone cost: next row. `IosDatabaseEncryptionTest` on the iOS simulator: header encrypted, no-key open fails, migrated rows and `user_version` kept | Yes |
| 2026-10-26 | iOS SQLCipher on the phone (iPhone 15, `iosApp Dev`, debug K/N framework, demo frodo: 8.4 MB, 1,947 `DriveMainIndex` rows, 310 messages, 70 conversations). Before: 004c805e5 plaintext, plus an uncommitted change that moves `QueryBatch`'s JSON decode off the read lane, so `SlowDbRead` counts don't compare; after: this branch installed over it. Medians of 3 cold starts, ms after `APP STARTUP` from `homebase.log` | One-time export on the first launch: DB init 6–7 → 99, `initializeApp` 30–35 → 167. Later launches, before → after: DB init 6–7 → 6–9; `initializeApp` 30–35 → 32–35; `ComposeView` built 374 → 379; `App()` first composition 389 → 394; list data ready (70 items) 429 → 420; `loadBasicConversations` 46–61 → 37–53; WebSocket `drainOnce` 5.5 → 6.1 (8 drains); unread counts 5–6 → 6. Process start → `APP STARTUP` 112–114 after (device syslog; no like-for-like before). The file starts with a random salt, no plaintext strings in the file or WAL, no `-encrypting` left over, the export ran once | Yes |
| 2026-10-26 | Rich text: one markdown parse per message (`ChatMarkdownParseCache`, LRU 256 keyed by content, default instance via `LocalChatMarkdownParseCache`). Before, a block bubble ran 3 `MarkdownParser` passes per composition entry (`markdownHasBlockElements`, `withChatHardLineBreaks`, mikepenz `rememberMarkdownState`) and an inline bubble 3 (same two, then `buildMarkdownAnnotatedString`), plus `MessageBubbleRaw`'s own `markdownHasBlockElements`: 4 per bubble, all repeated when the LazyColumn recycled the item. After: 1 parse for a body with no paragraph soft breaks, 2 for one with (the promoted text has different offsets, so it is parsed again), once per content for the life of the cache. `ChatMarkdownParseCacheTest` counts the cache's parse seam: 1 across restyle and dispose/re-add. The search-highlight path still strips with its own CommonMark parse (different flavour, active only while searching) | Parse count, not timed on a device | Yes |
| 2026-11-29 | Android baseline profile for our own code (the APK had only its libraries'), recorded on the Pixel 5 from cold starts, tab switches, Photos grid scrolling, a conversation and background wakes. Benchmark build installed like Play | Background start, no Photos run, CPU in the first 25 s, median of 6: 1.11 → 0.635 s. Cold start first frame about 0.48 s, Photos grid flings 0% janky (p99 12 ms; Google Photos 0.3%, p99 19 ms). Cost: install-time compile 3.5 → 6.6 s, compiled code 10.2 → 25.2 MB on the phone. Without the androidx lines: background start the same, cold start about 40 ms slower | Yes |
| 2026-11-25 | Display shrink on desktop and iOS with Skia's Mitchell instead of Coil's nearest-neighbour | Looked as jagged by eye; the stripe table in THUMBNAILS.md has it at 69 | No |
| 2026-11-25 | Display shrink with Skia's linear with mipmaps | Smooth by eye on a photo shrunk about 4×, at half Lanczos' cost. Square 1-pixel stripes: 71 at 1.25×, 73 at 1.97×, 63 at 2.5×, 127 at 3×, 73 at 4.1×, 0 only from 6× | No |
| 2026-11-25 | Mipmaps only above 24 MP, to bound memory | The photos it catches are shrunk less than 4×, where mipmaps alias; one large decode at a time bounds the memory and keeps Lanczos | No |
| 2026-11-26 | OkHttp per-host limit (#2676): Ktor's OkHttp engine builds a default `Dispatcher` with `maxRequestsPerHost = 5`, so on Android, and on desktop since #2671, at most 5 requests per host ran at once while `DriveFileProviderCached.thumbnailSemaphore` allows 30 thumbnail fetches. Both `createPlatformHttpClient` actuals now set `maxRequests` and `maxRequestsPerHost` to `MAX_REQUESTS_PER_HOST` (64) | Compiled only; not measured on a device or in a media-heavy chat | Yes |
| 2026-12-03 | Chat's server history page (`ChatServerHistory.fetchOlderPage`) runs on `Dispatchers.Default`. The chat screen calls it from `viewModelScope`, and `queryBatch` decrypts and decodes the response on the caller's dispatcher, so it all ran on Main (iPhone 15: a 230 ms frame gap before `loadOlderFromServer fetched=335`) | `QueryBatchDecodeBench` (above), 335 headers, Apple silicon: calling-thread CPU 9.4 → 0.2 ms; envelope decrypt 2.8 ms, header decode 7.0 ms. iPhone not remeasured yet. No change on web, where `Default` is the one JS thread | Yes |
| 2026-12-26 | The conversation list reads all groups' admin and changes files in one query by file type, `selectJsonHeadersByFileTypes`, instead of by unique id in two steps around first paint. 200 groups (50 changed), 100,000 messages, desktop, median: before first paint 4.9 → 5.3 ms for all of it, where the admins took another 4.5 ms afterwards. Without the `+` on `driveId` the planner searches the whole drive | Plan pinned in `MessageFetchPlanTest`, statements in `db-ops/load-groups.txt` | Yes |
| 2026-12-26 | One conversation's status messages, read again when a group's admins change: sorted by `userDate` with the message file type, so `QueryBatch` uses `idx_chatmessage_convid_userDate`. Same database, median 82 → 0.94 ms | `db-ops/group-admin-file.txt` | Yes |
