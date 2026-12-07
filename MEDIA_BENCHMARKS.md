# Media benchmarks

How fast we resize images, compress and segment video, and hash, per device, so a regression or an improvement shows. THUMBNAILS.md has the rules; this file has the numbers and the decisions they led to.

**How to read the tables.** Every table holds only numbers measured with the code that ships: one row per device and input, where a range like `13.9–15.6 s` is the spread across runs. When the code changes what a row measures, measure again and replace the row; until then, leave it out rather than keep a stale number. Where we began is in the [History](#history) appendix.

## How to measure

- **Device tests** are in `homebase-api`. Install them with `./gradlew :homebase-api:installAndroidDeviceTest`, then run one with `adb shell am instrument -w -e class 'id.homebase.api.video.Media3VideoCompressorTest#<test>' id.homebase.api.test/androidx.test.runner.AndroidJUnitRunner`. Results are logged under the `Media3Benchmark` tag (`adb logcat -s Media3Benchmark`).
  - `benchmarkEndToEnd`: a whole send, as `VideoPayloadProcessor` runs it.
  - `RemuxHlsToMp4DeviceTest#benchmark` with `-e remuxBench true`: saving a received video.
  - The comparisons against ffmpeg on Android (`benchmarkAgainstFfmpeg`, `benchmarkSegmenting`, `benchmarkSegmentingAsIs`, the ffmpeg legs of `benchmarkEndToEnd`, `GifShrinkBenchmark` and the remux) were removed with ffmpeg-kit; their numbers below stand, and the tests are in git history before ffmpeg left Android.
  - BLAKE3 speed: `id.homebase.api.crypto.Blake3NativeDeviceTest#throughput` with `-e hashBench true`.
  - A video's location and a photo's EXIF: `id.homebase.api.media.MediaMetadataReaderBenchmark` with `-e locationBench true`.
- **iPhone:** `MediaBenchmarks`, run from Xcode; OPTIMIZE.md's "Media on an iPhone" says how. It prints one `measured:` line per run.
- **Inputs:** the tests read every `.mp4`/`.mov` in the test app's `files/bench/` folder. On Android 14 and later, only the app itself can see that folder, so copy a file in with `adb push <file> /data/local/tmp/`, then `adb shell run-as id.homebase.api.test sh -c 'mkdir -p files/bench && cp /data/local/tmp/<file> files/bench/'`. Delete it afterwards: `adb shell run-as id.homebase.api.test rm -rf files/bench`. Uninstalling the test package also removes it.
- **Fair runs:**
  - The phone must be cool: throttling moved one compress from 20 s to 45 s. The tests pause between runs, alternate which backend goes first, and log `thermal=` (0 means none).
  - Plug in and keep the screen on.
  - With several phones attached, set `ANDROID_SERIAL`.

## Inputs

| Name | What | Make it with |
|---|---|---|
| **HDR phone video** | 226 MB, 83 s, 1080p HEVC HLG (10-bit HDR) from a Pixel 8's camera. Someone's own video, never checked in | — |
| **HDR phone video, compressed** | The above after Media3 at Standard: 27 MB, 720p H.264 | `benchmarkSegmenting` makes it |
| **Stand-in** | 27 MB, 83 s, 720×1280 H.264 at 2.5 Mbps with AAC; shaped like the above, so no one's video is needed | `ffmpeg -f lavfi -i testsrc2=size=720x1280:rate=30 -f lavfi -i sine=frequency=440:sample_rate=48000 -t 83 -c:v libx264 -preset veryfast -g 30 -b:v 2500k -maxrate 2500k -bufsize 5M -c:a aac -b:a 192k -movflags +faststart stand_in_720p.mp4` |
| **Synthetic 1080p, 83 s** | 210 MB, 1080×1920 H.264 at 20 Mbps with AAC | as the stand-in, with `size=1080x1920`, `-b:v 20M -maxrate 20M -bufsize 40M` |
| **iPhone HDR clip** | 21 MB, 12.7 s, 1080p HEVC HLG (HDR) from an iPhone's camera. Someone's own video, never checked in | — |
| **iPhone SDR clip** | 138 MB, 65 s, 1080p HEVC SDR from an iPhone's camera. Someone's own video, never checked in | — |
| **iPhone HEVC capture** | 36 MB iPhone HEVC capture (`homebase-api/src/nativeTest/test_videos/iphone_hevc.mov`) | — |
| **iPhone spatial capture** | 13 MB, 4K HEVC with spatial audio (`iphone_spatial.mov`, same folder) | — |
| **Synthetic 1080p, 10 s** | 25 MB, the same settings for 10 s; compresses to under 5 MB, so it's sent as an MP4, not HLS | as above, with `-t 10` |

## Devices

| Device | Android | Chip | Video codecs |
|---|---|---|---|
| Pixel 8 | 17 | Tensor G3 | `c2.exynos.*` hardware; AAC `c2.android.*` software |
| Pixel 5 | 14 | Snapdragon 765G | Qualcomm hardware; AAC `c2.android.*` software. Also runs 32-bit apps |
| Galaxy S23+ | 17 | Snapdragon 8 Gen 2 | |

| Device | iOS | Chip | Video codecs |
|---|---|---|---|
| iPhone 15 (iPhone15,4) | 27.2.1 | A16 Bionic | VideoToolbox hardware encoder via AVFoundation |

## How many times a file is read

Full reads of the file per operation, with the code that ships. Header reads (duration, probe, finding the `moov`) and the one frame a poster decodes aren't counted. Keep this table current whenever a change adds or removes a pass.

| Operation | Android | iOS | Desktop | Web |
|---|---|---|---|---|
| Before compressing a pick | 0 from the media library (read in place); **1** for any other picked or shared file (copied to the cache) | **1** from the Photos library (copied out first); 0 for a file | 0 | 0 |
| Compress | **1** of the source (Media3), or **1** to remux one that already meets the setting (THUMBNAILS.md, "Video") | **1** of the source (AVFoundation), or **1** to remux | **1** (ffmpeg), or **1** to remux | **1** (ffmpeg.wasm) |
| HLS, compressed 5 MB or more | **1** of the compressed file: cut, encrypt and both payload hashes in one pass | **1**, as Android (our segmenter) | **1** (ffmpeg cuts and encrypts; no payload hash) | **1** (as desktop) |
| Plain MP4, under 5 MB | **1** of the compressed file: encrypt and hash in one pass | **1** | **1** | **1** |
| **A whole send** | **2** (3 for a non-media pick) | **2** (3 from the Photos library) | **2** | **2** |
| Photos backup at Original | **1** (read once at hand-off) | | | |
| A photo sent by an app that strips metadata (chat, Moments), sent as its file | **1**: the strip reads it into memory, and those bytes are encrypted or staged | same | same | same |
| Saving a received video to the gallery | **0**: no `.ts` is written; the decrypted download is remuxed as it arrives, its index written after the samples, straight into the MediaStore entry (`AlbumSaver.saveWritten`) | **1** of the MP4: written to a scratch file that Photos imports | **0**: straight into the file the Save dialog chose | **1** of the MP4: the browser download reads it |
| An HDR photo at HD or Original | the photo is decoded as before; its gain map, the file's tail (a few percent of it), is read **1** more time on its own | same | same | same |
| Shrinking a GIF sticker | the file is read **1** time into memory, then decoded **2** times per ladder step (palette, then encode), at most 3 steps | same | same | same |

## Sending a video, end to end

`benchmarkEndToEnd`: compress at Standard and at HD (Original video is HD's transcode outside Photos), then HLS (segment, encrypt, hash) at 5 MB or more, else encrypt the MP4 in one pass. "Ours" is Media3, our segmenter and the payload hash. "ffmpeg" is ffmpeg for both steps without a hash, as Android was before.

| Device | Input | Setting | Sent as | Ours | ffmpeg | Measured |
|---|---|---|---|---|---|---|
| Pixel 5 | Synthetic 1080p, 10 s | Standard | MP4, 3.7 MB (ffmpeg 3.3 MB) | **2.5–3.4 s**: compress 2.3–3.1 s, encrypt and hash 0.14–0.40 s | 6.6–6.8 s: compress 6.4–6.6 s, encrypt 0.12–0.17 s | 2026-11-16 |
| Pixel 5 | Synthetic 1080p, 10 s | HD | HLS, 6.8 MB (ffmpeg 6.5 MB) | **4.0 s**: compress 3.5–3.6 s, HLS 0.37–0.53 s | 9.0–9.1 s: compress 8.6–8.7 s, HLS 0.34–0.38 s | 2026-11-16 |
| Pixel 5 | Synthetic 1080p, 83 s | Standard | HLS, 27.9 MB (ffmpeg 27.4 MB) | **16.3–17.0 s**: compress 15.6–16.0 s, HLS 0.62–0.93 s | 50.5–51.2 s: compress 49.6–50.2 s, HLS 0.97–1.03 s | 2026-11-16 |
| Pixel 5 | Synthetic 1080p, 83 s | HD | HLS, 53.8 MB (ffmpeg 53.5 MB) | **26.8–27.3 s**: compress 25.8–26.2 s, HLS 0.96–1.06 s | 70.9–71.0 s: compress 69.3 s, HLS 1.6–1.7 s | 2026-11-16 |
| Pixel 8 | Synthetic 1080p, 83 s | Standard | HLS, 27.9 MB (ffmpeg 27.4 MB) | **15.8–17.4 s**: compress 14.9–16.4 s, HLS 0.92–0.96 s | 41.5–41.9 s: compress 40.3 s, HLS 1.1–1.6 s | 2026-11-16 |
| Pixel 8 | Synthetic 1080p, 83 s | HD | HLS, 53.8 MB (ffmpeg 53.5 MB) | **16.8–17.5 s**: compress 15.2–15.8 s, HLS 1.6–1.7 s | 65.6–68.2 s: compress 63.4–65.9 s, HLS 2.2–2.3 s | 2026-11-16 |
| iPhone 15 | Synthetic 1080p, 10 s | Standard | MP4, 3.3 MB | **0.98–0.99 s**: compress 0.89–0.90 s, encrypt and hash 0.09 s | — | 2026-11-20 |
| iPhone 15 | Synthetic 1080p, 10 s | HD | HLS, 6.4 MB | **2.0 s**: compress 1.70–1.71 s, HLS 0.29–0.30 s | — | 2026-11-20 |
| iPhone 15 | Synthetic 1080p, 83 s | Standard | HLS, 27.4 MB | **7.85 s**: compress 7.03–7.04 s, HLS 0.81–0.82 s | — | 2026-11-20 |
| iPhone 15 | Synthetic 1080p, 83 s | HD | HLS, 53.2 MB | **15.2 s**: compress 13.70 s, HLS 1.47–1.49 s | — | 2026-11-20 |
| iPhone 15 | Stand-in | Standard | HLS, 27.4 MB (no shrink) | **7.77–7.79 s**: compress 6.95–6.96 s, HLS 0.82–0.83 s | — | 2026-11-20 |
| iPhone 15 | Stand-in | HD | HLS, 24.6 MB | **7.66–7.73 s**: compress 6.93–6.95 s, HLS 0.73–0.77 s | — | 2026-11-20 |
| iPhone 15 | iPhone HDR clip, 12.7 s | Standard | MP4, 4.4 MB | **4.62–4.80 s**: compress 4.50–4.68 s, encrypt and hash 0.12 s | — | 2026-11-20 |
| iPhone 15 | iPhone HDR clip, 12.7 s | HD | HLS, 8.4 MB | **6.06–6.08 s**: compress 5.72–5.74 s, HLS 0.34 s | — | 2026-11-20 |
| iPhone 15 | iPhone SDR clip, 65 s | Standard | HLS, 21.9 MB | **12.95–12.96 s**: compress 12.25–12.27 s, HLS 0.69–0.71 s | — | 2026-11-20 |
| iPhone 15 | iPhone SDR clip, 65 s | HD | HLS, 42.2 MB | **22.66–22.67 s**: compress 21.43–21.44 s, HLS 1.23 s | — | 2026-11-20 |
| iPhone 15 | iPhone HEVC capture, 36 MB | Standard | MP4, 5.2 MB | **5.42–5.52 s**: compress 5.27–5.37 s, encrypt and hash 0.15 s | — | 2026-11-20 |
| iPhone 15 | iPhone HEVC capture, 36 MB | HD | HLS, 10.1 MB | **7.02–7.11 s**: compress 6.64–6.73 s, HLS 0.38 s | — | 2026-11-20 |
| iPhone 15 | iPhone spatial capture, 13 MB | Standard | MP4, 0.8 MB | **0.74–0.83 s**: compress 0.71–0.81 s, encrypt and hash 0.03 s | — | 2026-11-20 |
| iPhone 15 | iPhone spatial capture, 13 MB | HD | MP4, 1.6 MB | **0.85–0.87 s**: compress 0.77–0.79 s, encrypt and hash 0.07–0.08 s | — | 2026-11-20 |
| iPhone 15 Plus, release | iPhone HEVC capture, 36 MB | Standard | MP4, 5.2 MB | **5.59–6.12 s**: compress 5.56–6.08 s, encrypt and hash 0.04 s | — | 2026-11-24 |
| iPhone 15 Plus, release | iPhone HEVC capture, 36 MB | HD | HLS, 10.1 MB | **6.97–6.98 s**: compress 6.91–6.93 s, HLS 0.06 s | — | 2026-11-24 |
| iPhone 15 Plus, release | iPhone spatial capture, 13 MB | Standard | MP4, 0.8 MB | **0.74–0.83 s**: compress 0.73–0.82 s, encrypt and hash 0.01 s | — | 2026-11-24 |
| iPhone 15 Plus, release | iPhone spatial capture, 13 MB | HD | MP4, 1.6 MB | **0.81–0.83 s**: compress 0.79–0.81 s, encrypt and hash 0.02 s | — | 2026-11-24 |

The iPhone 15 rows are AVFoundation's reader and writer with our segmenter (debug Kotlin framework: the bench command then said `-configuration Debug`, #2587; two runs per setting, each pair within 1 s), measured with `MediaBenchmarks` on the phone; iOS no longer has ffmpeg, so there is no comparison column. The thermal state was 0 for 21 of 82 lines, 1 for 61 and never 2; the phone reaches 1 within a run even from cool. Compress memory (footprint peak) stays at 140–157 MB (+1 to +5 MB over idle) for every input, from 13 MB to 210 MB. Standard's 10 s clip lands on 3.3 MB, 2.6 Mbps, the target.

The iPhone 15 Plus rows are the release framework (`main` `72ec60b0c`, thermal 0). Compression is AVFoundation and barely moves; our segmenting is 6× faster (HLS of the 10 MB send 0.38 → 0.06 s), so the debug rows' HLS and encrypt times overstate ours.

**The stand-in, explained:** Standard asks for its target, 2.5 Mbps, which is the stand-in's own rate, so it comes out the same size (27430 kB); skipping that re-encode is #2576's open half. HD came out smaller (24566 kB) because the area-scaled bitrate gave a 720p source 2.22 Mbps at HD against Standard's 2.5; since then HD never asks for less than Standard, so these HD rows are from before the fix and are to measure again.

Compressing is almost all of a send. Our MP4 encrypt also takes both payload hashes: 0.14–0.27 s against ffmpeg's plain 0.12–0.17 s, and 0.40 s on a process's first send, which also loads the native BLAKE3 and checks it.

### A small, untagged video sent as it is (2026-12-02)

A 10-minute 320×180 H.264 clip at 0.70 Mbps with stereo AAC, 64.7 MB and no colour tags (`benchmarkSend`, Pixel 5; desktop from the app's log). Before, Android's probe couldn't tell its HDR status and the as-is check held it to an area-scaled 156 kbps, so it was transcoded; desktop's libx264 was asked for 2.5 Mbps and grew it. Now HDR is read from the video's own tags and its bitrate is compared with the setting's (THUMBNAILS.md, "Video").

| | Before | After |
|---|---|---|
| Pixel 5, Standard | 65.1 s, transcoded to 24.0 MB | 4.9 s, remuxed, 64.7 MB |
| Pixel 5, HD | 53.4 s, transcoded to 24.0 MB | 2.8 s, remuxed, 64.7 MB |
| Desktop, Standard | 12.6 s compress, 166 MB | 0.38 s remux, 64.7 MB |

## Compression: Media3 against ffmpeg

The compress step alone. On the HDR phone video, Media3 tone-maps to SDR; ffmpeg only relabels the colours.

| Device | Input | Standard: Media3 / ffmpeg | HD: Media3 / ffmpeg | Measured |
|---|---|---|---|---|
| Pixel 8 | HDR phone video | **13.9–15.6 s** / 63.3–64.4 s | **11.7–14.0 s** / 156–163 s | 2026-11-16 |
| Pixel 5 | Synthetic 1080p, 83 s | **15.6–16.0 s** / 49.6–50.2 s | **25.8–26.2 s** / 69.3 s | 2026-11-16 |
| Pixel 8 | Synthetic 1080p, 83 s | **14.9–16.4 s** / 40.3 s | **15.2–15.8 s** / 63.4–65.9 s | 2026-11-16 |
| Pixel 5 | Synthetic 1080p, 10 s | **2.3–3.1 s** / 6.4–6.6 s | **3.5–3.6 s** / 8.6–8.7 s | 2026-11-16 |

**Output size per setting** (`eachQualitySettingGivesItsSizeAndAboutFfmpegsBytes`, a short synthetic clip; Original video is HD's transcode):

| Device | Setting | Size | Media3 | ffmpeg | Measured |
|---|---|---|---|---|---|
| Pixel 5 | Standard | 1280×720 | 1384 kB | 791 kB | 2026-11-16 |
| Pixel 5 | HD and Original | 1920×1080 | 2277 kB | 1581 kB | 2026-11-16 |

Both land on the setting's size. On synthetic test patterns the hardware encoder runs over its bitrate and libx264 under it, so Media3 comes out 1.4–1.7× larger there; on the longer synthetic inputs above, and on real camera footage, the two are within a few percent. On hard synthetic content (a 1440p60 animation), the hardware encoder runs 20–40% over its bitrate and libx264 about 16% under. See THUMBNAILS.md, "Android: Media3".

## Segmenting: ours against ffmpeg

Segment and encrypt, with ffmpeg's `-hls_flags single_file` as the reference. Ours also takes both BLAKE3 payload hashes; ffmpeg takes none.

| Device | Input | Ours | ffmpeg | Measured |
|---|---|---|---|---|
| Pixel 5 | Stand-in | **0.77–0.90 s** | 0.87–1.03 s | 2026-11-16 |
| Pixel 5 | Synthetic 1080p, 83 s, compressed | **0.62–0.93 s** | 0.99–1.03 s | 2026-11-16, in `benchmarkEndToEnd` |
| Pixel 8 | Stand-in | **0.65–0.99 s** | 1.68–1.81 s | 2026-11-16 |
| Pixel 8 | Synthetic 1080p, 83 s, compressed | **0.92–1.68 s** (Standard 28 MB to HD 54 MB) | 1.1–2.3 s | 2026-11-16, in `benchmarkEndToEnd` |
| Pixel 8 | HDR phone video, compressed | to measure with native BLAKE3 (0.78–1.18 s / 1.50–2.08 s before it) | | |

On the Pixel 5, what's left is TS writing (about 0.3 s) and parsing the moov (0.1–0.2 s).

## Reading a picked file

`id.homebase.api.file.ContentReadBenchmark` with `-e readBench true`: a video from the test app's `files/bench/` is put in the media library, then copied out through its `content://` URI, as a picked or shared file is. Three rounds, alternating which buffer goes first. The file was just written, so it's read from the page cache: this measures the round trips to the media process, not the flash.

| Device | Input | 8 KB (Java's default) | 1 MB | Measured |
|---|---|---|---|---|
| Pixel 5 | Synthetic 1080p, 83 s (210 MB) | 563–1151 ms (182–373 MB/s) | **159–188 ms** (1117–1320 MB/s) | 2026-11-16 |
| Pixel 8 | Synthetic 1080p, 83 s (210 MB) | 626–769 ms (273–335 MB/s) | **295–318 ms** (660–711 MB/s) | 2026-11-16 |

## Reading a photo's or video's metadata

`id.homebase.api.media.MediaMetadataReaderBenchmark` with `-e locationBench true`, on photos and videos from the Pixel 5's own camera in the test app's `files/bench/`, each read from the file and from the media library (`content://`, as Photos reads on Android). Four rounds each.

- `videoLocation`: `MediaMetadataReader.videoLocation` reads the box headers and the `moov`, never the media. A camera writes the `moov` last. The file is opened once (`FileOperationsProvider.openRanges`, which also gives its size) and read in 256 KB windows: two positioned reads for a camera's video.
- `photoExif`: `MediaMetadataReader.image` opens the photo and reads its EXIF, against reading it from an image already open (as the thumbnail decode did for Photos before the reader).

| Device | Input | From a file | From the media library | Measured |
|---|---|---|---|---|
| Pixel 5 | camera video, 10 MB, location | 9–19 ms | 17–20 ms | 2026-11-18 |
| Pixel 5 | camera video, 304 MB, location | 8–10 ms | 16–18 ms | 2026-11-18 |
| Pixel 5 | camera photos, 3.8–7.8 MB (one a Motion Photo): reader | 12–22 ms | 22–29 ms | 2026-11-18 |
| Pixel 5 | the same photos: EXIF of an image already open | 3–17 ms | 13–26 ms | 2026-11-18 |

## Audio

Why AAC is copied (see the decisions below). 83 s of 48 kHz stereo AAC, Pixel 8, 2026-11-16:

| What | Time |
|---|---|
| Android's codecs, decode and re-encode (`c2.android.aac.*`) | 15–27 s |
| ffmpeg's AAC encoder | 3.3–4.5 s |
| Media3 export of the video with no audio track | 8–13 s |

## App size without ffmpeg on Android

Release APKs built locally the same way (`./gradlew :androidApp:assembleRelease`, all four ABIs in one APK). Native libraries are stored uncompressed, so they count in full on the phone.

| Build | Whole APK | arm64-v8a libs | armeabi-v7a libs | x86_64 libs | Measured |
|---|---|---|---|---|---|
| With ffmpeg-kit (main a5396a08b) | 182.5 MB | 37.9 MB (ffmpeg 17.3) | 29.2 MB (ffmpeg 16.4) | 43.8 MB (ffmpeg 21.1) | 2026-11-16 |
| **Without** | **108.1 MB** | **20.7 MB** | **12.8 MB** | **22.6 MB** | 2026-11-16 |

A Play Store install downloads one ABI: the CI bundle before this was about 53 MB for arm64, ffmpeg 8.6 MB of it compressed.

## Saving a received video: TS back to MP4

Saving an HLS video to the gallery copies its H.264 and AAC into an MP4 as the decrypted download arrives (until 2026-11-17, via a `.ts` on disk). `RemuxHlsToMp4DeviceTest` (`-e remuxBench true` for videos in the test app's `files/bench/`) times it on the phone, and `TsToMp4Test` checks every sample against the source on the desktop. The video is an 83 s, 27.7 MB 720×1280 H.264 + AAC stand-in.

| Where | Remux | Time | Output | Frames | Measured |
|---|---|---|---|---|---|
| Desktop JVM | **ours** (`TsToMp4`, shared Kotlin) | **90 ms** | 27.5 MB | all | 2026-11-16 |
| Desktop | ffmpeg `-c copy -movflags +faststart` | 90 ms | 27.6 MB | all | 2026-11-16 |
| Pixel 5 (debuggable test app) | **ours** | 558–982 ms (first run cold) | 27.5 MB | **2490 / 2490** | 2026-11-16 |
| Pixel 5 | ffmpeg-kit | 235–349 ms | 27.6 MB | 2490 / 2490 | 2026-11-16 |
| Pixel 5 | Media3 Transformer, transmux | 5.4 s | 27.6 MB | 2490 / 2490 | 2026-11-16 |
| Pixel 5 | MediaExtractor + MediaMuxer | 3.4 s | 27.6 MB | 2489 / 2490 | 2026-11-16 |
| Pixel 5 (debuggable test app) | **ours, streamed from the download** (no `.ts`, index after the samples) | **256–358 ms, while the download runs**; nothing left after it but the index and a 16-byte size. From a `.ts` (the public path, one read): 339–555 ms | 27.3 MB | **2490 / 2490** | 2026-11-17 |

The 2026-11-17 row is a regenerated synthetic stand-in of the same shape (83 s, 720×1280, H.264 + AAC, 27.4 MB), two rounds of two runs each, streamed from 64 KB chunks in memory; the debuggable app's JIT makes single runs noisy, so read the ranges. Streamed and from a `.ts` write the same MP4, byte for byte, and Android's MediaExtractor and ffmpeg read every frame of it. The index now goes after the samples (`ftyp`, `mdat`, `moov`), with the `mdat`'s size written back in place at the end (`FileOperationsProvider.overwrite`): fine for a file played from disk, which is all a saved video is.

Ours is a little smaller because it keeps parameter sets in the index rather than repeating them in-band. ffmpeg decodes ours to the same frames as the source, with the same audio packets and A/V offset (`TsToMp4Test`). On the phone, the test app is debuggable, so ART won't compile it ahead of time; the release app runs it compiled, as the desktop does.

## GIF stickers: our codec against ffmpeg

`id.homebase.api.image.gif.GifShrinkBenchmark` with `-e gifBench true` re-encodes every GIF in the test app's `files/bench/` at each of `GifShrinker`'s three steps, with our codec (`Gif.kt`) and, while Android still had it, with ffmpeg given the filters `GifShrinker` used to use. Two rounds, alternating order. The device test app is debuggable, so Android runs our Kotlin less optimised there than in the app; ffmpeg is native either way.

| Device | GIF | Step | Ours | ffmpeg | Output: ours / ffmpeg | Measured |
|---|---|---|---|---|---|---|
| Pixel 5 | 800×450, 300 frames, 7 MB | 512 px, 128 colours | **8.5–8.9 s** | 10.7–11.2 s | **2.79** / 3.32 MB | 2026-11-16 |
| Pixel 5 | the same | 384 px, 128 colours | **5.9–6.2 s** | 6.2–7.5 s | **1.75** / 2.14 MB | 2026-11-16 |
| Pixel 5 | the same | 384 px, 64 colours, 12 fps | 3.5–5.9 s | 3.1–3.9 s | **0.71** / 0.86 MB | 2026-11-16 |
| Pixel 5 | video, 360×640, 120 frames, 2.8 MB | 512 px, 128 colours | **2.7–2.9 s** | 4.8–8.7 s | **1.27** / 1.55 MB | 2026-11-16 |
| Pixel 5 | sticker, 480×480, 120 frames, 1.7 MB | 384 px, 128 colours | **2.7–3.3 s** | 3.7–3.8 s | **1.12** / 1.33 MB | 2026-11-16 |
| Pixel 5 | the same | 480 px (no scaling), 128 colours | 2.4–2.6 s | **1.1–1.2 s** | 1.47 / 1.48 MB | 2026-11-16 |
| iPhone 15 | 800×450, 300 frames, 7 MB | 512 px, 128 colours | 13.9–15.1 s | — | 2.78 / — MB | 2026-11-20 |
| iPhone 15 | the same | 384 px, 128 colours | 11.8–12.6 s | — | 1.73 / — MB | 2026-11-20 |
| iPhone 15 | the same | 384 px, 64 colours, 12 fps | 8.4–8.5 s | — | 0.61 / — MB | 2026-11-20 |
| iPhone 15 | sticker, 320×320, 30 frames, 262 kB | 320 px (no scaling), 128 colours | 0.33–0.34 s | — | 0.23 / — MB | 2026-11-20 |
| iPhone 15 | the same | 320 px, 64 colours, 12 fps | 0.29–0.30 s | — | 0.15 / — MB | 2026-11-20 |
| Desktop JVM | 800×450, 300 frames | 512 px, 128 colours | **1.40–1.51 s** | 2.05 s (285 MB peak) | **2.79** / 3.32 MB | 2026-11-16 |
| Desktop JVM | sticker 480×480 | 480 px (no scaling) | 0.51–0.56 s | **0.36–0.41 s** | 1.47 / 1.48 MB | 2026-11-16 |

The iPhone 15 rows are the debug Kotlin framework (`MediaBenchmarks` with the command's old `-configuration Debug`, #2587; two runs per step, four for the sticker's first step), which is why the 800×450 GIF took about 10× the desktop JVM's time. The release framework's numbers are in the next section. Output sizes match the Android and desktop ones.

Where the time goes without scaling, desktop: decoding 85 ms (done twice: palette, then encode), mapping colours 60–90 ms on one core, changed rectangles and LZW 317 ms.

### GIF codec speed-up (2026-11-20, #2575): simulator and JVM, not phones

A stand-in for the 7 MB GIF: 800×450, 300 frames, 9.6 MB (`ffmpeg -stream_loop 3 -i landscape_1440p.mp4 -t 10 -vf "fps=30,scale=800:450:flags=lanczos,gblur=sigma=10,split[a][b];[a]palettegen=max_colors=64:stats_mode=diff[p];[b][p]paletteuse=dither=none:diff_mode=rectangle" -loop 0 bench.gif`, from `androidDeviceTest/assets/test_videos`). Each step re-encoded four times on `Dispatchers.Default`, on an M3 Pro Mac: the desktop JVM, and a **release** Kotlin/Native test binary on the iOS 27.2 simulator (arm64 code built as for an iPhone, run on the Mac's CPU). The output bytes are the same before and after, and the same on both.

| Runtime | Step | Before | After |
|---|---|---|---|
| iOS simulator, K/N release | 512 px, 128 colours | 1.23–1.32 s | **0.72–0.77 s** |
| iOS simulator, K/N release | 384 px, 128 colours | 0.99–1.04 s | **0.66–0.83 s** |
| iOS simulator, K/N release | 384 px, 64 colours, 12 fps | 0.90–0.98 s | **0.53 s** |
| Desktop JVM | 512 px, 128 colours | 1.20–1.31 s (1.58 s cold) | **0.64–0.66 s** (0.85 s cold) |
| Desktop JVM | 384 px, 128 colours | 0.97–1.38 s | **0.46–0.47 s** |
| Desktop JVM | 384 px, 64 colours, 12 fps | 0.96–1.24 s | **0.41–0.43 s** |
| iOS simulator, K/N **debug** | 512 px, 128 colours | 7.6–8.1 s | — |

On an iPhone 15 Plus (iOS 27.0.1, two runs per step, `MediaBenchmarks`). Before is `ce6f4e731`, after is `7f6ea150f`, both the debug framework (the command's old `-configuration Debug`, #2587). The release column is `72ec60b0c` (2026-11-24, thermal 0). The Pixel 5's times are for scale:

| Step | iPhone before, debug | iPhone after, debug | iPhone, release | Pixel 5 |
|---|---|---|---|---|
| 512 px, 128 colours | 16.0–17.0 s | 8.0–8.3 s | **1.02 s** | 8.5–8.9 s |
| 384 px, 128 colours | 12.4–12.5 s | 6.0–6.1 s | **0.82 s** | 5.9–6.2 s |
| 384 px, 64 colours, 12 fps | 8.9–9.0 s | 4.5 s | **0.61 s** | 3.5–5.9 s |

- **The run:** the after run was at thermal state 2, the before run at 1. Output sizes are the same.
- **The gap was the build:** on the release framework the phone runs these steps in 0.61–1.02 s, like the simulator's 0.72–0.83 s, and 7–8× faster than its own debug runs.

- **Where the time went** (the `sample` profiler on the release binary; single-thread stage timings for 300 frames): decoding about 55% of the CPU, and it's serial, twice per step (palette, then encode): 430 ms a pass on both runtimes, 300 ms of it LZW. Area scaling about 28% (790 ms on one thread). LZW encoding about 8%. The four-frame scaling and mapping does run on four threads on Kotlin/Native (GCD's default-QoS pool).
- **What changed, in common Kotlin:** LZW decoding copies each table entry's string from where it was first written in the frame, instead of walking its prefix chain one dependent load per pixel (300 → 110 ms on the JVM, 135 ms on K/N), into one buffer reused across frames. Frames draw through a 256-entry colour table with the clipping worked out per row. The scaler sums each output pixel in locals from flat span arrays, not boxed `Span` objects and four `LongArray` rows (790 → 550 ms on one thread).
- **The iPhone gap:** release Kotlin/Native runs this codec at the JVM's speed on the simulator, so Kotlin/Native's code generation alone doesn't account for the 1.6–2.4× gap the iPhone 15 showed. An unoptimised framework is 6× slower here, about the size of the iPhone's gap to desktop, and that was the cause: the iPhone runs were the debug framework (#2587).

## iOS compression: AVFoundation

The iPhone 15 times and sizes are in the end-to-end table above (2026-11-20). Not yet compared against ffmpeg on the phone, which is in git history before 2026-11-19. The rows below are the same AVFoundation calls run by a Swift prototype on a MacBook (Apple silicon, macOS): they show export session against reader/writer, which the phone run didn't repeat, and not the phone's times.

| Input | Setting | Export session (any size preset) | Reader/writer, as shipped | Measured |
|---|---|---|---|---|
| `landscape_1080p_gps.mp4`, 3 s | Standard | 1280×720, 3.07 MB, **8.0 Mbps** | 1280×720, 1.02 MB, **2.6 Mbps**, 0.64 s | 2026-11-19, Mac |
| `portrait_1080p.mp4`, 3 s (rotation flag) | Standard | 720×1280 upright | 720×1280 upright, 1.02 MB, 2.6 Mbps, 0.62 s | 2026-11-19, Mac |
| iPhone 1080p HEVC capture, portrait | Standard | | 720×1280 H.264 8-bit BT.709, 2.6 Mbps, 2.9 s | 2026-11-19, Mac |
| iPhone 4K HEVC capture with spatial audio, portrait | Standard | | 720×1280 H.264 8-bit BT.709, 2.7 Mbps, 0.5 s | 2026-11-19, Mac |

## App size without ffmpeg on iOS

The FFmpegKit frameworks embedded in the app were 16.4 MB of arm64 binaries (18.0 MB with headers and plists, from `ffmpegkit-bundled.xcframework`'s `ios-arm64` slices). The IPA before and after is still to measure.

## Hashing: BLAKE3

| Where | Ships | Speed | Kotlin port on the same | Measured |
|---|---|---|---|---|
| Pixel 5, 64-bit app | native C, NEON | **453–933 MB/s** (which core the scheduler picks moves it) | 44 MB/s | 2026-11-16 |
| Pixel 5, 32-bit app | native C, NEON | **603 MB/s** | 36 MB/s | 2026-11-16 |
| Pixel 8 | native C, NEON | **924 MB/s** | 52 MB/s | 2026-11-16 |
| Desktop JVM | Kotlin port | 141 MB/s | — | 2026-11-16 |
| iPhone 15 Plus, debug framework (#2587) | native C, NEON (homebase-blake3's sources, through cinterop) | **1511–1805 MB/s** over 256 MB; MP4 encrypt of a 5 MB send 140 → 52 ms, HLS of a 10 MB send 383 → 100 ms | 48–49 MB/s over 256 MB (iPhone 15: 43–45) | 2026-11-20 |
| iPhone 15 Plus, release framework | native C, NEON | **1565–1880 MB/s** over 256 MB; MP4 encrypt of a 5 MB send 36–37 ms, HLS of a 10 MB send 59–63 ms | **612–620 MB/s** over 256 MB (desktop JVM 141) | 2026-11-24 |

For scale: AES-CBC runs at 681 MB/s on the Pixel 5. A 32-bit app is installed with `adb install --abi armeabi-v7a`.

## HDR photos: Ultra HDR JPEG against today's WebP

`HdrDisplayDeviceTest#benchmarkHdrFinalImages` with `-e hdrBench true`: each photo in the test app's `files/bench/` re-encoded as the final image at Standard and HD, as SDR WebP (what sends today) and as an Ultra HDR JPEG with the gain map (what an HDR photo sends now on Android 14+), twice each in alternating order. Two real Pixel 8 camera photos (Ultra HDR, 2268×4032, 1.25 and 2.04 MB), measured on the Pixel 8.

| Photo | Setting | Size | SDR WebP | Ultra HDR JPEG | Encode: WebP / JPEG | Measured |
|---|---|---|---|---|---|---|
| 1 (1.25 MB) | Standard | 1152×2048 | 72 kB | 135 kB (+88%) | 432–599 / 204–257 ms | 2026-11-16 |
| 1 | HD | 2268×4032 | 279 kB | 618 kB (+122%) | 1010–1012 / 139–150 ms | 2026-11-16 |
| 2 (2.04 MB) | Standard | 1152×2048 | 141 kB | 215 kB (+52%) | 434–453 / 167 ms | 2026-11-16 |
| 2 | HD | 2268×4032 | 614 kB | 1073 kB (+75%) | 1185–1199 / 169–171 ms | 2026-11-16 |

Same quality number for both (60 at Standard, 80 at HD); a JPEG at the same number is not the same picture quality as WebP, which this doesn't measure. For scale: Signal's Ultra HDR copy of a Pixel 8 photo in #2390 was 243 kB at 900×1600. The JPEG encodes 2–7× faster than WebP here.

### iPhone: the whole photo pipeline with HDR

`MediaBenchmarks` on an iPhone 15 Plus (iOS 27.0.1, debug framework: the command's old `-configuration Debug`, #2587). Before: `main` `ce6f4e731`, which sends an iPhone's HDR photo as SDR. After: `836763240`, with #2522 (Ultra HDR from an iPhone HEIC) and #2365 (48 MP decoded in full). Real HEIF Max photos with ISO and Apple gain maps, median of 3, footprint peak. Full lines on #2566. The release column is the same photos on `72ec60b0c`, the release framework, thermal 0 (2026-11-24).

| Photo | Setting | Before (SDR), debug | After (Ultra HDR), debug | Ultra HDR, release |
|---|---|---|---|---|
| 48 MP, 5 photos | HD | 1157–1588 ms, 479–561 MB | 2930–3145 ms, 1038–1098 MB | **704–890 ms**, 1101–1318 MB |
| 48 MP, 5 photos | Original | 355–480 ms | 2667–2787 ms | **454–579 ms** |
| 48 MP, 5 photos | Standard (stays SDR) | 338–464 ms | 473–622 ms | **445–575 ms** |
| 24 MP, 2 photos | HD | 1313–1339 ms | 1792–1802 ms | **614–631 ms** |
| 24 MP, 2 photos | Original | 377–392 ms | 1487–1496 ms | **326–335 ms** |

- **The two debug columns ran the debug framework** (OPTIMIZE.md's command said `-configuration Debug` until 2026-12-03). Most of their 1.1–2.3 s HDR cost was one debug-only cost: copying ImageIO's 12 MP gain map into Kotlin a byte at a time (`readBytes`), 1.7 s on a debug simulator build against 25–33 ms on a release phone build. The gain-map work on release is below; what HDR costs against SDR on release is still to measure (#2588).
- **Standard:** it gets slower only from the full decode.
- **Thermal:** the after run reached thermal state 2 from the last 48 MP photo's Original onward.

### iPhone: the gain-map work alone

The gain-map work alone, set beside the shared writer's 5–25 ms below: read the map, render it with the HD final image (decode, scale, encode) and join. `MediaBenchmarks`' "gain map at HD" lines; the steps before the fix are the old code replayed in the same build. iPhone 15 (iPhone15,4), iOS 27.2.1, release framework, thermal 0, 2026-12-03. The photos are stand-ins: two real 24 MP iPhone HEICs (one with ISO and Apple gain maps, one with Apple's only), and each scaled to 8064×6048 with its maps to 4032×3024 (ImageIO, high-quality interpolation), as the phone's own 48 MP files weren't at hand. The map is a quarter of the photo's pixels and one channel, 12 MP for a 48 MP photo; a Pixel 8's is far smaller, so Android's 5–25 ms isn't the same amount of work.

| 48 MP photo | Before | After |
|---|---|---|
| ISO gain map | about 215 ms: ImageIO's read 12, byte-at-a-time copy 25–33, RGBA loop 28–31, q98 JPEG encode 62–69, JPEG decode 52–61, scale 17, encode 11, join 0 | **59–66 ms**: read and turn upright 27–34 (ImageIO 12, copy 1, turn 18–19), decode to RGBA 4, scale 17–18, encode 11, join 0 |
| Apple gain map | about 230 ms: the same, with Apple's table in the loop | **74–80 ms**: read 38–44 (the table loop and turn 29), decode 4, scale 17–18, encode 14 |
| Whole HD render (`HD` line) | 901 ms (ISO), 1015 ms (Apple) | 744 ms, 821 ms |
| Whole Original render | 613 ms, 662 ms | 450 ms, 492 ms |

- **Where the time went:** the JPEG round trip, about 55% (a q98 encode of the full 12 MP map and its decode at render), then the copy and the RGBA loop, about 25%.
- **The fix:** the map is copied out of ImageIO with one `memcpy`, through Apple's table in a one-channel loop, and turned upright by a Skia draw; it stays one-channel pixels until the render, which reads it as RGBA with no decode.
- **Output:** the rendered map differs from the old one only by the q98 JPEG's loss it no longer has: 46–52 dB PSNR on these photos (simulator), within 4 per pixel on `GainmapPixelsTest`'s maps in all eight orientations, and every Apple table value exact.
- **Tried:** Skia's table colour filter in the same draw instead of the loop: 68 ms for the turn against 29.
- **What's left** is the size of the map: scaling 12 MP to the HD share (17 ms) and reading it. A smaller map would change the output (THUMBNAILS.md keeps the map's share of the photo), so it isn't done here.

### The shared writer against Android's encoder

`benchmarkHdrFinalImages` (`-e hdrBench true`, plus `-e hdrSynthetic true` for a generated 4032×3024 Ultra HDR photo with fine noise and a smooth gain map): the HD final image four ways, three rounds in rotating order. The pipeline rows are the whole render (decode, scale, encode); Android's rows are only `compress` of the same scaled pixels, so compare each pair's difference, not the rows across.

| Device | Input | Pipeline SDR WebP | Pipeline SDR JPEG | Shared Ultra HDR | Android: SDR / Ultra HDR `compress` | Measured |
|---|---|---|---|---|---|---|
| Pixel 5 | Synthetic 12 MP | 2198 kB, 2.65–2.72 s | 1552 kB, 280 ms | 1568 kB (+16 kB), 294–304 ms (+14–24 ms) | — / 1566 kB, 153 ms (the SDR row kept the gain map, see below) | 2026-11-16 |
| Pixel 8 | Synthetic 12 MP | 2198 kB, 2.25–2.30 s | 1552 kB, 242–248 ms | 1568 kB (+16 kB), 252–260 ms (+6–12 ms) | 1552 / 1567 kB, 137–141 / 140–144 ms | 2026-11-17 |
| Pixel 8 | Camera photo, 2.0 MB | 576 kB, 1.22–1.23 s | 862 kB, 161–199 ms | **880 kB (+18 kB, 2%)**, 167–183 ms | 862 / 879 kB, 91–92 / 91–92 ms | 2026-11-17 |
| Pixel 8 | Camera photo, 2.0 MB | 653 kB, 1.21–1.22 s | 978 kB, 164–172 ms | **998 kB (+20 kB, 2%)**, 168–170 ms | 978 / 997 kB, 93–98 / 96–97 ms | 2026-11-17 |

The shared writer costs about 5–25 ms for decoding, scaling and encoding the gain map and joining; Android's native encoder hides almost all of that. On two real Pixel 8 camera photos (4032×2268, both Ultra HDR) the gain map adds **18–20 kB, 2%** of the HD image, and the shared writer's file is within 1 kB of Android's own Ultra HDR encode, though it writes the gain map as a 3-channel JPEG.

The Pixel 5 row's Android SDR figure, measured before 2026-11-17, is left out: `Bitmap.createScaledBitmap` carries a gain map over on Android 14+, so the benchmark's "SDR" encode still wrote it (the same size as the Ultra HDR one). The benchmark now clears it. The pipeline was never affected: it drops the decoded gain map before any encode.

**Decided 2026-11-16: no HDR at Standard.** Standard is for small and fast; HD and Original keep HDR. Reopen if a quality-matched comparison (JPEG quality chosen to look like today's WebP) shows the gap is much smaller.

## Images

`ImagePipelinePerfBench`: `createMediaImages` on generated 12 MP (4000×3000) and 48 MP (8000×6000) photos, and the bare Lanczos step. Median of 3, with peak native memory. OPTIMIZE.md, "Image pipeline on an Android phone", says how to run it; with `run-as`, the results are in the test app's `cache/image-bench.txt`.

| Case | Pixel 5 (2026-11-16) | Pixel 8 (2026-11-12) | S23+ (2026-11-11) | Peak native, Pixel 5 | iPhone 15 (2026-11-20) | Peak footprint growth, iPhone 15 |
|---|---|---|---|---|---|---|
| 12 MP JPEG, Standard | 866 ms | 771 ms | 592 ms | +58 MB | 320 ms | +138 MB |
| 12 MP JPEG, HD | 2935 ms | 2437 ms | 1965 ms | +85 MB | 1274 ms | +136 MB |
| 12 MP HEIC, Standard | 1691 ms | 1813 ms | 975 ms | +58 MB | 325 ms | +99 MB |
| 12 MP HEIC, HD | 3718 ms | 3306 ms | 2388 ms | +87 MB | 1226 ms | +96 MB |
| 48 MP JPEG, Standard | 1080 ms | 1001 ms | 719 ms | +58 MB | 378 ms | +149 MB |
| 48 MP JPEG, HD | 3386 ms | 2852 ms | 2397 ms | +231 MB | 1542 ms | +424 MB |
| 48 MP HEIC, Standard | 3279 ms | 4562 ms | 1695 ms | +241 MB | 400 ms | +110 MB |
| 48 MP HEIC, HD | 5690 ms | 6353 ms | 3180 ms | +231 MB | 1277 ms | +287 MB |
| Lanczos 4000×3000 → 2048×1536 | 596 ms | 203 ms | 99 ms | +12 MB | — | — |
| Lanczos 2048×1536 → 1080×810 | 31 ms | 101 ms | 37 ms | +3 MB | — | — |

The iPhone 15 columns: `MediaBenchmarks`, debug Kotlin framework (the command's old `-configuration Debug`, #2587), median of 3, with the first run's growth of the app's memory footprint (Android's column is native memory only, so they don't compare exactly). Generated photos; the 48 MP rows ran at thermal 1. At Original, 12 MP took 327 ms (JPEG) and 370 ms (HEIC), 48 MP 402 ms and 413 ms, each +135–149 MB.

On the release framework (iPhone 15 Plus, `72ec60b0c`, 2026-11-24) the generated photos barely move, because decoding and scaling are ImageIO and vImage: 48 MP HEIC 502 ms at Standard and 1188 ms at HD, 48 MP JPEG 492 and 1169 ms.

**Real photos on the iPhone 15** (the owner's, HEIC unless noted; median of 3, thermal 1; debug framework):

| Photo | Standard | HD | Original | Peak footprint growth, Standard / HD |
|---|---|---|---|---|
| 8 MP JPEG (2160×3840) | 233 ms | 792 ms | 250 ms | +0 / +89 MB |
| 12 MP (3024×4032), 5 photos | 285–452 ms | 942–1560 ms | 303–485 ms | +22–135 / +94 MB |
| 24 MP (4284×5712), 1 photo | 328 ms | 1292 ms | 350 ms | +75 / +251 MB |
| 48 MP (6048×8064), 3 photos | 381–394 ms | 1429–1503 ms | 407–419 ms | +93–132 / +281–282 MB |

No night shot or panorama was measured. Display, from `DisplayDecodeCheckTests` (2026-11-20, run 1): a full-size decode of a 48 MP JPEG peaks at **+563 MB**; a 480 px thumbnail shown from a 48 MP photo is **+6 MB** (JPEG), **+7 MB** (HEIC) and **+1 MB** (PNG).

The Pixel 8 and S23+ columns are from #2364 and OPTIMIZE.md. The 48 MP HEIC fixture is about 3–4× a real camera HEIC, which inflates its decode. #2364 also has real Pixel photos: about 1.1 s at Standard, 2.8 s at HD and 1.1 s at Original for 9 MP.

## Decisions, and when to reopen them

- **AAC audio is copied, not re-encoded, on Android** (2026-11-16).
  - **Why:** Android has no hardware AAC encoder, and its software codecs cross into a separate media process for every 1024-sample frame. Re-encoding 83 s of audio took 15–27 s, longer than the whole hardware video path, so it set the pace of every export.
  - **Kept:** plain AAC-LC with up to two channels, the audio every phone records, is copied. Anything else is re-encoded.
  - **Cost:** a copied track keeps its bitrate. That's 192 kbps from a Pixel against Standard's 128 kbps, about 2% of the file. Speed matters more.
  - **Reopen when** Android's AAC re-encode of a long video runs well under its video path, at about 20× real time, or when a hardware AAC encoder appears.
- **BLAKE3's rounds loop over local variables** (2026-11-16).
  - **Not fully unrolled:** an unrolled `compress` is one huge method, and Android 14 left it interpreted, about 20× slower. Keep the method small.
  - **Speed:** about 45 MB/s per core on a Pixel 5 and 55 MB/s on a Pixel 8. This is what the JVM and web run.
- **Android hashes BLAKE3 natively** (2026-11-16).
  - **How:** `Blake3Hasher` is still the one class every platform and caller uses. On Android it runs the official C implementation (`homebase-blake3`: BLAKE3 1.8.7, NEON on 64-bit and 32-bit ARM, `-O3`) through JNI. The library adds about 27 KB on arm64 and 19 KB on 32-bit ARM. A library that doesn't load is logged and the Kotlin port takes over.
  - **Speed:** 453–933 MB/s against 44 MB/s for the Kotlin port on a Pixel 5, 10–21×.
  - **Segmenting:** at this speed, separate hasher threads no longer paid for themselves. The plaintext is hashed inline, and the ciphertext on the writing thread.
  - **Who gains:** segmenting, Photos' hash stage (a 226 MB video in about 0.25 s instead of 5 s) and Filesync.
  - **Proof:** the official vectors (`IncrementalHasherTest`, shared into the device tests) run on a phone, as a 64-bit and as a 32-bit app. `Blake3NativeDeviceTest` also checks it against the Kotlin port across block, chunk and tree boundaries.
- **Copy picked and shared files with a 1 MB buffer** (2026-11-16). A `content://` stream is served by another process, one round trip per read, so Java's 8 KB default copied 3–6× slower on a Pixel 5. `copyInLargeChunks` is used wherever Android copies a stream to a file: the picked file's cache copy, shared files, files opened with the app, and saves to the gallery.
- **Our own TS → MP4 remux instead of ffmpeg on Android** (2026-11-16). Saving a received HLS video was ffmpeg's last job on Android. Media3 Transformer copies correctly but takes 5.4 s for 83 s of video; the platform's MediaExtractor + MediaMuxer take 3.4 s and drop the last frame. Both pay per sample through the framework. `TsToMp4` (shared Kotlin, like the segmenter) reads the TS twice: once to size the samples and build the index, then once to write the file with the index up front. It matches ffmpeg on the desktop and keeps every frame.
- **Media3's MP4s lost 400 kB of padding** (2026-11-16). Media3's muxer reserves about 400 kB at the front for a streamable index and leaves it as a `free` box, so a 6 s clip compressed to 1221 kB instead of 822 kB. Nothing here streams an MP4 progressively (payloads are decrypted whole, and the segmenter finds the index anywhere), so the index now goes at the end.
- **Our own GIF codec instead of ffmpeg** (2026-11-16). Android has no GIF encoder, and shrinking oversized GIF stickers was ffmpeg's last job there that nothing else could do. `Gif.kt` (shared Kotlin, every platform) decodes, scales by area averaging, builds one palette from the pixels that change, and writes only each frame's changed rectangle, as the ffmpeg filters did. Scaling and colour mapping run on four frames at once; decoding and writing stay in order.
  - **Smaller output:** 15–30% below ffmpeg's at every step, so a sticker more often fits at the first, best-looking step.
  - **Memory:** a few frames, against ffmpeg's 285 MB for a 300-frame GIF.
  - **Speed:** faster than ffmpeg when scaling, which is most steps; about 1.4× slower when no scaling is needed, in the LZW loop (Kotlin against C).
  - **Considered:** gif.kt (com.shakster:gifkt, MIT, Kotlin Multiplatform) encodes with a palette per frame and doesn't scale or lower the frame rate, so the shrinker would still need its own code for both, plus about 4,500 lines to maintain.
  - **Reopen** if the no-scaling step shows up as slow in practice: LZW is then the place to look.
- **Read files in full chunks** (2026-11-16). Okio's `read` returns at most one 8 KB segment, so `readFileAsFlow` asked for 256 KB and emitted 8 KB, copied and handed across threads each time. Filling each chunk made reading 27 MB 10× faster on a Pixel 5, for every upload and hash that reads a file.
- **Photos reads a photo's EXIF and a video's location through one shared reader, not in other passes** (2026-11-18).
  - **Why:** the EXIF came out of the thumbnail decode and the video's location out of the encrypt pass, through hooks on the shared upload code that only Photos used, and a hashed copy was read in full just for a transcode's location. One `MediaMetadataReader` now reads every photo's EXIF and every video's location, and `MediaMetadataStripper` strips every photo.
  - **Cost on a Pixel 5, camera files:** a video's location costs 16–20 ms from the media library and 8–19 ms from a file, against 1–6 ms of feeding the old reader during encryption; the encrypt pass itself is 0.2–0.4 s for 10 MB and about 4 s for 304 MB. A photo's EXIF costs 0–14 ms more per photo than reading it from the image the thumbnails had open, depending on the photo.
  - **Done to get there:** the first version opened the file for each box header and cost 50–88 ms from the media library. `FileOperationsProvider.openRanges` now opens a file once for positioned reads and gives its size, and `readMoov` reads 256 KB windows: one open and two reads for a camera's video. HDR gain-map reads use the same handle.
  - **Reopen** if 16–20 ms per video matters at library scale: what's left is the one open through the media process.
- **Our own segmenter rather than ffmpeg's** (2026-11-16). It's faster with the hashes included, it reads the file once, and it never re-encodes portrait video. It must keep the same cuts and decoded frames as ffmpeg's; `HlsSegmenterTest.theSegmentsAndDecodedFramesMatchFfmpegsOwnHls` checks that.

- **iOS compresses with an AVFoundation reader and writer, not an export session** (2026-11-19).
  - **Why:** `AVAssetExportSession` has no bitrate setting. Its presets encoded Standard (720p) at about 8 Mbps, 3.2× the 2.5 Mbps target, on every size preset; iPhone videos would be 3× Android's and cross the 5 MB HLS line sooner. The reader/writer asks the hardware encoder for the same bitrate as Media3 (`encoderVideoBitrate`) and lands on it.
  - **Also learned:** the size presets don't override a video composition's `renderSize`, so they weren't the problem; a rotation written by ffmpeg has no translation and must be moved back onto the canvas, or the picture is blank; in an MP4, AVAssetWriter writes a kept location and capture time as 3GPP `loci` and `date` boxes, not Apple's keys.
  - **Reopen** if Apple adds a bitrate setting to export sessions.
## History

Where each measurement began, against now, and the changes that made the difference. The reasons behind them are in the decisions above.

**Segmenting** (ours / ffmpeg)

| Device | Input | First version | Now |
|---|---|---|---|
| Pixel 8 | HDR phone video, compressed | 9.6 s / 1.9 s | to measure (0.78–1.18 s / 1.50–2.08 s before native BLAKE3; the stand-in is 0.65–0.99 s / 1.68–1.81 s with it) |
| Pixel 5 | Stand-in | 23.8 s / 1.0 s | 0.77–0.90 s / 0.87–1.03 s |

- **TS packets written straight to the output:** the first version allocated a 64 KB buffer for every 188-byte packet.
- **Kotlin BLAKE3, rounds looped over local variables:** fully unrolled, it was too big for Android 14 to compile and ran interpreted, which made the Pixel 5's first version 23.8 s.
- **Full read chunks:** reading 27 MB went from 0.64 s to 0.06 s on the Pixel 5.
- **A primitive decode-order sort, and reading, muxing and writing overlapped.**
- **Native BLAKE3:** hashing stopped being the limit, so it runs inline instead of on separate threads.

**Compression** (Pixel 8, HDR phone video, Standard, Media3): about 38–45 s at first, 13.9–15.6 s now, from copying AAC instead of re-encoding it with Android's codecs (see Audio).

**BLAKE3 in Kotlin** (the port desktop, iOS and web run; Android runs native now)

| Where | First version | Now |
|---|---|---|
| Desktop JVM | 97 MB/s | 141 MB/s |
| Pixel 8 | about 34 MB/s | not measured (about 55 MB/s fully unrolled) |
| Pixel 5 | not measured | 44 MB/s |
