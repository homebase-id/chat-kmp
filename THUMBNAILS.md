# Thumbnails and media images

How chat-kmp turns a photo into the images people see. Read this before changing anything that creates, sizes, scales, encodes or picks an image, or strips its metadata. Code that contradicts it is a bug or a design change: stop and ask before writing it (see `CLAUDE.md`, "User uploads").

> **Status (2026-11-19).** This is the agreed design, and `main` runs it: the table, the 10% band and the 1.5 rule (`MediaImagePlan.kt`), the decode-once pipeline, and native resampling on both phones. Everything not built yet is listed in [To do, and what isn't settled](#to-do-and-what-isnt-settled) at the end.
>
> | Issue | What it covers |
> |---|---|
> | #2221 | Goals for the pipeline |
> | #2230 | Spec for the settings and the table |
> | #2235 | Fixes from review of the pipeline and the table (closed) |
> | #2236 | The resampler (closed) |
> | #2301 | Native resampling on the phones (closed, built) |

## Contents

1. [The goal](#the-goal)
2. [What's settled](#whats-settled)
3. [The three settings](#the-three-settings)
4. [The table](#the-table)
5. [Why these resolutions](#why-these-resolutions)
6. [Skipping a thumbnail too close to the next image](#skipping-a-thumbnail-too-close-to-the-next-image)
7. [Why these qualities](#why-these-qualities)
8. [Changing the table](#changing-the-table)
9. [Working out the sizes](#working-out-the-sizes)
10. [Rules for edge cases](#rules-for-edge-cases)
11. [Worked examples](#worked-examples)
12. [Byte limits](#byte-limits)
13. [Making the pixels](#making-the-pixels)
14. [Colour](#colour)
15. [HDR](#hdr)
16. [Metadata](#metadata)
17. [Formats](#formats)
18. [Where each caller lands](#where-each-caller-lands)
19. [Showing the images](#showing-the-images)
20. [Wire format and older clients](#wire-format-and-older-clients)
21. [Video](#video)
22. [Live and motion photos](#live-and-motion-photos)
23. [How others do it](#how-others-do-it)
24. [Testing](#testing)
25. [Decisions we made, and the alternatives we rejected](#decisions-we-made-and-the-alternatives-we-rejected)
26. [To do, and what isn't settled](#to-do-and-what-isnt-settled)
27. [Appendix: the 1.5 rule on real cameras](#appendix-the-15-rule-on-real-cameras)

## The goal

**Make the best possible thumbnails on iOS and Android, using as little of the phone as possible. Still in a unified API that spans all platforms including JVM and WASM.**

### Why the phones come first

The photo library is synced from the phones. Homebase Photos backs up every photo on an iPhone or Android phone, often thousands of them, in short background windows, on battery, while the phone is doing other things. That's where nearly all image work happens, and where it costs the most.

Thumbnails are made on that phone, and they're encrypted. The server can never regenerate them, so whatever the phone uploads is what every client sees, forever. Getting them wrong can only be fixed by generating and uploading them again.

So, on iOS and Android:

1. **Scaling quality is paramount.** Thumbnails must be as sharp and clean as they can be, with no aliasing, moiré or blockiness. The scaler is the part that decides this.
2. **Use native code where it gives an advantage.** That means native APIs where possible, such as ImageIO and Accelerate on iOS and `ImageDecoder` on Android, and a native library where the platform has nothing good enough. "Advantage" means measurably better quality, speed, memory or battery. Native code that isn't better buys nothing. If there's a library that works as good as native code, we'll prefer a library
3. **Use the phone's resources as efficiently as possible:**
   - **Read and decode each image once.** Never read the same file four times to make four thumbnails.
   - **Decode only as large as the largest output needs.**
   - **Keep memory bounded:** no extra full-size copies of the pixels, even for 48 MP and larger photos.
   - **Keep CPU low:** no wasted resampling, and no re-encoding that gains nothing.

### The other platforms

Desktop and web follow the same table, rules and quality bar, so every platform produces the same sizes. They make far fewer images, though, so speed and memory matter less there. Shared code is fine, even if it's slower. Image quality should preferably be equally good on JVM & WASM.

### What "good" means everywhere

- **Readable and sharp:** screenshots stay readable on Standard, on a phone and on a 2× desktop monitor.
- **Predictable size:** bytes come from pixels and quality chosen per setting, never from byte budgets that silently wreck quality.
- **Never regress:** everything chat-kmp does well today keeps working. #2230 has the checklist.

## What's settled

These are agreed. Change one only with the evidence described in [Changing the table](#changing-the-table).

- **Three settings:** Standard, HD and Original, as in [The three settings](#the-three-settings).
- **The table:** sizes and qualities for every row and setting, as in [The table](#the-table).
- **Sizing:** long edge, plus a minimum short edge and a longest edge allowed, worked out with integer math before any pixels are touched.
- **Never upscale.** A row within 10% of the source is made at the source size, with no scaling.
- **No thumbnail too close to the next image.** In every setting, a thumbnail is kept only if the next bigger image is at least 1.5× its long edge. When the untouched file is the payload, the largest thumbnail always stays. See [Skipping a thumbnail](#skipping-a-thumbnail-too-close-to-the-next-image).
- **Only three byte limits:** the tiny's 768 bytes, 1 MiB per thumbnail (the server's), and none on the final image. Over 1 MiB, a thumbnail shrinks at the same quality.
- **Pixels:** decode once, scale from largest to smallest, halve while the image is at least 4× too big, then a Lanczos-class resampler for the last 2–4×. On phones the decoder may reduce first, but only while it leaves Lanczos the last 2× (rule 2 under [How to resize well](#how-to-resize-well)).
- **Colour:** keep wide-gamut colour, and put no colour profile on sRGB images or the tiny.
- **HDR:** videos keep it at Original only, because only the untouched file can be HDR and still play everywhere. Photos keep it wherever the file is kept as it is; a re-encoded photo is WebP, which has no gain map. See [HDR](#hdr).
- **Live and motion photos:** the motion is kept in every setting, as an SDR clip sized like any video (720p, 1080p). See [Live and motion photos](#live-and-motion-photos).
- **Metadata:** the calling app decides whether a final image or video keeps its location and other metadata, through a required keep-or-strip parameter. The library never decides. Thumbnails never carry metadata.
- **Display:** every view shows the smallest image that covers the area it's drawn in, allowing 10% of stretch (40% for grid tiles), and never loads an untouched file in place of a thumbnail. See [Showing the images](#showing-the-images).
- **Wire codes:** Standard records nothing, HD records `"hd"`, and Original records `"high"`.

## The three settings

| Setting | What people expect | Photo | Video |
|---|---|---|---|
| **Standard** (Chat's default) | Looks good, quick to send, screenshots readable | 2048 px, WebP q60 | 720p |
| **HD** (Moments' and Feed's default) | Stays sharp when zoomed | 4096 px, WebP q80 | 1080p |
| **Original** | The exact file | The file, untouched | 1080p, as HD; in Photos only, the file untouched plus a 1080p copy for playback (see [Video](#video)) |

**Per app.** Chat, Moments and Feed each have a photo setting and a video setting, on their pages in Settings → Apps (`UPLOADS.md` section 5); Photos has its own two ([Where each caller lands](#where-each-caller-lands)). Outside Photos a video setting is Standard or HD, since Original there is HD's 1080p.

**Names.** Every screen uses exactly these names: chat, Moments, the share sheet, settings, badges and Photos. They're **Standard**, **HD** and **Original**, in every language, all from one place (`MediaQualityLabels.kt`). Descriptions quote this table's numbers, for example "Photos up to 2048 pixels". Change the table, and its names and descriptions change with it.

**Why three.** Two settings forced a choice between "small" and "the exact file". The old "High" really meant the exact file, but it was badged "HD". People who want sharp photos without multi-megabyte originals had no setting. Three settings match what WhatsApp, Signal and Google Photos offer (see [How others do it](#how-others-do-it)).

## The table

All sizes are WebP. In each column, the last filled row is that setting's **final image**, "the photo". Everything above it is a thumbnail.

| Row | Long edge | Minimum short edge | Longest edge allowed | Standard | HD | Original |
|---|---|---|---|---|---|---|
| Tiny (768 bytes max) | 20 | – | 20 | q76 | q76 | q76 |
| Small | 320 | 240 | 640 | q70 | q80 | q80 |
| Medium | 640 | 480 | 1280 | q70 | q80 | q80 |
| Large | 1080 | 810 | 2160 | q70 | q76 | q80 |
| Extra large | 2048 | 1080 | 8192 | **q60, final** | q70 | q76 |
| High definition | 4096 | 2160 | 8192 | – | **q80, final** | – |
| Original file | – | – | – | – | – | **Untouched, final** |

**Stickers** are outside the table: their final image is at most **512 px** on the long edge, in every setting. A still sticker over 512 px is scaled to exactly 512 px (no 10% band), and its thumbnails are planned as if its file were that size, so the 512 px thumbnail stays: views stop a sticker at its largest thumbnail. A sticker of 512 px or less, and an animated one (GIF, animated WebP, APNG), keeps its file. 512 px is a sticker drawn at 180 dp on a 3× screen; the background remover's cut-outs already stop there.

Words used in this document:

| Word | Meaning |
|---|---|
| **Source** | The file the user picked, at its displayed size after EXIF rotation. |
| **Tiny** | The 20 px WebP embedded in the file's metadata (`previewThumbnail`), shown while the real image loads. It is stored plain in every app, on encrypted files too, so the server can see it; encrypting it is a later change (`UPLOADS.md` section 7). |
| **Thumbnail** | A smaller image stored next to the payload, so clients don't download the whole photo. |
| **Final image, or "the photo"** | The payload: what the recipient saves or zooms into. |
| **Row** | One line of the table. |

## Why these resolutions

Each row has a job. A change to a row should show that the row still does its job, or does a more important one better.

| Row | Its job | Why this size |
|---|---|---|
| **Tiny, 20 px** | A placeholder on the first frame, before anything downloads | Enough for the right colours and shape, and small enough to embed in every file's metadata within 768 bytes. Never contains a color map |
| **Small, 320 px** | Grid cells and small previews | A phone grid's tiles are 270–330 px, and grids allow 40% of stretch, so phone grids use this row. A small rise here costs bytes on every photo in the library. |
| **Medium, 640 px** | Chat bubbles on phones | A phone bubble is about 600–900 physical pixels wide. |
| **Large, 1080 px** | Full phone width, and bubbles on desktop | Matches the width of most phone screens. |
| **Extra large, 2048 px** | Standard's photo, and a big thumbnail in HD and Original | **Screenshots need pixels.** At the old 1600 px, a phone screenshot was 738 px wide, and small text blurred; at 2048 it's 1080 px wide and readable. In HD and Original, it's the thumbnail desktop bubbles and full-screen views use first. |
| **High definition, 4096 px** | HD's photo: sharp when zoomed | The same as WhatsApp HD and Signal High. At 4096×3072, about 12.6 MP, it's close to Google Photos' 16 MP storage saver. |
| **Original file** | The exact file | Nothing is lost. It's the only choice for people who want their camera's file. |

**Why size by the long edge, with a minimum short edge and a longest edge allowed:**

- **The long edge alone** keeps sizes predictable, but turns odd shapes into slivers. A 1179×8000 screenshot at 320 on the long edge is 47 px wide.
- **The short edge alone,** which is what Immich does, handles odd shapes. But sizes become unpredictable: a panorama's "250 px" thumbnail can be 3000 px long.
- **So both, with a cap.** Aim for the long edge, grow until the short edge reaches its minimum, and never pass the longest edge allowed. That keeps a sliver useful and a panorama bounded.
- The minimum is ¾ of the long edge, so ordinary 4:3 photos are unaffected, and 16:9 and 3:2 photos grow slightly, which is intended. For example, 4000×2250 gets 427×240 instead of 320×180.

## Skipping a thumbnail too close to the next image

**The rule.** For every caller and setting, a thumbnail is kept only if the next bigger image a viewer could load, meaning the next kept thumbnail or the final image, is at least **1.5× its long edge**. The planner walks down from the top and always keeps the smallest thumbnail. What the walk starts from is the only difference between callers:

- **The pipeline makes the final image** (Standard and HD): the walk starts from the final image.
- **The untouched file is the payload** (Original, so Photobase backup, Vault and chat at Original; stickers of 512 px or less, animated images, SVGs, PDF and video posters): the largest thumbnail always stays, and the walk starts from it. Pixels don't predict an untouched file's bytes: a 1500 px PNG screenshot can be 2 MB against its 100 kB thumbnail, and viewers never step up to a large Original. So the largest thumbnail is the best image most views ever load.

It's integer math on the planned sizes, so a skipped thumbnail is never resized, encoded, encrypted or uploaded.

```text
above = the final image's long edge, or none when the file is the payload
for each thumbnail, largest first (the smallest is always kept):
    if above is none or above × 2 >= thumbnail × 3:   keep it; above = its long edge
    else:                                             skip it
```

**Why.** Our server can't see the photo, so it can't make the sizes, as Telegram's does. The sender encodes, encrypts and uploads every thumbnail, the server stores it, and every recipient's device may sync it. A thumbnail earns that cost only when a viewer loads it instead of the bigger image above it, and then it saves the difference between the two. When the two are close, it costs nearly a whole extra photo and saves little.

The table made exactly that case for tall and wide photos. The Large row's minimum short edge (810) stretches a 9:16 photo to 810×1440, only 1.42× below Standard's 2048. A 9:16 Pixel photo sent at Standard, measured on the phone:

| Image | Size | Bytes | Step from the one below (edge / bytes) |
|---|---|---|---|
| Small | 240×427 | 26,658 | |
| Medium | 480×854 | 80,970 | 2.0× / 3.0× |
| Large | ~~810×1440~~ | ~~165,388~~ | 1.69× / 2.0× |
| Final image | 1152×2048 | 231,112 | 1.42× / 1.4× |

That was about 507 kB on the wire for a 231 kB photo. Without the Large thumbnail it's about 342 kB, a third less, and the photo the recipient saves is the same.

**Why 1.5.**

- **It separates today's steps.** Per edge, the table steps 2.0×, then 1.69×, then 1.9× for a 4:3 photo or 1.42× for a 16:9 one. Any threshold between 1.42 and 1.69 removes only the redundant step, and 1.5 leaves a margin on both sides. At 1.7, every 4:3 photo would lose its Medium row.
- **It's about where a thumbnail stops paying for itself.** 1.5× on the edge is 2.25× the pixels. Below it, a thumbnail costs more to send than a view saves: the 810×1440 above cost 165 kB to save 66 kB per view, so it needs about 2.5 views to pay off, while a chat photo is usually seen once or twice. The 480×854 below the final image (2.4×) costs 81 kB and saves 150 kB on its first view.
- **It's in line with common practice.** Responsive-image sets on the web usually step 1.5–2× per edge. Telegram's server-made photo sizes (320, 800, 1280 and 2560 px) step 2.5×, 1.6× and 2×.

**Other chat apps.** WhatsApp and Signal upload one compressed image plus a tiny preview inside the message (WhatsApp a small JPEG, Signal a blurhash), so they send about one photo: 362 kB and 243 kB for the photo above. Telegram uploads one image and its servers make the other sizes, which an end-to-end encrypted server can't. With the rule, our 9:16 Standard photo is about 342 kB on the wire, between the two, and its final image measured sharper than both.

**What it doesn't touch.** The tiny is never skipped, and GIFs make no thumbnails anyway; see [GIFs and animated images](#gifs-and-animated-images). In a Photobase library, every 9:16 photo stores one thumbnail less, about 150–200 kB each.

**What it costs a viewer.** A view that wants a size between two kept images now loads the bigger one. For example, a 1000 px view of a 9:16 Standard photo loads the 231 kB final image instead of the 165 kB thumbnail. A view steps up to the final image when no thumbnail covers it (see [Showing the images](#showing-the-images)), and full screen loads it anyway. At Original, the same view loads the 2048 thumbnail instead of the 1440 one.

**Changing the threshold.** The [appendix](#appendix-the-15-rule-on-real-cameras) shows what the rule does to typical cameras, and `ThumbnailLadderTest` pins the same table, so a change shows up there first. Update both, and the [worked examples](#worked-examples).

## Why these qualities

| Setting | Qualities | Why |
|---|---|---|
| **Standard** | q70 thumbnails, q60 photo | **Text needs pixels, not quality:** by eye, text stayed clean at q50. Photos at 2× zoom looked as good at 2048 q60 as at the old 1600 q85, and were smaller: 222 KB against 294 KB median. Thumbnails are viewed smaller than their pixels, so q70 is plenty. |
| **HD** | q80 small thumbnails, q76 Large, q70 Extra large, q80 photo | People chose sharpness. The big Extra large thumbnail can be lower, because the 4096 photo replaces it when it matters. |
| **Original** | q80 small thumbnails, q80 Large, q76 Extra large | People chose the best. The thumbnails are all they see until the full file loads, so they're the highest of the three. |
| **Tiny** | q76, dropping as needed | It is a placeholder. Only its byte limit matters. |

Two conditions apply:

- **The low qualities assume a proper resampler.** Aliasing adds noise, which costs bytes and looks bad at q60. Don't ship these qualities on a bilinear-only scaler (see [Making the pixels](#making-the-pixels)).
- **Not yet checked on real phone photos,** especially faces, skin and night shots. q60 and q70 may go up after #2230's real-photo test.

**Measured on test photos,** 12 stock 12 MP JPEGs plus generated screenshots. These aren't phone photos, so real numbers will probably be higher.

| Median per photo | Bytes | Final image |
|---|---|---|
| Old Standard (320 q84, 640 q84, 1600 q85), with proper resampling | 365 KB | 1600×1200 |
| New Standard | 359 KB | 2048×1536 |
| HD | 1135 KB, of which 742 KB is the photo | Up to 4096×3072 |
| Original | 441 KB of thumbnails, plus the file | The file |

## Changing the table

The table is settled, not frozen. A change should come with:

1. **The reason:** which row's job, or which goal above, it serves better.
2. **Evidence on real phone photos,** recorded in `OPTIMIZE.md`: bytes, plus by-eye comparisons at 1× and 2× zoom, covering faces, night shots and 12, 24 and 48 MP photos. Add a small-text screenshot checked on a phone and on a desktop monitor at 1× and 2×.
3. **The cost:** bytes per photo times a whole library. Small and Medium are on every photo, so a change there multiplies.
4. **The limits still hold:**
   - at most 5 thumbnails;
   - no thumbnail over 1 MiB in normal photos;
   - the tiny within 768 bytes;
   - older clients still read the result.
5. **Updated [worked examples](#worked-examples), the [appendix](#appendix-the-15-rule-on-real-cameras), tests and this document.**

Existing images aren't regenerated, so a change only affects new uploads. That's safe, because every client reads any thumbnail size.

## Working out the sizes

Sizing is pure integer math on the source's **displayed** width and height, after EXIF rotation. Nothing is decoded or scaled at this step. `L` and `S` are the source's long and short edges. Use 64-bit integers.

```text
long = rowLong
if S × rowLong < rowMinShort × L:      # too thin: grow until the short edge reaches its minimum
    long = ceil(rowMinShort × L / S)
long = min(long, rowLimit, L)          # never past the longest edge allowed, never upscale
if long × 10 >= L × 9:                 # within 10% of the source: keep the source size
    long = L
short = max(1, round(S × long / L))
```

Then put `long` and `short` back as width and height in the source's orientation, and apply the rules below. The tiny skips the 10% step: it is always at most 20 px. Last, drop the thumbnails [too close to the next image](#skipping-a-thumbnail-too-close-to-the-next-image).

**Properties that must always hold.** Tests check these on random sizes:

- no output is larger than its source or smaller than 1 px;
- outputs never get smaller going down the table;
- any output, other than the tiny, whose long edge is at least 90% of the source's is exactly the source size;
- every thumbnail but the smallest is at most 1/1.5 of the next image's long edge, counting the final image when one is made.

## Rules for edge cases

| Case | Rule | Why |
|---|---|---|
| Source smaller than a row | **Never upscale.** The row comes out at the source size | Upscaling adds no detail. It costs bytes, and makes the image softer, because the screen resamples it a second time. |
| A row is at least 90% of the source | Make it at the source size, **with no scaling**. Thumbnails and the final image, not the tiny | A 2–10% reduction resamples every pixel, which softens the image, to save at most a fifth of them. |
| Several thumbnails come out the same size | Keep one, at the highest quality among them | Duplicates are wasted bytes. |
| A thumbnail is at least 90% of the next larger one | Drop the smaller; the larger gets the higher quality | Near-duplicates are wasted bytes. |
| Source smaller than every row | Still make one thumbnail at source size | Older clients need a thumbnail; see below. |
| Comparing with the final image | The final image never counts in the 90% rules | Thumbnails must exist even when the final image is the same size, because existing clients only load the payload directly for GIFs (`HomebaseImageLoader.kt`, `THUMBLESS_CONTENT_TYPES`). |
| Final image at least 90% of the largest thumbnail | It gets at least that thumbnail's quality | The photo should never look worse than its own thumbnail. |
| Source already fits Standard or HD, 10% band included | Keep the source if it's JPEG, PNG or WebP, unless re-encoding saves at least a quarter | Re-encoding a file that already fits only adds generational loss, and costs CPU. |
| HEIC source on Standard or HD | Re-encode at source size, without scaling, if it fits | Browsers can't decode HEIC. |
| Source can't be decoded | Send the file with no thumbnails | Better than failing the send. |
| Very thin image | Never below 1 px on either edge | |
| GIF, SVG or animated image, or a sticker of at most 512 px | The file stays as the final image | Re-encoding would break animation or vectors. See [GIFs and animated images](#gifs-and-animated-images). |
| Still sticker over 512 px | Final image at 512 px on the long edge: PNG if it has a transparent pixel, otherwise WebP q80 | "Send as sticker" works on any photo, and a sticker never shows larger than 512 px. Lossless keeps a cut-out's edges. |
| GIF | Tiny only, with no other thumbnails | Clients play the GIF file itself. See [GIFs and animated images](#gifs-and-animated-images). |
| RAW photo (DNG, Apple ProRAW, camera formats) | See [RAW photos](#raw-photos) | |
| SVG | Render the rows from the vector, ignoring the source-size limit, and keep the aspect ratio. If rendering fails, no thumbnails | A vector has no native size, so rendering it larger is free. |

### GIFs and animated images

**GIFs, animated or not, are always sent and stored as the GIF file.** In every setting:

- **The final image is the GIF file, untouched.** Re-encoding with our still-image encoders would freeze an animation on its first frame. A still GIF is also kept, because the format alone can't tell clients whether it's animated.
- **Only the tiny is made, from the first frame.** It reports the GIF's full size, not the tiny's 20 px, because receivers use it to lay out the bubble before the GIF loads.
- **No other thumbnails.** Clients always load and play the GIF file itself: `image/gif` is in `HomebaseImageLoader.THUMBLESS_CONTENT_TYPES`, so they never ask for a thumbnail. That's why a GIF must never be mislabelled as another type. A pasted GIF keeps its `.gif` name so it doesn't become `image/png` and freeze.
- **A pasted animated GIF** offers the choice of sending it as a GIF or as a sticker.

**Other animated images:**

- **Animated WebP** keeps its file as the final image in every setting, because the still encoder would freeze it. It gets the normal still thumbnails from its first frame, so today it shows still in a bubble and only animates where the full file loads.
- **APNG, animated HEIC and animated AVIF** keep their file as the final image too, detected by `ImageFormatDetector.isAnimated`.

**Cost.** A GIF has no small version, so every place that shows it downloads the whole file. That includes Photobase's grid, which otherwise loads only thumbnails. See [To do](#to-do-and-what-isnt-settled).

### RAW photos

RAW files hold the camera's unprocessed sensor data:

- **Formats:** DNG, which covers Apple ProRAW and most Android phones that shoot RAW, plus camera makers' own formats such as CR3, NEF, ARW and RAF.
- **Size:** typically 25–75 MB each.
- **Browsers can't show them,** and every app has to render them before showing them: demosaicing, white balance and tone.

| Where | What we do | Why |
|---|---|---|
| **Photos (Photobase)** | **Back up the RAW file untouched,** like every other original | It's the user's own original, and often the best copy they have. Google Photos, iCloud and Immich all keep RAW files. |
| Thumbnails in Photos | Made on the phone from the rendered image. Use the RAW's embedded preview JPEG when it's at least as large as the largest thumbnail, because it's fast and is the camera's own rendering. Otherwise render the RAW, which ImageIO does on iOS and `ImageDecoder` does for DNG on Android | Rendering a 48 MP RAW is slow and memory-hungry, while the embedded preview is usually ready to use. |
| A RAW the phone can't decode | Back it up untouched, with no thumbnails, like any undecodable file | The file is never lost, and the album shows a placeholder. Android only decodes DNG, not camera makers' formats. |
| **Chat, Standard or HD** | Render it and send WebP at the setting's size, like HEIC | Recipients' browsers and apps can't show RAW. |
| **Chat, Original** | Send the RAW file, with thumbnails if the sending device can decode it | Original means the exact file. |
| Desktop and web | Skia can't decode RAW, so a RAW sent from there gets no thumbnails | Phones are where RAW comes from. |

**RAW+JPEG pairs.** Some camera apps save both a RAW and a JPEG of the same shot:

- **iOS** keeps them as one photo, with the RAW as an extra resource. Photobase backs up the photo resource, the JPEG or HEIC (`IosDeviceChangeSource`), so **today the RAW half of a pair isn't backed up.** A ProRAW photo on its own is backed up, because the DNG is its main resource.
- **Android** saves two separate files, and both are backed up as separate photos.

How pairs should be stored and shown is in [To do](#to-do-and-what-isnt-settled).

## Worked examples

Each cell lists the thumbnails, then the final image after the arrow. They come from the planning script and are exact tests.

| Source | Standard | HD | Original |
|---|---|---|---|
| 4000×3000 | 320×240 q70, 640×480 q70, 1080×810 q70 → 2048×1536 q60 | 320×240 q80, 640×480 q80, 1080×810 q76, 2048×1536 q70 → 4000×3000 q80 | 320×240 q80, 640×480 q80, 1080×810 q80, 2048×1536 q76 → file |
| 4000×2250 | 427×240, 854×480 → 2048×1152 | 427×240, 854×480, 2048×1152 → 4000×2250 | 427×240, 854×480, 2048×1152 → file |
| 1179×2556 (iPhone screenshot) | 240×521, 480×1041 → 1179×2556 | 240×521, 480×1041 → 1179×2556 | 240×521, 480×1041, 1179×2556 → file |
| 1179×8000 (long screenshot) | 94×640, 189×1280, 318×2160 → 1179×8000 | 94×640, 189×1280, 318×2160 → 1179×8000 | 94×640, 189×1280, 318×2160, 1179×8000 → file |
| 12000×4000 (panorama) | 640×213, 1280×427, 2160×720 → 3240×1080 | 640×213, 1280×427, 2160×720, 3240×1080 → 6480×2160 | Same thumbnails → file |
| 1100×825 | 320×240, 640×480 → 1100×825 q70 | 320×240, 640×480 → 1100×825 q80 | 320×240, 640×480, 1100×825 q80 → file |
| 1200×900 (band edge) | 320×240, 640×480 → 1200×900 q70 | 320×240, 640×480 → 1200×900 q80 | 320×240, 640×480, 1200×900 q80 → file |
| 1201×901 (just outside) | 320×240, 640×480 → 1201×901 q60 | 320×240, 640×480 → 1201×901 | 320×240, 640×480, 1201×901 → file |
| 2275×1706 (band edge) | 321×241, 641×481, 1081×811 → 2275×1706 | 321×241, 641×481, 1081×811 → 2275×1706 | 321×241, 641×481, 1081×811, 2275×1706 → file |
| 2276×1707 (just outside) | 320×240, 640×480, 1080×810 → 2048×1536 | 320×240, 640×480, 1080×810 → 2276×1707 | 320×240, 640×480, 1080×810, 2048×1536 → file |
| 4551×3413 / 4552×3414 (HD band edge) | … → 2048×1536 | … → 4551×3413, and 4096×3072 just outside | … → file |
| 600×450 | 320×240 → 600×450 | 320×240 → 600×450 | 320×240, 600×450 → file |
| 200×150 | 200×150 → 200×150 | 200×150 → 200×150 | 200×150 → file |

A thumbnail less than 1.5× below the next image is [skipped](#skipping-a-thumbnail-too-close-to-the-next-image), so one that would duplicate the final image is too, unless it's the only thumbnail. That's why Standard and HD can list fewer thumbnails than Original, where the largest thumbnail always stays. Qualities are omitted where they follow the table directly. The 1100×825 final image keeps q70 because the thumbnail it would have duplicated had it. The 321×241 in the 2275×1706 row isn't a typo: 1706 × 320 / 2275 is just under 240, so the minimum short edge pushes the row up one pixel.

## Byte limits

There are exactly three, and two of them are the server's.

| What | Limit | Where it comes from | When it's over |
|---|---|---|---|
| Tiny | **768 bytes** | Ours. Odin-core rejects the whole upload over 1024 (`ThumbnailContent.MaxTinyThumbLength`) | Lower quality, all the way to q1 if needed, then shrink and check again, down to 1×1. This must be a real guarantee. |
| Each thumbnail | **1 MiB**, less a little for encryption | Odin-core's `ThumbnailDescriptor.MaxThumbnailSize`. Odin-core also allows at most 5 thumbnails (`PayloadDescriptor.MaxThumbnailsCount`), and the table makes at most 4 | **Shrink, keep the quality.** If the 10% rule enlarged it, go back to the row's normal size first. Otherwise shrink by an estimate (about √(limit ÷ bytes), with a margin) and check again. Lower quality only for noise-like images, and never below q60 before shrinking further. |
| Final image | **None** | Odin-core's general payload limit, 50 GB by default | – |

**Why shrink rather than drop quality.** The 1 MiB only bites on HD's and Original's Extra large thumbnail, typically a long screenshot or a very detailed photo. Those settings always have a full-size final image, which the step-up loads when a display needs more pixels. So a slightly smaller thumbnail costs nothing visible, while q40 blockiness would show. Standard's thumbnails never get near 1 MiB.

**Why the tiny drops quality instead.** It's a 20 px placeholder shown while the real image loads, so detail doesn't matter and its size does.

**Why the limits are the same in every setting.** The limits are hard ceilings set by the server, not tuning knobs. The settings already differ in pixels and quality, and a lower limit for Standard would never trigger.

## Making the pixels

One entry point, `renderImages(source, plan)` in `homebase-api`:

1. **Read the displayed size** from the file header, without decoding.
2. **Plan** every output with the integer math above. The planner never touches pixels.
3. **Decode once,** only as large as the largest output needs. On phones, the platform's decoder can shrink during decoding: ImageIO for any format, Android's `ImageDecoder` for JPEG.
4. **Scale from largest to smallest,** each size made from the one above it, and encode each. In a test, chaining was twice as fast as scaling each size from the source, with nearly identical results: 54 dB median difference, and about 0.5% more bytes.

### How to resize well

**What goes wrong.** Shrinking an image means each new pixel stands for a patch of old pixels: at 2×, a 2×2 patch; at 1.5×, a patch one and a half pixels across. A good resizer blends every old pixel in that patch. A cheap one only looks at the few old pixels nearest each new pixel's centre, and skips the rest. Skipped pixels don't disappear quietly. Fine patterns turn into false patterns: moiré on fabric and screens, jagged or broken letters in screenshots, and shimmering fences and hair. That's called aliasing. It also adds noise, which costs bytes, so it makes files bigger as well as uglier.

**How we catch it.** Draw 1-pixel black and white stripes and shrink them. Each new pixel covers some black and some white, so a correct resizer must produce flat grey. A cheap resizer produces stripes or moiré again. That's the checkerboard test and the stripe test in [Testing](#testing). A second test with 8-pixel stripes checks the opposite mistake: a resizer that simply blurs everything would pass the first test, but turns those stripes grey too.

**The recipe.** This is best practice, used by Pillow, libvips and image CDNs:

1. **Plan all sizes first,** with integer math on the upright (orientation-applied) size. Never resize to discover a size.
2. **Decode once.** Let the decoder do a coarse reduction only while it leaves Lanczos at least the last 2×, as libvips and Pillow do: a decoder's shrink is a block average, and alone it aliases fine detail like a 2×2 average (Android's JPEG 2× left 3-px stripes at a spread of 60). That's ImageIO on iOS, never under 2× (1.43× leaves a stripe spread of 20, 1.34× of 30), and JPEG decoding on Android, which can shrink by 2, 4 or 8. Never use decoding that skips pixels or scales bilinearly, which is Android's HEIC, PNG and WebP sampling and its `ImageDecoder.setTargetSize`. Over 100 MP, iOS decodes smaller as a memory guard, and over 50 MP Android's JPEG decoder keeps halving, but neither below what the largest output needs. Android has no guard: measured on a phone, `setTargetSize` decodes at full size and then scales bilinearly, so it aliased (stripe spread 74) and peaked higher than a full decode (48 MP HEIC: 358–408 MB against 304 MB). So Android decodes HEIC, PNG and WebP at full size, and JPEG only by its own 2, 4 or 8. iOS's guard keeps the rule too: where it can't leave ImageIO a 2× step, the photo decodes in full and Lanczos makes the whole step. So the iPhone's 24 and 48 MP photos decode in full when they're less than 4× too big, and HD on a 48 MP photo (8064 → 4096) is all Lanczos.
3. **Filter with premultiplied alpha.** Blending transparent and opaque pixels without premultiplying gives dark or coloured fringes around cut-outs and stickers.
4. **While the image is at least 4× too big, halve it** by averaging each 2×2 block. That's exact, cheap and blends every pixel. Not at 2×: a 2×2 average lets 40–70% of the detail just above its new limit through, so as the last step it aliases. That was the 240-px thumbnail of every 16:9 photo (854×480 → 427×240), about 1 dB worse than Pillow on real photos. Pillow (`reducing_gap=2.0`) and libvips stop halving at the same point. A phone decoder's own reduction follows the same gap (rule 2).
5. **Do the last step, up to 4×, with a Lanczos-3 filter whose width grows with the reduction.** It blends the whole patch and keeps edges crisp. It runs the pass that shrinks more first, so the in-between copy is the smaller one, and pauses every 8 ms so the web page, where it shares the UI thread, keeps drawing. The phones run it natively on the bitmap's own pixels (Accelerate on iOS, `stb_image_resize2` on Android), so there's no heap copy and no softer fallback; desktop and web run the shared Kotlin Lanczos. Mitchell is an acceptable alternative if it passes the same tests: slightly softer, with less ringing around hard edges like text. Fixed-size filters (bilinear, or Skia's cubic) and a plain box average fail the test; see the table below.
6. **Chain from largest to smallest.** Each size is made from the pixels of the size above it, never from an encoded, lossy file.
7. **Don't resample when it gains nothing.** Never upscale, and make a row at the source size when it's within 10% of it.
8. **Resample in the image's own colour space,** sRGB or Display P3, as nearly every tool does. Resampling in linear light is slightly more correct for bright detail on dark backgrounds, but it costs twice the memory and CPU, so we don't, unless a real-photo test shows a visible gain.
9. **No extra sharpening.** Lanczos is already crisp, and sharpening adds halos around edges and costs bytes.
10. **Encode each size once,** from its pixels, at its quality. Never re-encode a lossy result to make it smaller.

### Scaling: halve, then a proper resampler

- **While an image is at least 4× too big, halve it.** An exact 2× bilinear step averages every pixel, and it's cheap, but it must never be the last step.
- **The last step, up to 4×, needs a resampler whose reach grows with the reduction,** such as Lanczos-3. This is the step real photos almost always end on: a 12 MP photo to 2048 is 1.97×, 2048 to 1080 is 1.90×, and 1080 to 640 is 1.69×.

Results on 1-pixel black and white stripes, which a correct filter turns flat grey. The number is the standard deviation of the output; 0 is perfect, and about 73 means the stripes passed through at full contrast:

| Filter | 4032→2048 (1.97×) | 1080→640 (1.69×) | 3000→2048 (1.46×) | 2560→2048 (1.25×) |
|---|---|---|---|---|
| Bilinear (#2231 as drafted) | 73.4 | 73.3 | 73.8 | 71.1 |
| Skia Mitchell | 69.0 | 69.0 | 69.1 | 69.0 |
| Skia Catmull-Rom | 88.9 | 88.8 | 88.8 | 88.6 |
| Skia bilinear with mipmaps | 73.4 | 73.3 | 73.8 | 71.1 |
| Box (area average), Pillow | 22.5 | 71.3 | 93.3 | 110.4 |
| **Lanczos, Pillow** | **0.9** | **1.6** | **1.4** | **21.8** |

None of Skia's sampling modes is good enough, and neither is a simple area average. Android's `Bitmap.createScaledBitmap` is Skia underneath, so it has the same limits. Lanczos also keeps coarser detail at full contrast, which a blur would not.

Rechecked with square stripes through Skia's linear with mipmaps (2026-11-25): 71 at 1.25×, 73 at 1.97×, 63 at 2.5×, 127 at 3×, 73 at 4.1× and 0 only from 6×. On a photo shrunk about 4× it looked smooth by eye, but it fails the test wherever photos are usually shrunk.

### Block shrinks leave Lanczos the last 2×

Any 2× block shrink, our 2×2 average or a phone decoder's own reduction, aliases fine detail that the step after it can't remove. So a block shrink may only run while it leaves Lanczos at least the last 2×. This is the rule libvips (shrink-on-load "is a simple block shrink and will add quite a bit of extra sharpness ... Leave at least a factor of two for the final resize step") and Pillow (`reducing_gap`, 2.0 for thumbnails, "indistinguishable from fair resampling" at 3.0) follow.

**What we measured** (Pixel 5, November 2026; numbers in `OPTIMIZE.md`):

- **The 2×2 average as the last step** cost the 240-px thumbnails 1.4–2.1 dB on real photos (#2369). Halving now stops at 4× (rule 4).
- **Android's JPEG decoder halving** is the same block average: 3-pixel stripes came out at a spread of 60.2, against 59.9 for a 2×2 average and 5.7 for Lanczos. On real photos it cost 0.9 dB as the final step, and 0.13–0.54 dB even with Lanczos after it at 24 and 48 MP. So the decoder now stops while the decoded size is at least twice the largest output.
- **The price** is memory on photos 2–4× bigger than the largest output: a 48 MP JPEG at Standard or Original decodes in full, 58 → 195 MB at peak and +0.4 s. That's what a 48 MP HEIC always cost (Android decodes HEIC in full), and the phone's highest peak in any case stays 231 MB (48 MP at HD). Android has no memory guard of its own, so over 50 MP (a 64, 108 or 200 MP JPEG) its decoder keeps halving as before rather than decoding 0.4–1 GB, and it never samples past 8, where it would skip pixels.

**Rejected: planning HD at exactly half a 48–50 MP photo** (8064 → 4032, not 4096), so the decoder makes the whole step on a quarter of the pixels. It saved 158 MB at HD, but made the decoder's block shrink the final step: the aliasing above, on every 48 MP HD photo.

**How others choose.** Quality-first tools keep the gap and pay in memory: Immich makes its thumbnails on the server with libvips (and resamples in linear light). Apps that make images on the phone keep them small or skip the derived large image: Ente (end-to-end encrypted, like us) has the OS make a 512 px thumbnail and shows the untouched original at full size; Signal lets the decoder shrink as far as it can (Glide's power-of-two sampling), at 1600 px (Standard) or 4096 px (HD). We make 2048 and 4096 px images on the phone, as a chat app does, at a photo app's quality, so we take the memory cost where it's bounded.

**iOS's memory guard is at 100 MP.** It used to be 24 MP, which made ImageIO halve the iPhone's 24 and 48 MP photos when they were 2–4× too big, and shrink 1.43× for HD on a 48 MP photo, which aliased. At 100 MP they decode in full: on an iPhone 15 (6 GB, a 3 GB per-app limit), three 48 MP photos sent at once peak at 1.09 GB at Standard and about 0.8 GB at HD (OPTIMIZE.md). The guard is a fixed pixel count, not the memory the phone has free, so the same photo always gives the same images. Over 100 MP, it still never makes ImageIO shrink by less than 2×: it decodes in full instead. Measured on an iPhone 15 Plus with a release framework, one photo at a time: a 48 MP HEIC at HD peaks at 1273 MB (820 MB before the guard moved), JPEG at 1112 MB (`OPTIMIZE.md`, "Media on an iPhone"). There's no 4 GB iPhone to measure, so the guard stays a fixed 100 MP, chosen over `os_proc_available_memory()`; a free-memory guard is only worth building if a 4 GB phone shows full 48 MP decodes being killed.

### On the phones: native where it's better

| | iOS | Android |
|---|---|---|
| **Decode** | ImageIO, `CGImageSourceCreateThumbnailAtIndex`: reads HEIC and RAW directly, applies orientation, and decodes only as large as asked | `ImageDecoder`, which applies orientation and reads HEIC directly, with BitmapFactory as the fallback. JPEG shrinks properly while decoding (by 2, 4 or 8); HEIC, PNG and WebP shrinking skips pixels or scales bilinearly, so they decode at full size (#2302) |
| **Scale** | Accelerate's `vImageScale_ARGB8888` with its default Lanczos-3, between the Skia images' own raster pixels (`ImageResample.native.kt`). `kvImageHighQualityResampling` would pick Lanczos-5, which costs more and differs from the other platforms | No system high-quality resampler, so `stb_image_resize2` with a Lanczos-3 kernel through the NDK, on `AndroidBitmap_lockPixels` (`homebase-imageresize`, its own Android library because the KMP Android plugin can't build native code) |
| **Encode** | WebP through Skia's bundled libwebp, since iOS has no system WebP encoder | `Bitmap.compress`, unless a bundled libwebp measures better |
| **Pixel hand-off** | ImageIO's image is drawn straight into the Skia bitmap's native memory (`allocPixels`, then `peekPixels`), never into a Kotlin `ByteArray`, which held the whole decoded image again on the Kotlin/Native heap. The one extra copy left is ImageIO's own decoded `CGImage`, held until the draw finishes | Bitmaps already live in native memory |

The rule on phones: native code wherever it's measurably better in quality, speed, memory or battery, and an existing, proven library before writing our own. As of 2026-11-08 there's no Kotlin Multiplatform library with a proper resampler.

### Desktop and web

Same decode-once pipeline and the same quality bar, on Skia. The last scaling step is the shared Kotlin Lanczos (`LanczosResampler`, in the `kotlinResamplerMain` source set that JVM and web share). Speed matters less here.

A PDF's first page is rendered by PDFBox on desktop, `PdfRenderer` on Android, Core Graphics on iOS and pdf.js on web (`generatePdfThumbnail`). pdf.js is vendored in `webApp/src/wasmJsMain/resources/pdfjs/` and loaded on the first PDF through `odin-pdf.js`; it draws page one on a white canvas and encodes JPEG at quality 0.8, so the call suspends where the other platforms block. A password-protected or damaged PDF gets no page, as everywhere.

### Reading from a file

`createMediaImages(path, fileOps, …)` hands the decoder the file itself, so the encoded file never sits in memory whole: `ImageDecoder.createSource(File)` or a content URI on Android, `CGImageSourceCreateWithURL` on iOS. Every upload through `UserUploadBuilder` (`UploadImages.generate`) uses it: chat, Moments, Vault, stickers and Photos. An iOS Photos-library pick is streamed to a file once per send first, so it takes this path too. On desktop and web, it reads the bytes and takes the byte-array path. Both paths give the same output (`ImageFileSourceContractTest`).

### The contract

Every platform has one interface, `ImageSource` plus `PipelineBitmap`, whose KDoc states the behaviour. That includes the filter quality: 1-pixel detail averages to grey at any ratio, and coarse detail keeps its contrast. The contract tests run the real code on all four platforms (see [Testing](#testing)).

## Colour

- **Wide-gamut photos keep their colour.** A Display P3 photo either keeps its profile or is converted properly; it's never just relabelled as sRGB, which makes it look washed out.
- **sRGB images carry no profile.** An image with no profile is read as sRGB everywhere, and Skia's sRGB profile alone is 456 bytes.
- **The tiny never carries a profile.** In #2231's draft, the profile made up 456 of a 594-byte tiny, and the picture was 92 bytes.

## HDR

There's no HDR setting (decided 2026-11-16). Original already promises the exact file, so an HDR photo or video stays HDR there, as its resolution and metadata do. Most people can't judge an HDR choice, and Google Photos and iCloud keep originals without one.

**Video: HDR at Original only; Standard and HD are SDR.** HDR video is always 10-bit (HDR10, HLG, Dolby Vision), and 10-bit HEVC fails or shows wrong colours on many Android phones and some browsers, so the copy everyone plays has to be SDR.

- **HDR is tone-mapped to SDR,** never just relabelled, which makes it look washed out.
  - **Android (Media3) and iOS (AVFoundation):** tone-map properly.
  - **ffmpeg, so desktop and web:** only relabels, which looks washed out.
- **A Live or motion photo's clip is SDR in every setting,** Original included: the untouched clip is kept for restore, and the viewer plays an SDR copy (see [Live and motion photos](#live-and-motion-photos)).
- **Chat and Moments videos are always SDR,** Original included: a video goes out as it is only when it already is 8-bit SDR H.264 that meets the setting (see [Video](#video)), and everything else is transcoded.
- **Others do the same:** Immich keeps the original and transcodes HDR to an SDR H.264 copy to play. Ente's streams are 720p H.264.
- **Tests:** `Media3VideoCompressorTest.anHdrVideoComesOutAsSdrH264`, `IosVideoCompressorTest.hdrComesOutAsEightBitSdr`.

**Photos: HDR wherever the file is kept as it is.** An HDR photo (Android's Ultra HDR, iPhone HDR) is an ordinary SDR image plus a gain map, so it shows correctly everywhere, and an HDR screen brightens it. It has none of video's playback problem.

- **Kept as it is:** Photos at Original, and any app at Standard or HD when the source already fits (see [Rules for edge cases](#rules-for-edge-cases)). The gain map stays.
- **Kept, metadata stripped** (chat and Moments): the scrubber keeps the gain map.
  - **Ultra HDR JPEG:** its gain map is declared in the main image's XMP, so the scrubber rebuilds that XMP with only the gain-map fields and drops the rest of it. A directory listing anything but the main image and the gain map, such as a motion photo's video, is left out too (a file laid out again gets the writer's own, listing just those two); decoders then find the gain map through the MPF index, whose offsets the scrubber moves when segments before the gain map change size. A file ImageIO before iOS 27 would show as SDR, with its MPF index behind the tables (as Android writes it) or no JFIF ending in "AMPF", is then laid out as the shared writer lays one out (`UltraHdr.inJoinLayout`; see "One shared container" below), with its gain map's XMP and ISO block written again from the values they hold and its pixels untouched: before, a photo from an Android phone kept as it is showed as SDR on iOS 18 to 26. A file that has anything after its gain map, more than two images in its index, or a gain map with XMP of another kind (Apple's) or an ISO block it doesn't read keeps its layout, since the shared writer's would drop those.
  - **ISO 21496-1 gain maps** sit in APP2, which was always kept.
  - **Not scrubbed:** everything after the main image passes unchanged, apart from the gain map's XMP and ISO block in a file laid out again (above). That includes the gain-map image's other segments and a motion photo's embedded video with its metadata.
  - **iPhone HDR HEIC:** an Apple gain map's own XMP is rebuilt with only `HDRGainMapVersion` and `HDRGainMapHeadroom`, and the EXIF keeps an Apple MakerNote holding only tags 33 and 48, its headroom, besides the orientation; everything else in both goes. An ISO 21496-1 gain map's metadata is in its own `tmap` item, which isn't touched. Checked by reading the scrubbed file back with ImageIO (`HeicGainmapTest`, `HeicGainmapScrubTest`).
- **Re-encoded:** at HD and Original, the image people look at keeps HDR as an **Ultra HDR JPEG**, on every platform: the final image at HD, or at Original, where viewers never step up to the file, the largest thumbnail. **Standard stays SDR WebP** (decided 2026-11-16): Standard is for small and fast, and an HDR copy is 1.5–2× the bytes (MEDIA_BENCHMARKS.md, "HDR photos"). Its gain map is scaled with it. Every smaller thumbnail and the tiny stay WebP, which has no gain map; they keep the SDR image, so they look right but not HDR-bright.
  - **One shared container (`UltraHdr`, common Kotlin):** it finds the source's gain map through its MPF index and reads its metadata from the ISO 21496-1 block or the `hdrgm` XMP; then it joins the re-encoded SDR JPEG and the re-encoded gain-map JPEG, writing both: v1 XMP for Android 14, ISO for Android 15+, iOS 18+ and browsers. Layouts follow Google's libultrahdr. The primary's EXIF, if it has one, comes right after its JFIF, since some readers (Firefox's) take the orientation only from the first APP1; then those two, then the MPF index, ahead of its other segments and the image's tables: ImageIO before iOS 27 doesn't find an index behind the tables, and shows the photo as SDR. Its JFIF ends in "AMPF", as Apple's own files' do: ImageIO on iOS 18 looks for a gain map only then. Each platform only decodes, scales and encodes two plain images. Android's own `Bitmap.gainmap` encoder isn't used: the decoder's gain map is dropped, so the JPEG has only the SDR picture.
  - **The gain map is read only when it's needed** (HD or Original, an Ultra HDR JPEG source whose primary image declares a gain map, so a camera's MPF preview isn't mistaken for one): its byte range, the file's tail, read on its own. It's tagged with the source's EXIF orientation, so a sideways photo's gain map turns upright with it.
  - **Its values are data, never colour-converted:** Android decodes it with ImageDecoder, every other platform with Skia (`openGainmapSource`), not ImageIO, which would draw a grey gain map into sRGB. An iPhone HEIC's map is ImageIO's raw auxiliary pixels, drawn untagged (`GainmapPixels`).
  - **A gain map that can't be read or rendered never costs the photo anything:** it goes as SDR, with a log line.
  - **Sources:** Ultra HDR JPEGs (Android cameras, and anything written in that format), and on iOS an iPhone's HEIC. ImageIO reads its gain map as an auxiliary image (`ImageSource.auxiliaryGainmap`): the ISO 21496-1 one when it has one, whose metadata is read from the file's `tmap` item in common code (`ImageMetadataScrubber.heifToneMap`; the simulator's ImageIO doesn't hand it over, a Mac's gives it as `HDRToneMap` XMP, the fallback), otherwise Apple's own, whose headroom is the MakerNote's tags 33 and 48 by Apple's formula (or `HDRGainMapHeadroom` beside the map). Apple's map boosts by 1 + (headroom − 1) × g and ISO's by 2^(log2(headroom) × g), so each value is re-encoded through a 256-entry table, exactly (`AppleHdrGainmap`, common code). The map is stored as the sensor saw it and gets the photo's orientation: it's turned upright in pixels and kept as pixels until the render, with no JPEG in between (`GainmapPixels`). A HEIC or AVIF with a gain map that Android's decoder could read (Android 15+) still goes as SDR: Android's own `Bitmap.gainmap` encoder, which would have kept it, was replaced by the shared path.
  - **Only a photo sent as media** (`createMediaImages(hdr = true)`): stickers, contact photos, video posters and PDF pages stay SDR.
  - **HDR never costs pixels:** a thumbnail whose HDR JPEG would go over its byte limit at full size is the SDR WebP instead, not a smaller HDR one.
  - `ImageOutput.keepsHdr` marks that image, and `HdrGainmap` is the source's gain map for the run. An app that keeps metadata gets the source's EXIF in an APP1 segment after any JFIF, and the MPF index's primary-image size grows with it (`ImageMetadataScrubber.withExif`).
- **Shown in HDR** by the full-screen viewers (chat, Vault, Moments detail) on Android 14 and later, for the page in view: when the decoded image carries a gain map, `ZoomableSubSamplingImage(showsHdr = true)` holds the window in HDR mode (`COLOR_MODE_HDR`) until the page leaves. Feed cards stay SDR. Coil's screen-sized decode and the zoom tiles both keep the gain map. It needs a screen with an HDR/SDR ratio: a Pixel 8 has one, a Pixel 5 doesn't. On iOS, Skia shows only the SDR base, so the viewer lays a `UIImageView` (`preferredImageDynamicRange = .high`) over the photo, following zoom and pan (`HdrPhotoOverlay`). ImageIO decodes it in HDR (`kCGImageSourceDecodeToHDR`) at the window's size, as the SDR base is, and it's decoded only on a screen with HDR headroom (`UIScreen.potentialEDRHeadroom` above 1) and shown only when the decode has headroom. Decodes run one at a time, and one whose page has gone never starts, as an ImageIO decode can't be cancelled; zoomed past that size it steps aside for the SDR tiles. Desktop and web show the SDR base.
- **The sender sees what was sent:** the viewers show the payload, as everyone else gets it, not the gallery original; the local file stands in only while an encrypted send has no IV yet, or while the sent copy can't be loaded (`SubSamplingImageSource.Remote.standIn`).
- **Tests:** `GainmapDeviceTest`, `HdrDisplayDeviceTest` and `UltraHdrDeviceTest` (Android 14 and later: Android's decoder reads what the shared writer joins, and the shared reader reads what Android writes), `UltraHdrPipelineTest` (Skia: desktop, web, iOS), `UltraHdrTest`, `ImagePipelineTest`, `JpegMetadataTest`, `ImageMetadataScrubberTest`, `AppleHdrGainmapTest`, `HeicGainmapScrubTest` and `MediaPageSourceTest` (every platform), `PhotoLibraryContractTest` (iOS and Android, on the [shared photo library](#the-shared-photo-library): an iPhone HEIC's Apple and ISO gain maps go out as Ultra HDR on iOS and as SDR on Android, and Android's own Ultra HDR JPEG keeps its gain map on both, upright, read by each phone's own decoder; scrubbed, every gain map a phone reads survives), `HeicGainmapTest` (iOS: a photo without a gain map has none, and ImageIO's decode keeps Display P3), and the app-hosted `HdrViewerChecks` (the iOS viewer's HDR decode), and `HdrDecodeGateTest` (every platform: the headroom gate and the one-at-a-time decode; the `HdrPhotoOverlay` logs "HDR decode" lines for a device run).

## Metadata

**The calling app decides, never the library.** Whether a final image or video keeps its location, capture time, camera data and other metadata depends on what the app is for: an owner's own library keeps everything, while sending to someone else usually strips it. This library is used by many apps, so it offers the choice and makes none of its own. Each app records its choice and the reasons with the app itself (for example Photos in #2386, chat in #1297).

Thumbnails and the tiny never carry metadata, whatever the app chooses.

The scrubber handles JPEG, PNG, WebP and HEIC. Any other image format (GIF, BMP, an AVIF branded `avif`), or a file in one of those four that the scrubber can't parse, goes out with its metadata intact, and the upload logs a warning naming the format. A file cut off inside a metadata segment has the rest of that segment dropped.

**One API, one required parameter.** The same pipeline serves chat and Photos, so the caller says what happens to the final image's metadata. The parameter is something like `metadata = Keep` or `Strip`.

- **Required, with no default.** Every caller has to choose. A default would either leak a sender's location in a new chat feature, or silently lose data in a new Photos feature.
- **It covers both kinds of final image.** A re-encoded image gets the source's metadata copied in (`Keep`) or gets none (`Strip`). A source file kept as it is is uploaded untouched (`Keep`) or goes through the scrubber (`Strip`, `ImageMetadataScrubber`). Today chat's scrub runs separately at upload (`MediaMetadataStripper`, from `PayloadBundleEncryptionService`). The parameter makes the pipeline the one place that decides, and the upload step stays as a safety net for chat.
- **Thumbnails and the tiny always strip,** whatever the parameter says.
- **Video takes the same parameter** (see [Video](#video)).

When `Keep` applies to a re-encoded image, the pipeline has to copy the metadata itself, because neither Android's nor Skia's encoders carry it over:

- copy the source's EXIF (GPS included) across, but not its XMP: on phones it describes the source file's structure (a Motion Photo's video, an Ultra HDR gain map, the orientation), which the re-encode makes false;
- set Orientation to 1, because the pixels are already upright;
- update the pixel-size tags;
- never copy the camera's embedded EXIF thumbnail.

HEIC keeps its metadata in HEIF items rather than JPEG segments. Read it from there (ImageIO properties on iOS, `ExifInterface` on Android).

## Formats

- **Thumbnails and the tiny are WebP.** It's the best size for the quality among the formats every client can decode.
- **Re-encoded final images are WebP,** except a shrunk sticker with a transparent pixel, which is PNG. A kept source stays JPEG, PNG or WebP, as it was.
- **A crop or drawing is JPEG, or PNG when the source has transparency** (any source but a JPEG with a pixel less than opaque in its crop preview, `CropPreprocessorResult.hasTransparency`): JPEG has no alpha, so a transparent profile photo or sticker would come out on black. The edit's temp file takes its extension from the bytes (`fileSuffixFromBytes`), because the send path types it by name.
- **HEIC is never uploaded as a final image on Standard or HD,** because browsers can't decode it. Original uploads the file as it is, from chat and Vault too: no JPEG conversion first. The upload's metadata strip overwrites the HEIF Exif and XMP items in place, so the image data and the `irot`/`imir` orientation stay byte-identical. On web, the full-screen viewer shows the largest thumbnail instead of a HEIC payload.

## Where each caller lands

| Caller | Rows |
|---|---|
| Photobase backup | Its photo setting (default Original) and its video setting (default HD), each Standard, HD or Original. A Live or motion photo's clip follows the photo setting |
| Chat, share sheet, view-once | Chat's photo setting and video setting (default Standard, Standard) |
| Photos' Share, to another app | Asked each time: Standard, HD or Original, default HD; location off unless switched on |
| Moments posts and comments | Moments' photo setting and video setting (default HD, HD) |
| Feed posts and comments | Feed's photo setting and video setting (default HD, HD) |
| Group avatars and other incidental images through `MessageAttachmentBuilder` | Standard |
| Stickers | Chat's photo setting for thumbnails, planned from the sticker at 512 px at most; a still sticker over 512 px gets a 512 px final image, otherwise the file stays the final image. No quality is recorded |
| PDF previews, audio, Vault, contacts, video posters | Original's rows, as thumbnails only (Vault videos are HD) |
| Saved stickers | Original's rows, as stickers: over 512 px, a 512 px final image |
| Link and location previews | Tiny only, made with `createTinyPreview` |
| Profile avatars | Their own sizes and budgets, plus the shared tiny rule |
| A card's own photo (background and banner) | Standard |
| A link's thumbnail on a card | Standard |

**Photos' Share** (decided 2026-12-05): sharing a photo or video from the Photos viewer to another app asks each time, in a sheet, for Standard, HD or Original, each with its size (Original's exact; Standard's and HD's estimated: a photo's from its pixels against the table's rows, a video's from its length at the transcode's bitrate), and whether to include the location. The default is HD without the location: the file leaves the owner's library for someone else, so the choice is made each time and the safe one comes first. Off is `Strip`, on is `Keep`. A photo at Standard or HD is rendered as an upload's final image; at Original it is the file, scrubbed when stripped. A video at Standard or HD is one MP4 from the transcode; an Original video is the file as it is, and since only a transcode strips a video, it always keeps its metadata: the sheet says so.

**Photos' two settings** (decided 2026-11-14): photos and videos each Standard, HD or Original, defaulting to Original for photos and HD for videos. At Standard or HD the uploaded bytes aren't the library's file, so Photos checks a re-encoded photo's source against its hash and refuses the upload when it changed, and dedupe keeps keying on the source's hash: changing the setting never re-uploads what is already backed up. Under `Keep`, a re-encoded photo carries the source's EXIF but not its XMP (section [Metadata](#metadata)).

## Showing the images

**One rule for every view:** bubbles, Moments, the feed, Vault cards and the Photos grid all show **the smallest image that covers the area it's drawn in**, measured in physical pixels. `selectThumbSize` and `shouldStepUpToPayload` in `HomebaseImageData.kt` make the choice for all of them.

- **Covers** means the image is stretched by no more than an allowance:
  - **10%** for bubbles, posts and viewers (`DETAIL_SHORTFALL_PERCENT`);
  - **40%** for grid tiles (`GRID_SHORTFALL_PERCENT`, set with `forGridTile()`): the Photos grid and Moments' album grid.
- **Fit or crop.** A photo fitted inside the view only has to fill one edge. A photo cropped to fill the view, such as a square tile, has to fill both.
- **The candidates** are the thumbnails, then the final image, but only one the view *knows* we made: its descriptor records its pixel size and it isn't marked Original. Chat and Moments have recorded this since November 2026. When no thumbnail covers the view, it loads that final image instead, if it adds pixels, is under 12 MB and every client can decode it.
- **Everything else stops at its largest thumbnail:** Original sends, Photos, Vault, stickers, photos posted from the web app, and older messages. Their payload may be the sender's untouched file, of any size.
- **Grid tiles stop at thumbnails** too, whatever they show.
- **Full screen loads the full payload,** whatever the setting.
- **The tiny always comes first.** Every upload must embed a tiny (the planner always makes one, GIFs and SVGs included), and every view must draw it on its very first frame, before anything is downloaded. A photo never shows as an empty box. Only a file with no tiny, such as one uploaded by another client, shows a placeholder. The one exception is a view that knows a photo is there before it holds the photo's header: the Photos grid lays out the whole library from the day counts, so a tile whose day isn't read yet is a grey box until the header, and with it the tiny, arrives. Every other view draws a row or tile only once it holds the file's header, so the tiny rule holds there with no grey boxes.
- **Each image replaces the one before only once it has loaded,** so a view never drops back to the tiny or to blank. After the tiny: any copy of the photo already in memory, of any size, such as the tile just tapped; then the chosen thumbnail; then, only if it's needed, the final image, about 600 ms after scrolling stops. The step-up is remembered, so scrolling back doesn't download again. A failure is remembered for two minutes, so a dropped connection doesn't keep a photo soft for good, and the thumbnail stays on screen without an error.
- **Pagers** keep neighbouring pages composed off screen, so only the settled page steps up.
- **The album grid loads what you stop on first.** While the grid moves, a tile that isn't already in memory shows only its tiny and starts no download (`HomebaseImage`'s `deferLoad`). About 150 ms after it stops, the tiles in view start. Nothing is fetched for tiles off screen: the headers of a margin around the screen are read, so their tinies are painted, but their thumbnails wait until they're scrolled to.
- **On the Photos drive, a thumbnail download nobody waits for is cancelled.** `DriveFileProviderCached` shares one download per thumbnail between everyone asking for it. Photos' `DedicatedThumbCache` sets `cancelWhenUnwatched`, so the download stops when the last of them leaves, and a tile scrolled off the screen stops queueing ahead of the ones on it. Every other drive keeps the download going, so a contact row's avatar still lands in the cache after it scrolls away.
- **The tiny** is decoded off the main thread and kept in memory, so the placeholder is there on the first frame.
- **Shrunk to the view with the same resampler as uploads.** Every view decodes its image at the size it's drawn. Android's decoder and the browser (Coil's web decode resizes on a worker with `resizeQuality: 'high'`) do that themselves. On desktop and iOS, Coil's own Skia decoder sampled nearest-neighbour, so an image shown smaller than it is came out jagged, with shimmer on fine lines. There, `DisplayImageDecoder` (homebase-common, `skiaMain`) decodes every still JPEG, PNG, WebP, GIF, BMP and HEIC as the uploads do and shrinks it with `scaleDown`, the halve-then-Lanczos of [How to resize well](#how-to-resize-well), through homebase-api's `decodeForDisplay`. iOS's ImageIO decoder still takes JPEG and HEIC first, because it decodes straight to the view's size; that leaves WebP and PNG, which means every thumbnail. The web keeps the browser's resize: the Kotlin Lanczos would run on its UI thread, and skiko copies pixels into and out of it one byte per call there. Two shrinks still sample nearest-neighbour: the web's decoder for EXIF quarter-turn JPEGs, and the zoom view's tiles between fit and full size (zoomimage's region decoder). Measured on desktop (2026-11-25): about 300 ms for a 4032 px photo going full screen, against 100–175 ms with Skia's mipmaps or Mitchell, all including the decode, and 2–30 ms for thumbnails and avatars. By eye, Mitchell stayed as jagged as nearest-neighbour; mipmaps removed it but were softer than Lanczos, and fail the stripe test (see [Scaling](#scaling-halve-then-a-proper-resampler)). **A large decode waits its turn:** where any Lanczos step would read more than 24 MP (the last one, or a halving with an odd edge), decodes run one at a time, because on desktop the Kotlin Lanczos copies its input to the heap. iOS shares the code but resamples in place, and its large photos (JPEG, HEIC) go through ImageIO, so only a PNG or WebP over 24 MP takes the lock there. An 8000×6000 photo shown at 4096 px took +344 MB of heap and 4.5 s; at 1920 px, +71 MB and 1.1 s. On an iOS simulator (2026-12-02), `DisplayDecodeChecks` pins a 48 MP PNG shown at 480 px to under half a full bitmap (measured +16 MB, against +5 MB for JPEG and HEIC), and a PNG with alpha to stay transparent and not darken at 50% alpha (premultiplied against straight alpha). On an iPhone 15 (iOS 27.2.1, 2026-12-02) the same checks measure +19 MB for the PNG, against +7 MB for JPEG and +6 MB for HEIC (a full-size 48 MP JPEG decode peaks at +567 MB), and the alpha check reads clear as #0 and 50% white as #80ffffff; the simulator figure above is the earlier one.

**Why these choices.** Change one only with this reasoning in hand:

- **Measured, not a fixed size per screen.** Screens differ about 3× in pixel density, and the same bubble is 400 px wide on one phone and 1,200 on a tablet. A fixed request is too big on one and too soft on the other.
- **10% for bubbles and viewers.** A 10% stretch isn't visible at normal viewing distance, while text in a screenshot starts to soften beyond about 15%. It's also the planner's own band: a row within 10% of the source is made at the source size.
- **40% for grid tiles.** A tile is glanced at among hundreds, and the grid's cost multiplies by the whole library. Phone tiles are 270 px (Pixel 8) to 330 px (iPhone Pro Max), just past Small's 240 px short edge. At 10%, every phone grid would load Medium, about 3× the data per tile. At 40%, phones stay on Small, as Immich does with its fixed 250 px grid thumbnail, and larger tiles still move up a thumbnail: a 600 px tablet tile gets Medium, and a 1,000 px desktop tile Large, or the 2048 thumbnail for a tall photo. Tiles never load the final image, because the grid's cost multiplies by the library. Google Photos instead makes each tile's exact size on its server, which an end-to-end encrypted server can't.
- **Crop needs both edges.** A cropped tile spreads the photo's short edge across the whole tile, so comparing long edges would pick a thumbnail too small for it.
- **Never the untouched file in a view.** An original can be 5–12 MB, HEIC or RAW, and 4,000+ px. Pulling it to draw a 1,000 px bubble wastes most of it. Full screen is where its pixels are seen. A view can't tell an original from a final image unless the descriptor says so, which is why it steps up only to one whose size was recorded.
- **Straight to the chosen size, not up every step.** Walking up through every thumbnail downloads more and gives no earlier sharp frame. The one step in between is the thumbnail while the final image waits for scrolling to stop, so a fling never downloads final images.

### Opening something with an image

**Anything with an image opens smoothly, or you ask first.** Tapping a photo, a moment, an avatar or anything else that shows a picture opens it the way a photo in a chat opens:

- **One transition.** Never two screen changes in a row, such as a list sliding in and the item sliding over it.
- **From what was tapped.** When the user tapped an image, the new screen grows out of it as a shared element: `ViewerHost` (homebase-common) for a viewer that replaces the screen, `SharedTransitionHost` and `Modifier.navSharedElement` (homebase-core, `NavTransitionLocals.kt`) across navigation routes.
- **With the image already on hand.** The first frame shows the copy already in memory or the tiny, as above, never a blank, a spinner or a half-loaded screen.

If it isn't clear how to make a case smooth, stop and ask the owner before writing it. Never ship a jumpy version to fix later.

## Wire format and older clients

- `MediaQuality` has three values, and the codes are what's stored and sent:

  | Value | Code |
  |---|---|
  | `STANDARD` | none recorded |
  | `HD` | `"hd"` |
  | `ORIGINAL` | `"high"` |

  Original keeps `"high"` because every existing `"high"` already means "the exact file". Saved "High" settings become Original.
- **Older clients** read `"hd"` as null, through `coerceInputValues`, and show no badge. A test proves it, because a failure there would lose the whole descriptor.
- **New descriptor fields** in `ImageFile` (descriptor content), such as the final image's pixel size, are safe: older clients have `ignoreUnknownKeys`.
- **Two descriptor formats are read.** Clients read both the legacy `ImageFile` JSON above and the [UPLOADS.md](UPLOADS.md) format (`DescriptorContentV1`), sealed or not. In that format, quality is `"q"`: `"sd"`, `"hd"` or `"org"`; the size is `"w"` and `"h"`; and `"o": 1` marks the sender's untouched file. Photos writes this format; every other sender still writes the legacy form until the switch (#2521), and that form never sets `original`, so a view infers an untouched file from `"high"` alone (`HomebaseImageData`).
- **Badges:** Original shows "Original", HD shows "HD", and Standard or missing values show nothing.
- **Existing messages are never regenerated.** Any thumbnail size is readable by every client, so new sizes don't need a migration.

## Video

| Setting | Video |
|---|---|
| Standard | 720p transcode, or the video as it is when it already meets Standard (below) |
| HD | 1080p transcode, or the video as it is when it already meets HD (below) |
| Original | 1080p transcode, as HD, in every app but Photos. In Photos, the file untouched plus a 1080p copy that the apps play |

**Original video is only for Photos** (decided by the team, 2026-11-14). An untouched video may not play on every client (an iPhone's HEVC, often 10-bit HDR) and has to download whole before it plays, so a sent video is always a transcode, unless it already is what the transcode would make (below). A backup that isn't the original isn't a backup, so Photos at Original keeps the user's file and adds a copy to play; download, save and restore get the original (UPLOADS.md section 3.6). Vault videos are HD, with no setting.

**A video that already meets the setting is sent as it is, not re-encoded** (decided 2026-11-20). Re-encoding it would only cost time and quality: the 83 s 720p stand-in took 7 s on an iPhone 15 to come out the same size. It applies when the app strips metadata and the source is all of these:
- H.264, 8-bit 4:2:0, SDR. HDR is read from the video itself, in common code, so every platform decides alike (decided 2026-12-02): the SPS's colour description and the MP4's `colr` box. Either one naming PQ, HLG or BT.2020 primaries makes it HDR, and so does HDR mastering metadata (an `mdcv` or `clli` box) or colour information too short to read; a video with no tag at all is SDR, as every player shows it. Platform probes differed: Android's counted an untagged clip as HDR and transcoded it, and desktop's sent the same clip as it is;
- AAC-LC with at most two channels, or no audio;
- upright, with no rotation flag, and not trimmed, by the app or by an edit list in the file;
- its short edge at or below the setting's (720 or 1080), and its video bitrate at or below the setting's own (2.5 or 5 Mbps), whatever its frame size. A video already that small is only re-encoded for its format (decided 2026-12-02): judged by its frame instead, a 10-minute 320×180 clip at 0.70 Mbps took a Pixel 5 65 s to shrink, and desktop made it 166 MB from 64.7.

Its samples are then copied into a new MP4 with only the video and audio tracks (`Mp4Remux`, common code, every platform), without the H.264 SEI messages some cameras put GPS in, so it carries no location, capture time or other metadata; it goes on to HLS or a single MP4 by size, like a transcode. Anything else, or a remux that fails, is transcoded as before. Apps that keep metadata (Photos, Vault) always transcode, since the remux keeps none. A Live or motion photo's clip keeps no metadata of its own, so it can be remuxed ([Live and motion photos](#live-and-motion-photos)). HEVC, HDR and 10-bit never qualify, so what everyone plays stays H.264 SDR.

**A video's thumbnails come from one poster frame** (`VideoDecoder.extractPosterFrame(fullSize = true)`), at the video's own size but at most twice Original's largest row: 4096 px on the long edge, or more on a frame so wide that the row's 1080 px short edge needs it (`VideoThumbnailQuality.fullPosterLongEdge`), so Lanczos still makes the last 2× ("Decode once"). An 8K frame is otherwise about 130 MB again when the thumbnails decode it. AVFoundation shrinks it as it decodes (its maximum size); ffmpeg uses its Lanczos `scale`; Android's retriever can only give the full frame (`getScaledFrameAtTime` makes the full-size bitmap too, then scales bilinearly), so the shared native Lanczos shrinks it, and recycles its ARGB_8888 copy; the browser's canvas draws it with `imageSmoothingQuality = 'high'`, sized from the same two constants. A preview (`fullSize = false`) gets the same cap on Android and web, so no platform returns an 8K JPEG. `MmrPosterShrinkTest` pins Android's. It's then a JPEG at 95, well above the rows' 76–80, so the thumbnails carry a much smaller first round of loss than q75's; it isn't lossless. `UploadPosterSizeTest` checks a 5K video's poster on iOS and web, `FFmpegPipelineCoverageJvmTest` (homebase-chat, which has ffmpeg) on the JVM, and `Media3VideoCompressorTest` on an Android phone.

**Metadata is the caller's choice, as for images.** The video path takes the same keep-or-strip policy. With `Keep` (Photos, Vault), a re-encode copies the source's location, capture time and, except on iOS, its other metadata, and Photos' untouched original keeps all of it. With `Strip` (everyone else), a re-encode drops them. The library never decides; each app does.

A transcode of 5 MB or more is sent as HLS (never a Live or motion photo's clip, which is always one MP4), whose MPEG-TS segments have no place for an mp4's location or capture time. So Photos also reads the location from the source's `moov` box, skipping the media (`MediaMetadataReader.video`, common code: Apple's ISO 6709 key, the `©xyz` atom Android writes and the 3GPP `loci` box AVAssetWriter writes) and keeps it in the file's own content, `PhotoContent`, as for a photo's GPS, with the capture's UTC offset and the camera where Apple's keys or Android's give them; the capture time is the file's `userDate`. Vault has no such place yet, so its HLS videos lose their location.

**A video plays from the payload cache after its first play.** A video played as one MP4 (our own transcodes under 5 MB, or an original without a copy) is streamed by the player to a temp file (`resolveVideoContent`) and, as it streams, also written encrypted into the payload cache (`streamPayloadDecrypted(cache = true)`), the same entry chat's preloader writes and every later play reads. The entry is kept only when the server stated the size, all of it arrived, it is at most `RENDER_LIMIT_BYTES` (50 MB), and it isn't a view-once file. HLS caches its segments in the chunk cache. Chat and Moments bubbles preload a video before it is tapped (`VideoPreloadEffect`), and the Photos viewer the videos beside the one in view (the open one caches itself as it plays). A preload holds the MP4 in memory while it downloads, so it takes only one under 5 MB (`HLS_MIN_BYTES`); a bigger one, an untouched original or another client's, waits for its first play.

### Android: Media3, and why AAC audio is copied

Numbers per device: MEDIA_BENCHMARKS.md.

Android compresses with Media3 Transformer (`Media3VideoCompressor`): hardware decode, GL scaling, HDR tone-mapped to SDR, and the hardware H.264 encoder. iOS does the same with AVFoundation (next section); desktop and web use ffmpeg. Neither phone has ffmpeg, so a failure fails the send. `VideoCompressionService` is the one entry point, and `platformVideoCompressor()` picks the backend. Both take the sizes and bitrates from `VideoQualityTargets.kt`. Media3 differs from ffmpeg in a few ways:

- **Bitrate.** Every encoder, libx264 included, is asked for the same bitrate (`encoderVideoBitrate`): less when the source is smaller than the target, in proportion to its area, and never more than the source's own. The source's bitrate is its video track's sample bytes over its duration, read from the moov in common code (`sourceBitrateBps`; the highest of its video tracks, and a fragmented MP4, whose moov lists no samples, gives its file size over its duration, unless that duration is unknown) and handed to every compressor, so every platform measures it alike (decided 2026-12-02); on the web a picked file is read the same way, a slice at a time. A trimmed send isn't capped by it: the whole video's average says nothing about the part kept. A source with no moov (WebM, MKV) isn't capped either: it gets the size-scaled target. A fragmented MP4 is never sent as it is: the moov doesn't list the samples in its fragments. The sent file's `hdr` flag comes from its own moov's colour tags. libx264 doesn't spend less on simple content by itself: asked for Standard's 2.5 Mbps, it made that 320×180 cartoon 2.2 Mbps. A setting a person can pick never asks for less than a lower one (HD against Standard) for the same source: a 720p source gets Standard's 2.5 Mbps at HD, not HD's area-scaled 2.2. Android also enforces a minimum quality: on hard content it raises the bitrate itself. A 3 s 1440p60 animation came out 20–40% over target, with libx264 about 16% under. Real camera footage lands on target with both.
- **Portrait.** Media3 writes portrait frames rather than a rotation flag, because MPEG-TS has no rotation.
- **HLS.** Our own segmenter (`HlsSegmenter`, common code) cuts the compressed MP4 into the same encrypted HLS as ffmpeg's `single_file` output: one `index.ts` of byte ranges about 6 s long, each encrypted on its own under the payload IV. It reads the file once and takes the payload hash (BLAKE3, odin-core `docs/payload-hashes.md`) in the same pass. A video under 5 MB gets its hash from its single encryption pass. A rotated input, or anything that isn't H.264 and AAC, is left to ffmpeg.
- **Location.** A kept location loses its altitude: Media3's `Mp4LocationData` holds latitude and longitude only.
- **Tracks.** The header probe reads the file with Media3's own extractors (`MediaExtractorCompat`), the ones Transformer reads it with, and the export declares just the tracks found: Transformer drops a track left out and fills one declared but missing with silence or blank frames. Android's `MediaExtractor` lists none of an iPhone spatial capture's tracks, and gives an iPhone's AAC no profile. `anIphoneCaptureWithMetadataTracksIsScaledAndKeepsItsSound` pins it.
- **Audio.** Plain AAC-LC audio with up to two channels is copied rather than re-encoded. HE-AAC, xHE-AAC, surround and every other codec are re-encoded to AAC-LC at the quality's bitrate. Why:

Android's AAC codecs are software and much slower than the hardware video path, so re-encoding the audio set the pace of every export. A copied track keeps the source's bitrate, about 2% of a file. **MEDIA_BENCHMARKS.md** has the measurements per device, this decision and when to reopen it, and how to re-measure.

### iOS: AVFoundation, with the bitrate set

iOS compresses with AVFoundation (`IosVideoCompressor`): an `AVAssetReader` whose video composition turns the frames upright, scales them and maps HDR to SDR (BT.709), and an `AVAssetWriter` with the hardware H.264 encoder at the bitrate Media3 asks for (`encoderVideoBitrate`, shared). It follows Android's rules:

- **Not an export session.** `AVAssetExportSession` has no bitrate setting: its presets encode 720p at about 8 Mbps, about 3× Standard's 2.5 Mbps (MEDIA_BENCHMARKS.md), so iPhone videos would be 3× Android's and cross the 5 MB HLS line sooner.
- **Portrait.** Upright frames, no rotation flag. A rotation written by ffmpeg has no translation, so the frame is moved back onto the canvas; without that the picture is blank.
- **Audio.** Plain AAC-LC with up to two channels is copied, as on Android; anything else (an iPhone's spatial-audio track isn't the first audio track, so it isn't read) is re-encoded to AAC-LC at the quality's bitrate.
- **Location and capture time.** AVFoundation can't read a location ffmpeg or Android wrote, so a kept location is read by `MediaMetadataReader`; AVAssetWriter writes it, with the capture time, as 3GPP's `loci` and `date` boxes, which the shared reader also reads.
- **HLS.** Our segmenter, as on Android.
- **Posters and trim strips** (`AvFoundationVideoDecoder`) come from `AVAssetImageGenerator` through the same upright BT.709 composition, so they are SDR too. Without it the generator can't decode PQ HDR10 (`-11821`/`-12911` on the simulator), where the composition tone-maps it. The composition draws black where the track has no picture (an empty edit before a late start, audio that outlasts the video), so the times asked for stay inside the track's pictures. Tests: `IosVideoCompressorTest`'s poster and strip tests, `hdr10_720p_short.mp4` and `late_video_long_audio.mp4` included.
- **Formats it can't open** (MKV, WebM) are sent as files, not videos (UPLOADS.md 3.1).

## Live and motion photos

A Live Photo (iPhone) and a motion photo (Android) are a still plus a clip of a few seconds. Decided 2026-11-22; the stored format is UPLOADS.md section 3.7.

- **The motion is kept in every setting, with no setting of its own.** Standard and HD mean "smaller", not "turn my Live Photo into a still", and iOS already kept the clip at both. Someone who wants stills turns motion off in the camera. A toggle comes only if storage becomes a complaint.
- **The clip follows the photo setting,** not the video setting: it's part of the photo.
- **Only the largest image moves.** The clip stands in for the largest thumbnail; the final image and every thumbnail stay stills.
- **The clip is sized like any video:** 720p at Standard, 1080p at HD and Original, by the short edge and never upscaled (`VideoQualityTargets`; see [Video](#video)). One rule for every video, so the clip needs no sizing of its own.
- **The clip everyone plays is SDR H.264, in every setting.** The phone's own compressor makes it (`Media3VideoCompressor`, `IosVideoCompressor`) at the photo setting's video quality (HD's at Original), tone-mapping HDR as for any video ([HDR](#hdr)).
- **The clip keeps no metadata of its own,** transcoded or remuxed: the still carries the location and time. So a clip that already meets the setting ([Video](#video)) is remuxed, not transcoded, though Photos keeps metadata. The untouched paired video an iPhone keeps at Original is the user's file and keeps everything.
- **The clip is always one MP4, never HLS.** It's part of a photo, a few seconds long, not a video to stream.
- **A clip transcode is guarded like a video's:** one at a time with videos, and counted, so a clip that stopped the app twice isn't tried again and the photo goes without a clip to play, as when it can't be transcoded (UPLOADS.md section 3.7); a later resend tries it again. A photo whose clip would wait for a video being prepared gives way and comes back after it, with no attempt counted. At Original the untouched clip is kept as well, for restore: an iPhone's paired video as its own payload, and an Android clip inside the untouched file, so nothing is stored twice.
- **The clip has no thumbnails or tiny of its own.** The still's stand for it.
- **The still keeps its HDR,** as any photo does: the final image at HD, the largest thumbnail at Original. So an SDR clip can end on an HDR still, and the viewer cross-fades from the clip's last frame to the still.
- **Android's clip is cut from the file.** A motion photo is a JPEG with an MP4 appended. Its XMP says so (`Camera:MotionPhoto="1"`), and a `Container:Directory` item with `Item:Semantic="MotionPhoto"` gives the clip's length, counted from the end of the file; older Pixels write `MicroVideo="1"` and `MicroVideoOffset` instead. The clip is read from that byte range and transcoded. The still at Standard and HD is re-encoded without the XMP ([Metadata](#metadata)), so it no longer claims a clip.
- **The viewer plays the clip once each time the photo opens,** as Apple's Photos does: muted, with no controls, then cross-fades back to the still. Grid tiles stay still, with no badge. The shared full-screen viewer plays the clip its caller hands it with the photo: the clip sits under the photo, in the rect the photo is displayed in, and the photo fades out over it from the clip's first frame (on iPhone, from when the player is ready, a moment earlier). The photo stays on top, so a touch zooms, swipes or toggles the chrome as on any photo, and starts the fade back to the still.
- **The clip is preloaded into the payload cache,** through the same preloader as chat's videos, when its photo is the one in view, and plays from there: an opening downloads it once, and coming back to a photo plays it from disk. Like chat's, the preloader takes an MP4 under 5 MB (`HLS_MIN_BYTES`, the size our own transcodes stay under), since it holds it in memory while it downloads. A bigger clip, such as an untouched one with no copy, is cached by its first play instead, as it streams.
- **On the web the page draws the clip itself,** so it plays as on the phones. A `<video>` that is never put in the page decodes it. Each frame is cropped and scaled to the photo's rect, no larger than the clip, on a 2D canvas, copied straight into a Skia bitmap's pixels and painted under the photo; the fade, the touches and the menus over it work as for any image. Reading the canvas allocates the frame's pixels each time (1080×810 is 3.5 MB); WebGL2's `readPixels` and `VideoFrame.copyTo` avoid that but measured slower (2026-12-07, Chrome 158 and Firefox 161 on an M3 Pro: the 2D canvas took 2–3 ms a frame in Chrome and 5–8 ms in Firefox, with no late page frames; WebGL2 3–5 ms and 12–13 ms, with 50 ms hitches in Firefox; `copyTo` 7 ms in Chrome). The frames are 8-bit sRGB, so the browser tone-maps an HDR clip, such as an untouched one with no copy. A clip the browser can't decode, or won't start without a tap, hands back to the still at once.
- **On desktop** the viewer shows the still for now: its player always shows its play bar (#2605).

## How others do it

| App | Standard | High | Original |
|---|---|---|---|
| WhatsApp | about 1600 px | HD: 4096 px, still compressed | Send as a document |
| Signal | 1600 px | High: 4096 px | Send as a file |
| Telegram | 2560 px in current clients | – | Send as a file |
| Google Photos | Storage saver: 16 MP, compressed; video 1080p | – | Original quality |
| Immich | Grid thumbnail: 250 px **short edge**, WebP q80 | Preview: 1440 px **short edge**, JPEG q80 | Original |
| **chat-kmp** | **2048 px, WebP q60** | **4096 px, WebP q80** | **Untouched** |

None of them caps the final photo by bytes; they all use pixels and quality. Our Standard is larger than the messengers' 1600 px, on purpose, for readable screenshots. Immich's short-edge sizing is what gave us the minimum short edge. Its 250 px short edge is about the same as our 320 px long edge on a 4:3 photo (333×250 against 320×240), so it didn't change our grid size.

## Testing

What must stay proven, and where.

### Planner: sizes and qualities, pure math, JVM

- Every [worked example](#worked-examples) is an exact test, in all three settings, including the band edges: 1200 against 1201, 2275 against 2276, and 4551 against 4552 on HD.
- Small sources never upscale: 600×450, 200×150, 20×15 and 1×1, in every setting.
- A random-size property test, over 5,000 sizes for each setting, checks the [properties](#working-out-the-sizes) above. It also checks that no two thumbnails are within 90% of each other, and that the final image's quality is at least that of any thumbnail within 90% of it.
- Portrait and landscape give the same sizes, transposed.
- The random-size test also checks the [1.5 rule](#skipping-a-thumbnail-too-close-to-the-next-image) in every setting.
- `ThumbnailLadderTest` pins the [appendix](#appendix-the-15-rule-on-real-cameras): real camera sizes at Standard, HD and Original, with the thumbnails each keeps, and that a file kept as the payload keeps its largest thumbnail.
- `HomebaseImageTinyFirstTest` pins that a view draws the tiny on its first frame while the thumbnail loads, and shows the placeholder only without a tiny. `CreateThumbnailsTest` pins that every upload, of every format, gets a tiny.
- `ThumbSizeSelectionTest` pins [how a view picks its image](#showing-the-images): the 10% and 40% allowances, fit against crop, phone and larger grid tiles, that only a recorded final image is pulled, that grid tiles never pull it, and when a view steps up.

### Pipeline contract: real decoders, scalers and encoders on every platform

The pipeline contract tests are in `homebase-api/src/imageContractTest/kotlin/`. That folder is compiled into the JVM, iOS simulator and web tests, which CI runs, and into Android device tests, which CI doesn't run. **Run them on a real iPhone and Android phone before calling phone work done.**

`homebase-api/src/imageFileContractTest/kotlin/` holds `ImageFileSourceContractTest`: rendering from a file path gives the same output and metadata as rendering from its bytes. It runs in the JVM, iOS simulator and Android device tests; web has no file path to test. Android checks the same through a content URI in `ImageFileAndroidTest`, a device test.

- **Aliasing:** 1-pixel stripes turn grey at 10×, 3.94× (8064 → 2048), 2.93× (6000 → 2048), 1.97×, 1.90×, 1.69×, 1.50× and 1.46× (standard deviation ≤ 5), and at 1.25× (≤ 30). There are two variants: one where the pipeline's scaler does the work, which forces a full-size decode first, and one where the decoder scales, which on iOS means ImageIO. 3-pixel stripes, which a block average can't cancel, turn grey (≤ 8) at 2× and 4× through each platform's decoder, as PNG and JPEG: the decoder leaves Lanczos the last 2×. On iOS, from a 48 MP source (`ImageIoStripesTest`): 1-pixel stripes ≤ 5 at 2048 and at HD's 4096, and 3-pixel stripes from 24.2 MP ≤ 8 at 2048. `ImageIoDecodeEdgeTest` pins the guard: over 100 MP, ImageIO shrinks by 2× or more, or not at all. On Android, a 28 MP PNG is ≤ 5 at 2048 and 4096, and no decode over 24 MP peaks above a plain full decode (`LargeDecodeAndroidTest`).
- **Halving is never the last step:** 3-pixel stripes, which a 2×2 average doesn't cancel, turn grey at exactly 2× and 4× and at 2.2× and 8× (≤ 8; Lanczos-3 itself leaves 5.7 at exactly 2×, and a 2×2 average as the last step 60).
- **Sharpness:** 8-pixel stripes keep their contrast (min ≤ 20, max ≥ 235). A slight blur scores about 82–173, so blurring everything can't pass.
- **No resampling at source size:** a PNG source rendered at its own size is pixel-identical to the source.
- **Rendered sizes equal planned sizes,** so no platform's decoder shifts a size by a pixel.
- **One read and one decode per image,** shown by a test or log.
- **The tiny** fits 768 bytes for transparent noise, and carries no colour profile.
- **The 1 MiB limit:** encode with no limit first, then set the limit between byte counts. An over-limit thumbnail must come out smaller at the same quality, and a band-enlarged one at its row size.
- **Images:**
  - all 8 EXIF orientations;
  - P3 colour survives;
  - transparency survives;
  - a corrupt body throws or decodes, never comes out blank;
  - a very thin image never goes below 1 px.
- **Metadata:** with `Keep`, a final image keeps GPS, capture time and camera model, with Orientation 1; with `Strip`, it has none.

### The shared photo library

`homebase-api/src/testPhotos` holds the photos every platform's tests share, one copy of each: iPhone-style HEICs with an Apple and an ISO gain map, an Ultra HDR JPEG written by Android 14's own encoder, a sideways HEIC and a 48 MP HEIC. The build turns them into Kotlin (`generateTestPhotos`), so commonTest on every target and Android's device tests read the same bytes. `LibraryPhoto` says what wrote each and what it holds; a photo added to the folder without an entry there fails `PhotoLibraryContractTest`.

`PhotoLibraryContractTest` runs every photo through each phone's own decoders, an HDR one at every setting and the others at HD: displayed size, orientation and location as the platform reads them, an upright image, the gain map kept where that phone reads it and found by its own decoder (ImageIO, `BitmapFactory`), and scrubbing. It runs on the iOS simulator in CI (on iOS 27 for every PR and on iOS 18 nightly) and in Android's device tests. When a bug shows up with a real photo from one phone, add that photo here, so both phones are tested on it.

### Running them

```bash
./gradlew :homebase-api:jvmTest --tests '*ImagePipeline*' --tests '*Resampling*' --rerun
./gradlew :homebase-api:iosSimulatorArm64Test          # macOS only; also runs in CI
./gradlew :homebase-api:wasmJsTest                     # also runs in CI
./gradlew :homebase-api:connectedAndroidDeviceTest     # booted device; CI doesn't run it, so use a real phone
```

### On a real phone

Record results in `OPTIMIZE.md`:

- **Time per photo, peak memory and battery,** for 12 MP and 48 MP HEIC and JPEG, on a real iPhone and Android phone, before and after any change.
- **Real photos compared by bytes and by eye:** faces, night shots, and 12, 24 and 48 MP.
- **A small-text screenshot,** readable on Standard on a phone and on a desktop monitor at 1× and 2×.

### Reproducing the reference numbers

The Lanczos and box rows in the scaling table come from Pillow (run it with `python3 -I`):

```python
from PIL import Image
import statistics as st

def stripes(w, h, half):
    im = Image.new('L', (w, h))
    im.putdata([0 if (x // half) % 2 == 0 else 255 for y in range(h) for x in range(w)])
    return im

for src, dst in [(4032, 2048), (1080, 640), (3000, 2048), (2560, 2048)]:
    im = stripes(src, 8, 1)
    for name, f in [('box', Image.BOX), ('lanczos', Image.LANCZOS)]:
        row = [im.resize((dst, 4), f).getpixel((x, 2)) for x in range(dst)]
        print(src, dst, name, round(st.pstdev(row), 1))
```

## Decisions we made, and the alternatives we rejected

| Question | Decision | Rejected, and why |
|---|---|---|
| Which platforms to optimise for? | iOS and Android, where the library syncs from | Equal effort everywhere: desktop and web make few images. |
| How many settings? | Three: Standard, HD, Original | Two forced a choice between small and the exact file, and the old "High" was mislabelled. |
| What size for Standard's photo? | 2048 px at q60 | 1600 at q85: screenshots were unreadable, and 2048 q60 is smaller for the same look. |
| Which edge to size by? | Long edge, plus a minimum short edge and a longest edge allowed | Long edge only gives slivers for odd shapes. Short edge only, like Immich, makes sizes unpredictable. |
| How to control bytes? | Fixed quality per row and setting; only the server's hard limits | Byte budgets: being 1% over cost half the quality. |
| Upscale small sources? | Never | It adds no detail and costs bytes, and the image ends up softer. |
| Scale by 2–10%? | No: make it at the source size | Every pixel gets resampled to save very few of them. |
| Over 1 MiB? | Shrink at the same quality | Dropping to q40: visible blockiness, when a full-size photo exists anyway. |
| Different limits per setting? | No | The limits are server ceilings, and Standard never reaches them. |
| How to resample? | Halve, then a Lanczos-class filter | Plain bilinear, all Skia modes, and area averaging: all measured to alias. |
| How to shrink an image for the screen? | The same halve-then-Lanczos as uploads, where the platform doesn't resample well itself | Coil's default: nearest-neighbour, jagged. Skia's Mitchell: as jagged by eye. Skia's linear with mipmaps: smooth by eye at about half the cost, but softer, and it fails the stripe test below 6×. Mipmaps in lists and Lanczos full screen: worst where shrinks are small and Lanczos is cheapest, and two paths to keep. Mipmaps above a size limit: the large photos it would catch are shrunk less than 4×, where mipmaps alias; one large decode at a time bounds the memory instead. |
| Native code on phones? | Wherever it's measurably better, preferring platform APIs and proven libraries | Skia everywhere: no good resampler. Our own C code: libraries already exist. |
| Decode per size, or once? | Once, then chain from largest to smallest | Decoding per size meant 11 HEIC conversions per photo in the old code. |
| Keep metadata? | The calling app decides, through a required parameter | Stripping everywhere loses an owner's own library data. Keeping it everywhere leaks a sender's location. Only the app knows which case it is. |
| Colour profile on sRGB images? | None | 456 bytes per image for no visible gain, and over half the tiny's budget. |
| Byte cap on the final photo? | None, like every other app | It would cost detailed photos their quality. |
| Live and motion photos at Standard and HD? | Keep the motion, as a clip sized like any video (720p, 1080p) | Dropping it: people expect their photo to move, and iOS already kept it. A toggle: the camera already has the switch. Sizing the clip by the image rows: a second sizing rule for video, for almost no difference. |
| Which clip plays at Original? | An SDR H.264 copy; the untouched clip is kept for restore | Playing the untouched clip: 10-bit HDR HEVC fails on many Android phones and some browsers, the reason every played video is SDR. |

## To do, and what isn't settled

### Not built yet

- **Every upload records its final image's size and whether it's the user's original** (#911). Every app builds through the shared builder and records it. Photos writes the UPLOADS.md format; everything else still writes the legacy form until `DescriptorContentV1.WRITE` flips (#2521).
- **Zooming outside full screen loads the full image when the zoom starts.** Moments' inline carousel and detail view use the zoom view, which loads the full payload as soon as the photo shows, even an untouched original. It should show the image chosen by the rule above, and load the full image once the user starts zooming, replacing it seamlessly when ready. A separate change, because the zoom view is shared with every full-screen viewer.

| What | Issue |
|---|---|
| Phone measurements of the native resamplers against the shared Kotlin Lanczos, recorded in `OPTIMIZE.md` (Android's are done) | #2383 |
| Display shrinks that still alias: iOS JPEG and HEIC (ImageIO straight to the view's size, against rule 2), the zoom view's tiles, and the web's quarter-turn JPEGs | – |
| iOS: peak memory of a 48 MP decode on a real iPhone, and whether ImageIO's own decoded copy can be skipped | #2273 |
| Make the keep-or-strip metadata parameter required (`UploadOptions.metadata` defaults to strip; Photos and Vault pass keep) | – |
| iOS: peak memory of 48 MP photos on a 4 GB iPhone with the 100 MP guard (none available; see the guard note under rule 2) | – |
| Time, memory and battery measured on a real iPhone and Android phone | #2383, #2384 |
| RAW: thumbnails from the embedded preview when it's large enough, rendering otherwise | – |
| RAW: verify on real phones which formats decode (ProRAW and DNG on iOS; DNG on Android) | – |

### Not settled

- **Whether vImage beats `stb_image_resize2` on iOS.** vImage ships now because it's a system library; swap only if the phone measurements say so.
- **Final qualities.** q60 and q70 are pending the real-photo test, especially on faces.
- **Judgement calls to check on real photos:** the 10% band, the q60 floor and the shrink estimate follow common practice. Adjust them if real photos say otherwise.
- **RAW+JPEG pairs on iOS.** Back up the RAW too, as part of the same photo? Today it's skipped. Android backs up both as separate photos; should they be linked?
- **GIFs in Photos' grid.** Give GIFs still thumbnails from the first frame, so the grid doesn't download whole GIFs, while bubbles keep playing the file? Older clients would ignore the thumbnails and still play the file, so it's safe.
- **Animated WebP in bubbles.** It shows still today. Animating it needs a descriptor flag, because its type is the same `image/webp` as a still image.
- **A source no bigger than the smallest thumbnail** (a 320×240 photo, a small sticker or screenshot). Every row clamps to the source, so the plan keeps one 320×240 thumbnail and, at Standard and HD, a 320×240 final image, which is usually dropped for the source because re-encoding saves less than a quarter. The payload and its thumbnail are then the same picture at the same size: one extra encode, and a few tens of KB stored and sent twice. Dropping the thumbnail needs the display rule changed with it: views never load an untouched file in place of a thumbnail, so with no thumbnail they would stop at the tiny. Options: make no thumbnail when the payload is no larger than the smallest row, and let views load such a payload directly; or keep the duplicate. `ThumbnailLadderTest` pins whichever we pick.
- **Live and motion photos:** whether the clip plays with sound; HEIC motion photos, whose XMP can lie past the header the clip is found from, so they back up as stills until one is checked on a phone; and Samsung's older motion photos, which may carry the clip in Samsung's own trailer rather than the XMP directory (check on a Samsung phone).
- **Linear-light resampling.** Not used; see [How to resize well](#how-to-resize-well). Revisit only if a real-photo test shows a visible gain.

## Appendix: the 1.5 rule on real cameras

What the planner keeps for typical camera and screen sizes. ~~Struck~~ thumbnails are skipped; the number in brackets is how many times bigger, per edge, the next kept image is. `ThumbnailLadderTest` pins this table, so read it before changing the threshold or the [table](#the-table).

**Standard** (final image at most 2048 px):

| Source | Size | Thumbnails | Final image |
|---|---|---|---|
| Pixel 8, 12.5 MP 4:3 | 3072×4080 | 241×320, 482×640 (1.69), 813×1080 (1.90) | 1542×2048 |
| Pixel 9 MP 9:16, iPhone 12 MP 16:9 | 2268×4032 | 240×427, 480×854 (2.40), ~~810×1440~~ (1.42) | 1152×2048 |
| Pixel 8 Pro, 50 MP 4:3 | 6144×8160 | 241×320, 482×640, 813×1080 | 1542×2048 |
| iPhone 12, 24 and 48 MP 4:3 | 3024×4032 to 6048×8064 | 240×320, 480×640, 810×1080 | 1536×2048 |
| Galaxy S23 12 MP, S23 Ultra 200 MP | 3000×4000, 12240×16320 | 240×320, 480×640, 810×1080 | 1536×2048 |
| Square | 3024×3024 | 320×320, 640×640, 1080×1080 | 2048×2048 |
| DSLR 24 MP 3:2 | 6000×4000 | 360×240, 720×480, 1215×810 (1.69) | 2048×1365 |
| Panorama | 9546×1619 | 640×109, 1280×217, 2160×366 (2.95) | 6368×1080 |
| Phone screenshot | 1080×2400 | 240×534, 480×1067 (2.25), ~~810×1800~~ (1.33) | 1080×2400 |
| Desktop screenshot | 2560×1440 | 427×240, 854×480 (2.40), ~~1440×810~~ (1.42) | 2048×1152 |
| Small photo | 1600×1200 | 320×240, 640×480 (2.50), ~~1080×810~~ (1.48) | 1600×1200 |

**HD** (final image at most 4096 px):

| Source | Size | Thumbnails | Final image |
|---|---|---|---|
| Every 4:3 phone above | | all four kept, steps 2.0, 1.69, 1.90, about 2.0 | 3000–3084 × 4000–4096 |
| Pixel 9 MP 9:16, iPhone 16:9 | 2268×4032 | 240×427, 480×854, ~~810×1440~~ (1.42), 1152×2048 (1.97) | 2268×4032 |
| Square | 3024×3024 | 320×320, 640×640, 1080×1080 (2.80), ~~2048×2048~~ (1.48) | 3024×3024 |
| DSLR 24 MP 3:2 | 6000×4000 | all four kept | 4096×2731 |
| Panorama | 9546×1619 | 640×109, 1280×217, 2160×366 (3.79), ~~6368×1080~~ (1.29) | 8192×1389 |
| Phone screenshot | 1080×2400 | 240×534, 480×1067 (2.25), ~~810×1800~~, ~~1080×2400~~ (1.00) | 1080×2400 |
| Desktop screenshot | 2560×1440 | 427×240, 854×480, 1440×810 (1.78), ~~2048×1152~~ (1.25) | 2560×1440 |
| Small photo | 1600×1200 | 320×240, 640×480 (2.50), ~~1080×810~~, ~~1600×1200~~ (1.00) | 1600×1200 |

**Original** (the untouched file is the payload, so the largest thumbnail always stays):

| Source | Size | Thumbnails |
|---|---|---|
| Every 4:3 phone above, square | | all four kept, steps 2.0, 1.69, 1.90 |
| Pixel 9 MP 9:16, iPhone 16:9 | 2268×4032 | 240×427, 480×854, ~~810×1440~~ (1.42), 1152×2048 |
| DSLR 24 MP 3:2 | 6000×4000 | all four kept (1.69) |
| Panorama | 9546×1619 | all four kept (2.95) |
| Phone screenshot | 1080×2400 | 240×534, 480×1067, ~~810×1800~~ (1.33), 1080×2400 |
| Desktop screenshot | 2560×1440 | 427×240, 854×480, ~~1440×810~~ (1.42), 2048×1152 |
| Small photo | 1600×1200 | 320×240, 640×480, ~~1080×810~~ (1.48), 1600×1200 |

What it shows:

- **9:16 and 16:9 photos and screenshots lose one thumbnail** in every setting.
- **Ordinary 4:3 photos from every phone keep every thumbnail.** Their steps are 2.0, 1.69 and 1.90.
- **A thumbnail the same size as the final image (1.00) is dropped,** unless it's the only one: a 200×150 photo still sends its one thumbnail. Before the rule, a small photo or a phone screenshot at HD encoded and uploaded the same pixels twice.
- **The closest calls are 1.48:** a small photo's 1080×810 at Standard and a square photo's 2048×2048 at HD. Both are dropped, which fits the cost argument, but they show where 1.5 sits.
