# The user upload format

**Status: decided (Michael, 2026-11-13) and built** by #911 (layers 1 to 7 and the before-flip list, section 7). The writing switch is still off; it flips together with the odin-js feed. Thumbnail sizes and the tiny are specified in [`THUMBNAILS.md`](THUMBNAILS.md); this document says where they go.

> **This is the agreed design, not a description to update after the fact.** Code that goes against it is either a bug or a design change. A design change is agreed first, written here, then built. If you are about to write code that contradicts this document, stop and ask (see `CLAUDE.md`, "User uploads").

## What a user upload is

**A user upload is a file the user puts into Homebase through one of our apps:** a photo or video sent in chat, a voice note, a document, a Moment or feed post with media, a saved sticker, a Photos backup, a Vault document, a Filesync file, a WebDrop file, a contact or profile photo. The user picked it, captured it, or the app exported it from their device for them.

**Not user uploads:** data the app generates itself, such as message text, reactions, read receipts, location tracks, settings, link and location previews' own data. They keep their own formats. Link and location previews do use this descriptor (section 1), because they ride along with a message's payloads.

Every user upload, in every app, is assembled by one builder into the format below. Apps only acquire the source (picker, camera, export, crop) and choose options.

## Contents

1. [The descriptor content](#1-the-descriptor-content)
2. [Encrypted descriptor content](#2-encrypted-descriptor-content)
3. [The rules](#3-the-rules)
4. [The builder](#4-the-builder)
5. [Per app](#5-per-app)
6. [Reading old descriptors](#6-reading-old-descriptors)
7. [Rollout](#7-rollout)
8. [Testing](#8-testing)
9. [Decisions](#9-decisions)
10. [Today, for reference](#10-today-for-reference)
11. [Bugs found while surveying](#11-bugs-found-while-surveying)

## Words

| Word | Meaning |
|---|---|
| **HomebaseFile** | What an upload creates on a drive: a header (`appData`) plus payloads. A chat message with three photos is one HomebaseFile. |
| **Payload** | A payload of the HomebaseFile, under a name such as `chat_web0` (the record's `key` field; the codebase calls it the "payload key", but it is a name, not a cryptographic key). Payloads have no key of their own: their data is encrypted with the HomebaseFile's AES key and the payload's own IV. In an encrypted upload a video's thumbnails and its `pls_` playlist use the video payload's IV. |
| **Payload data** | A payload's bytes: what the user picked, or the smaller copy we made of it. |
| **Descriptor content** | A payload's `descriptorContent` string: the one field of the server's `PayloadDescriptor` record that is ours. |

## 1. The descriptor content

### Where it sits

A HomebaseFile has one payload per picked item. The server keeps a fixed, plain record of each payload, its `PayloadDescriptor`. The only part of that record that is ours to define is one string, `descriptorContent`:

```text
HomebaseFile (a chat message with 3 photos)
├── header (appData: content, previewThumbnail = the file's tiny, ...)
├── payload chat_web0 → PayloadDescriptor (server's record, plain)
│     ├── key, contentType ("image/webp"), iv, bytesWritten, lastModified
│     ├── thumbnails: [ThumbnailDescriptor 240×427, ThumbnailDescriptor 480×854]   sizes, plain
│     ├── previewThumbnail: ThumbnailDescriptor 11×20, bytes inline                the tiny, plain
│     └── descriptorContent: String                                                ours: DescriptorContent, below
├── payload chat_web1 → PayloadDescriptor ...
└── payload chat_web2 → PayloadDescriptor ...
```

- **Thumbnails belong to one payload** (at most 5) and are fetched by HomebaseFile, payload name and size. Their sizes are in the plain `thumbnails` list.
- **`contentType`** is the payload data's format (`image/jpeg`, `image/webp`). **`kind`**, below, is how to show the payload: an `image/png` can be a photo, a sticker or a document.
- **Descriptor content is opened once, when the HomebaseFile arrives** (`ServerFile.asHomebaseFile`, where `appData` is decrypted), and stored readable in the encrypted local database, like the file's content. Views never decrypt it, and laying out or choosing a thumbnail doesn't read it at all: those use the plain `thumbnails` and `previewThumbnail`.

### The format

Short JSON keys, because every character counts against the server's 1,024 and is stored for every payload. The code keeps readable names through `@SerialName`; odin-js uses the same table.

```kotlin
@Serializable
data class DescriptorContent(
    @EncodeDefault @SerialName("v") val version: Int = 1,
    @SerialName("k") val kind: Kind,
    @SerialName("n") val name: String? = null,           // original file name; rules in 3.2
    @SerialName("o") val original: Int? = null,          // 1: payload data is the user's file, byte for byte; 0: a copy we made
    @SerialName("w") val pixelWidth: Int? = null,        // payload data's pixels, upright
    @SerialName("h") val pixelHeight: Int? = null,
    @SerialName("q") val quality: Quality? = null,
    @SerialName("l") val lengthSeconds: Int? = null,     // audio
    @SerialName("vd") val video: Video? = null,
    @SerialName("x") val appContent: String? = null,     // app-defined; only the app that wrote it reads it
) {
    @Serializable enum class Kind {
        @SerialName("i") IMAGE, @SerialName("v") VIDEO, @SerialName("a") AUDIO,
        @SerialName("f") FILE, @SerialName("s") STICKER, @SerialName("x") APP,
    }
    @Serializable enum class Quality { @SerialName("sd") SD, @SerialName("hd") HD, @SerialName("org") ORG }

    @Serializable
    data class Video(
        @SerialName("d") val durationMs: Long,
        @SerialName("c") val codec: String,              // "video/mp4", "video/mp2t"
        @SerialName("seg") val segmented: Int? = null,   // 1: HLS
        @SerialName("p") val playlistKey: String? = null, // HLS: the payload holding the playlist, "pls_0003"
        @SerialName("sz") val plainBytes: Long? = null,  // size before encryption; bytesWritten is after
        @SerialName("bd") val bitDepth: Int? = null,
        @SerialName("hdr") val hdr: Int? = null,         // 1: HDR
        @SerialName("br") val bitrateBps: Long? = null,
    )
}
```

| Key | Field | Used by | Values |
|---|---|---|---|
| `v` | version | all | `1`, always written |
| `k` | kind: how to show it | all | `i` image, `v` video, `a` audio, `f` file, `s` sticker, `x` app |
| `n` | original file name | all but `x` | ≤255 UTF-8 bytes, extension never cut |
| `o` | payload data is the user's file | `i`, `v`, `s` | `1` or `0` |
| `w`, `h` | payload data's pixels, upright | `i`, `v`, `s` | |
| `q` | quality it was sent with | `i`, `v` | `sd`, `hd`, `org` |
| `l` | length in seconds | `a` | |
| `vd` | video details: `d` duration ms, `c` codec, `seg`, `p` the playlist payload's name, `pc` the playable copy's name (section 3.6), `sz` size before encryption, `bd` bit depth, `hdr`, `br` bitrate | `v` | width and height are `w`/`h` above, not repeated |
| `x` | app content | `x` | app-defined string |

Encoding rules:

- **Leave out** every field that doesn't apply; never write `null`.
- **`v` is always written** (`@EncodeDefault`), so readers can tell this format from older ones.
- **An HLS playlist is always its own payload,** `pls_<4-digit index>` (content type `application/vnd.apple.mpegurl`), because it can be very long; `vd.p` names it. In an encrypted upload it is encrypted, like the video's thumbnails, with the video payload's IV, and its record carries that IV, so a player reads it with the key header it already holds for the video. Today it's inline when short and moved with all the metadata into a `pld_desc` payload when long.
- **An HLS video's payload hash** (odin-core `docs/payload-hashes.md`) covers its one segments file: `storedHash` is BLAKE3 of the file as uploaded, and `contentHash` is BLAKE3 of its decrypted content, which is its byte ranges decrypted in playlist order, as a player reads them. The segmenter takes both in the pass that writes the file.
- **A public video is plain.** In an unencrypted upload (a public feed post) a video is plain HLS (a `pls_` playlist with no `EXT-X-KEY`, segments in the clear) or a plain MP4. Its payload, thumbnails and playlist carry no IV. Its payload hash is still BLAKE3, with `storedHash` equal to `contentHash`, taken in the pass that writes the file.
- **Descriptor content always fits.** With the playlist out, nothing a user uploads comes near 1,024 characters (about 730 encrypted). App content over the limit is rejected by the builder, and each app caps its own (the link preview builder already trims to fit). Old files' `pld_desc` payloads are still read (section 6).

The dog photo's payload record, sent at Standard in a public post. The outer keys are the server's and stay as they are:

```json
{
  "key": "chat_web0",
  "contentType": "image/webp",
  "bytesWritten": 231120,
  "thumbnails": [{"pixelWidth": 240, "pixelHeight": 427}, {"pixelWidth": 480, "pixelHeight": 854}],
  "previewThumbnail": {"pixelWidth": 11, "pixelHeight": 20, "content": "UklG…"},
  "descriptorContent": "{\"v\":1,\"k\":\"i\",\"n\":\"PXL_20261107_083131163.jpg\",\"o\":0,\"w\":1152,\"h\":2048,\"q\":\"sd\"}"
}
```

About 70 characters of descriptor content, against about 120 with long keys; about 145 encrypted, against 210.

In an encrypted chat, `descriptorContent` holds the same JSON encrypted (section 2).

- **`q`** is always written for images and videos. `sd`, `hd` and `org` replace the old `standard`, `hd` and `high` in this format only; readers translate old `ImageFile` descriptors (section 6), and saved settings keep their codes.
- **`x` (app content)** is for payloads that aren't user uploads but ride on a HomebaseFile: chat's link previews (`chat_links`: URL, title, description) and location previews (`chat_loc`: coordinates, address), and Vault notes' preview text. Each app keeps its own format inside it.
- **No extension field.** The original extension is in `n`; the saved file's extension comes from `contentType`.
- **The server's keys stay long.** `key`, `contentType`, `bytesWritten`, `thumbnails`, `previewThumbnail` and the rest are odin-core's API, shared by every client.

## 2. Encrypted descriptor content

When the HomebaseFile is encrypted, `descriptorContent` holds the descriptor content encrypted with AES-GCM, using the key in the HomebaseFile's header and a random IV. The layout follows the zero-knowledge sharing code (`ShareKeys.lock`: format byte, IV, ciphertext with tag):

```text
iv     = 12 random bytes
sealed = 0x01 ‖ iv ‖ AES-128-GCM(key = KeyHeader.aesKey, iv, plaintext = UTF-8 DescriptorContent JSON)
                                       (ciphertext followed by its 16-byte tag)
descriptorContent = {"e":"<base64 of sealed>"}
```

| Item | Value | Why |
|---|---|---|
| Algorithm | AES-128-GCM, 16-byte tag | Authenticated: a changed byte fails to decrypt instead of producing altered content. CBC has no integrity check |
| Key | The key in the HomebaseFile's header (`KeyHeader.aesKey`), the one its payloads use | Whoever can read the file can read its descriptor content, and nobody else |
| IV | 12 random bytes per descriptor content | GCM's standard size; random is safe at a handful of encryptions per key |
| AAD | None | Binding descriptor content to its payload would gain little: the payload data isn't bound to its payload either, so swapping two payloads' records within a file can't be stopped this way |
| Format byte | `0x01` | Lets the scheme change later without guessing |
| Wrapper | `{"e": …}` | Unmistakable next to old descriptors: a raw-string file name can look like base64, a JSON object with only `e` can't |
| When | The HomebaseFile is encrypted (`isEncrypted`). Unencrypted HomebaseFiles (public posts) store the plain `DescriptorContent` | |
| Size | 29 bytes of overhead before base64. odin-core allows 1,024 characters, about 730 of descriptor content once sealed. Nothing a user uploads comes near it (section 1) | |
| Server | No change. odin-core stores, copies and length-checks descriptor content, and never reads it | |
| Platforms | `AesGcm` in homebase-api on every platform; WebCrypto's AES-GCM in odin-js | |

**Copying a payload re-encrypts its descriptor content.** Descriptor content is stored readable on the device, so a forward, or any copy into another HomebaseFile, starts from the readable form. The upload step encrypts every descriptor content of an encrypted HomebaseFile with that file's key as it encrypts the payloads, so a copy is never sent readable. A forward's key is its source's (section 3.3).

Why the whole descriptor content: besides names, it carries location coordinates and addresses, link URLs and titles (in `x`), and Vault note previews.

## 3. The rules

### 3.1 Content type

Decided in one place, `ContentTypes.kt` in homebase-api: the extension table, the platform-then-name rule, and the bytes (through `ImageFormatDetector`'s signatures, which nothing outside homebase-api calls directly). First match wins:

1. **The bytes:** `ImageFormatDetector.detectFormat`, then the video and audio probes.
2. **The platform's MIME type,** if not blank and not `application/octet-stream`.
3. **The name's extension** (`ContentTypeUtil`).
4. `application/octet-stream`.

Filesync and WebDrop still store `application/octet-stream` payloads (they move bytes), but record the detected type in their own content.

A photo library knows more than the bytes say: a file it calls a picture or a video is that kind (`k`) even when its type is missing or unknown. A video it gives no type takes one from its container's `ftyp` brand (`videoContentTypeOfFile`), so its transcode or playable copy is made as for any video.

**A voice note is typed by its recorder's extension**, through the extension table, not the platform's guess from the same name. Android's guesses `audio/mpeg` for `.m4a`, which made receivers save AAC as `.mp3` and iOS refuse to decode it. A receiver names its decrypted copy by the bytes (`audioContentTypeFromBytes`), so notes sent before this play too. The formats: Android and iOS record AAC in MPEG-4 (`.m4a`, `audio/mp4`); desktop and web record 16-bit PCM (`.wav`, `audio/wav`). All four platforms play all of them.

**A video the sending platform can't open is a file.** Its kind is `f`, not `v`, and it is sent as it is, with its own content type (`video/x-matroska`, `video/webm`, …): no transcode, no thumbnails. Today that is MKV and WebM on iOS, which AVFoundation can't read; Android, desktop and web read them and send a transcode as usual. The platform answers from the content type alone (`VideoProber.canRead`), so a failed read never turns a good video into a file. Readers show a payload by its `k`, so a `video/*` payload of kind `f` is a file to download, not a video to play. Until the current format is written (`DescriptorContentV1.WRITE`), `k` isn't sent, so readers still show such a payload as a video. Like any file, it goes out with its metadata as it is, whatever the app's policy.

### 3.2 Name

`name = safeFileName(pickedName)`, or null when the picked name is blank. `safeFileName` (homebase-api `id.homebase.api.util`) is the one function for every file name the apps write to a disk or send. The builder, the save paths and the share paths all call it, so a name is cleaned the same way wherever it goes:

```text
basename only (after the last "/" or "")      // never a path
NFC
control characters and < > : " / \ | ? *  →  "_"
no trailing dot or space (Windows drops them); a leading dot stays, and a name of only dots becomes "file"
a Windows device name (CON, PRN, AUX, NUL, COM0-9, LPT0-9, COM¹-³, LPT¹-³, CONIN$, CONOUT$) before any extension gets a leading "_"
over 255 UTF-8 bytes: cut the part before the last dot, on a character boundary; never cut the extension
  (an "extension" over 32 characters isn't one: cut the whole name)
```

A name that collides with an existing file when saved becomes `name (1).ext`, `name (2).ext`… (`freeFileName`); a save never replaces a file unless the user is asked.

- **No name** (null) for a camera capture, a pasted image, a recorded voice note. Saving then uses a dated name (#2393).
- **Stickers** always null; they save as `StickerFile.<format>`.
- **Re-encoding keeps the name.** `IMG_1234.HEIC` sent at Standard is stored as `IMG_1234.HEIC`; saving swaps the extension for the saved bytes' type (#2393).
- **An app's own editable name is separate.** Vault's label and a Filesync rename live in the app's content; saving prefers them.
- **Filesync keeps a file's name as its computer had it** (`FilesyncNames`: NFC, `/` and NUL replaced, 255 bytes, no collisions). It syncs folders between computers, so a name has to come back exactly as it left: `Q3: plan.pdf` must not become `Q3_ plan.pdf` on the Mac it came from. The rule above is applied where Filesync writes a file to disk.

### 3.3 Original or copy

`original = true` when the payload data is the user's own file: byte for byte, or with only its metadata stripped (section 3.4), which leaves the picture itself untouched (Original, Photos, Vault, a GIF, a kept source). `false` when the builder made it (Standard or HD final image, a transcoded video). Views step up to the payload data only when `original == false` and `pixelWidth` is set (`THUMBNAILS.md`, "Showing the images").

**A forward keeps its source's key and payloads.** A forwarded chat message is a new HomebaseFile with the source's key header and each payload exactly as stored, with its own IV and hash: nothing is decrypted, re-encrypted, re-cut or transcoded. An HLS video's playlist still addresses its segments, and a large video forwards as fast as it downloads. The network layer encrypts the key header for our server, which re-encrypts it for each recipient, as for any file. Thumbnails are re-encrypted under the same key and IV, so they come out as stored. Every kind forwards this way, and so should any app carrying a file's payloads into another file (a share from Vault into chat): `storedPayloadBundle` (homebase-upload) builds the bundle, and `withStoredCopies` gives each further upload its own files. The forward carries a file as it is, under its key: an app that wants more protection for its own copy (Vault keeps a forwarded file's key through later edits) re-encrypts it before forwarding.

### 3.4 Metadata

```kotlin
enum class MetadataPolicy { KEEP, STRIP }
```

The builder decides it per app and records it on each image payload (`PayloadFile.stripMetadata`). Every transport applies it through `MediaMetadataStripper` (homebase-api), the mirror of `MediaMetadataReader`, so public uploads are stripped exactly like encrypted ones (#2395). The strip reads the image once and hands back the bytes to send, stripped or not, and those bytes are encrypted or staged as they are: the file is read once and written once, as for a file that isn't stripped.

| Payload | STRIP does | KEEP does |
|---|---|---|
| JPEG, PNG, WebP, HEIF | remove EXIF, XMP and IPTC without re-encoding (today's scrubber) | nothing |
| AVIF, TIFF and other formats the scrubber doesn't handle, or a file it can't parse | nothing: sent as it is, with a warning in the log | nothing |
| GIF | nothing (GIF has no standard location field) | nothing |
| Final image (Standard, HD) | already has none | copy the source's metadata into it |
| Video | drop the container's metadata in the transcode or remux | keep the container's metadata (on iOS, only its location and capture time); a Live or motion photo's clip keeps none of its own, as its still carries it (section 3.7) |
| Audio, files | nothing | nothing |

### 3.5 Tiny and thumbnails

| Item | Rule |
|---|---|
| Who gets them | Every `image`, `video`, `sticker` and PDF `file`. Not `audio` or other files, nor a Live or motion photo's clip, whose still's stand for it (section 3.7). Link and location previews keep their tiny-only previews |
| Sizes | `THUMBNAILS.md`, for the app's quality |
| Tiny location | Plain, in the payload's `previewThumbnail` and the header's `appData.previewThumbnail` (the smallest tiny), encrypted file or not. 20 px leaks nothing meaningful. A video's tiny is made while it is processed, so it is on the payload only |
| Thumbnails | Encrypted with the payload, as today |

### 3.6 Payload names

The server accepts only `^[a-z0-9_]{8,10}$`: 8 to 10 characters of lowercase letters, digits and `_` (odin-core `TenantPathManager.ValidPayloadKeyRegex`).

- **User uploads:** `<prefix><index>`, prefix per app (section 5). Existing prefixes keep their format, because receivers look payloads up by key.
- **HLS playlists:** `pls_<4-digit index>`, the index of the video it belongs to.
- **A video's playable copy:** `vcp_<4-digit index>`, the index of the original it belongs to (section 3.6).
- **Old overflow payloads** `pld_desc<index>` are read, never written.

### 3.6 An original video and its playable copy

Only Photos at Original keeps a video untouched (THUMBNAILS.md, "Video"); every other upload sends a transcode. An untouched video may not play everywhere and must download whole before it plays, so it travels with a copy to play:

```
video_main   the user's file, untouched     {"v":1,"k":"v","n":"IMG_0042.MOV","o":1,"vd":{"pc":"vcp_0000"}}
vcp_0000     a 1080p transcode              {"v":1,"k":"v","o":0,"w":1920,"h":1080,"vd":{"seg":1,"p":"pls_0001",...}}
pls_0001     the copy's playlist (named by the copy's place in the file, 1)
```

- **The original names its copy** in `vd.pc`. A reader plays the copy, and downloads, saves and restores the original.
- **The original is encrypted as it is** (an untouched video is never transcoded), and Photos has `UploadService` check it against the hash it took when it scanned the library, in the read that encrypts it (`MediaUploadSpec.contentHashes`). Its GPS location is read before that, from the `moov` box alone (`MediaMetadataReader`), and goes in the header.
- **When no copy can be made** (the platform can't transcode the file), the original is backed up alone, with no `vd.pc`: a backup that isn't the original isn't a backup.
- **`vcp_` and `pls_` payloads are never shown** as attachments of their own, like `pld_desc` (`PayloadDescriptor.isInternalDescriptor`).
- **The copy is made in the encryption step** from the original, encrypted with the file's key and its own IV, and has its own descriptor content like any transcoded video.
- The original isn't probed, so it has no `w`, `h` or duration; the copy has them.
- A video with no `vd.pc` is played as it is, as before.

### 3.7 Live and motion photos

A Live Photo (iPhone) or a motion photo (Android) is one HomebaseFile of data type 3 (`PhotobaseProtocol.LivePhotoDataType`) on both phones: the still as `photo_main`, the clip as `photo_live`. The clip follows the photo setting and is played as SDR H.264 in every setting; THUMBNAILS.md, "Live and motion photos", has its size and why.

```
Standard or HD, both phones
photo_main   the re-encoded still                   {"v":1,"k":"i","o":0,"w":...,"h":...,"q":"hd"}
photo_live   the clip, SDR H.264                    {"v":1,"k":"v","o":0,"w":...,"h":...,"vd":{...}}

Original, iPhone
photo_main   the still, untouched                   {"v":1,"k":"i","o":1,"q":"org"}
photo_live   the paired video, untouched            {"v":1,"k":"v","o":1,"vd":{"pc":"vcp_0001"}}
vcp_0001     the clip to play, SDR H.264            {"v":1,"k":"v","o":0,"w":...,"h":...,"vd":{...}}

Original, Android
photo_main   the file, untouched, its clip inside   {"v":1,"k":"i","o":1,"q":"org"}
photo_live   the clip to play, SDR H.264            {"v":1,"k":"v","o":0,"w":...,"h":...,"vd":{...}}
```

- **A reader plays `photo_live`'s copy when it names one (`vd.pc`), otherwise `photo_live` itself,** as for any video (section 3.6). Download, save and restore get the untouched parts: both on an iPhone, the file on Android.
- **Android's clip is cut from the file** (the byte range its XMP names) and transcoded, so at Original the untouched file is the only untouched copy and nothing is stored twice.
- **Hashes and `uniqueId` don't change.** The id comes from both parts on an iPhone and from the one file on Android. An untouched part is checked against its scan hash as it's encrypted; a transcoded clip's source is checked by a read of its own, as a re-encoded still's is (section 4).
- **When no clip can be made,** the photo goes without a clip to play: as a still, data type 1, or, an iPhone's at Original, with its paired video untouched and no `vd.pc`, as data type 3, as an Original video does (section 3.6). An Android file at Original still holds its clip. A clip the platform can't transcode is first retried like any failed backup, so only the photo's last attempt goes without it; one whose transcode stopped the app twice isn't tried again. Either way the clip costs the motion, never the photo.
- **Older backups aren't rewritten.** An Android motion photo backed up before this is data type 1 and shows as a still.

### 3.8 Source hash

A chat photo or video carries a **source hash**: an id for the picture the user picked, so two sends of the same picture can be told apart from two different pictures.

- **What:** `PhotoUniqueId.fromContentDigests(listOf(blake3(pickedBytes)))`, a UUID, the same rule Photos uses for an asset's `uniqueId`. It equals the picture's Photos ID only when chat reads the same bytes Photos backup hashed. Known not to:
  - a Live Photo: its Photos ID covers both its parts; chat sends the still;
  - an Android pick through the photo picker, or without `ACCESS_MEDIA_LOCATION`, may come back with its location removed, while backup reads the file whole.
- **When:** the builder takes it from the picked file (an iOS library photo resolved to its full-size photo resource, the edit if there is one; an iOS library video when the encryption step resolves it, below), streamed, before anything is compressed, re-encoded or stripped, so the same pick hashes the same at every quality and metadata policy. The hashes run alongside the rest of the build.
- **Which:** images and videos (`k` `i` and `v`); not stickers, audio, files or app payloads. Only an app that asks (`UploadOptions.sourceHashes`) gets them: today chat's own sends. Photos has its own hashes and doesn't ask.
- **Where:** in `PayloadBundle.sourceHashes`, payload name → hash. Chat writes it into the message's own content (`MessageAppData`, `"sh":{"chat_web0":"<uuid>"}`), left out when empty; not in descriptor content. A moment message (`dataType` 221) carries its hashes in its own descriptor's `sh` instead (ADDING_TYPED_MESSAGE_KIND.md, "Moment"). Readers that don't know it ignore it, and a message without it parses as before. A forward or an edit keeps it with the rest of the content.
- **Optional.** A hash that can't be read is left out and the send goes on, as for a message from an older app.
- **Shared from Photos.** A moment shared from Photos' selection ("Share as moment") carries each item's Photos ID (its `uniqueId` on the Photos drive) as its source hash, given on `UploadSource.sourceHash`, and the build doesn't hash the file. The bytes Photos downloads are its backup, which may be a re-encode, an HLS video or a Live Photo's still, so hashing them wouldn't give the ID; the ID is what lets my own copy pass (PHOTOS_SYNC.md section 3.6) find the photo already in my library.
- **Read ahead.** `UserUploadBuilder.sourceHashes` reads the same hashes by the same rule without building anything, for an app that decides what to send by them: chat's moment toggle points at a picture already in the chat instead of sending it again (ADDING_TYPED_MESSAGE_KIND.md, "Moment"). A hash read ahead rides on `UploadSource.sourceHash`, and the build uses it instead of reading the file again.
- **An iOS library video is hashed in the encryption step.** Hashing it in the builder would export it whole (from iCloud, maybe), and the encryption step exports it anyway to transcode it. The builder marks its payload (`PayloadFile.sourceHashWhenResolved`); `VideoPayloadProcessor` hashes the copy it resolves, by the same rule, before transcoding, and the encryption step adds it to `PayloadBundle.sourceHashes`. The header is built before that, so `UploadService.prepare` hands the hashes found to the app (`MediaUploadSpec.withSourceHashes`), which writes them into its content before the header is encrypted; the optimistic row gets the same content. A hash that would make the header too big is left out. Reading ahead (`UserUploadBuilder.sourceHashes`) builds nothing, so it has none for such a video.
- **The same resource as backup.** An iOS library photo or video is read from the resource backup reads (`PhotoLibraryResources.photo` and `.video`: the full-size edit, else the original), for the send and its hash alike.
- **Never the `uniqueId`.** People send the same picture again, and the server refuses a second file with the same `uniqueId`; each message keeps its own.

### 3.9 Server copy

**A server copy is a forward the server does** (`POST /drives/{driveId}/files/copy`, odin-core #2310). The app names a stored file and which of its payloads to copy, under which names; the server copies them and their thumbnails as stored, into a new HomebaseFile, without the bytes passing through the phone. As in a forward (section 3.3), the new file keeps the source's file key with a new IV, and each payload keeps its own IV. Where a builder upload would differ:

- **Thumbnails** are the source's sizes, not the target app's (THUMBNAILS.md): nothing is re-cut.
- **Descriptor content** is the source's unless the copy gives its own. An app that seals its own uploads' descriptor content gives the source's, sealed with the file key, so the copy reads as its own uploads do.
- **Nothing is read from the bytes:** no hash, no EXIF, no probe. A `uniqueId` an app would take from the bytes is made from what it knows of the source instead, and the header's content from the source's header.
- **Payloads a copied one names come with it,** under their own names: a video's playlist (`vd.p`) or playable copy (`vd.pc`), so it still plays.
- **The source must fit the copy:** both files encrypted, or neither; not one that expires. A source that doesn't fit is a builder upload instead.

The app sends it with its own token; when another of the user's apps holds the source's drive, its token goes as `sourceToken`, for reading the source only. Its one use today: old moments into Photos (section 5).

## 4. The builder

`UserUploadBuilder.build(sources, options, fileOps, pdfPageRenderer, payloadKey)` in `homebase-upload` (`UserUploadBuilder.kt`). An `UploadSource` is one file as the app has it (path, the platform's type, the picked name, whether the user made it a sticker, audio length and waveform, video trim, and for a photo library what the library says it is: `libraryKind`, and `untouched` for a video nothing will transcode); `UploadOptions` holds the app's quality, metadata policy and the format switch. It returns a `PayloadBundle`: payloads with descriptor content filled in, thumbnails and tinies, and, when the app asks, each photo's and video's source hash (section 3.8).

- Images and stickers go through `createMediaImages`; a PDF's first page through the same thumbnail pipeline, rendered by the app (the renderer lives in homebase-common); audio gets its waveform's thumbnails.
- Videos leave the builder with `k` and `n` only. The encryption step's `VideoPayloadProcessor` transcodes them and, whenever the descriptor content it is handed is in the current format, fills in `w`, `h`, `vd` and `o` and writes a segmented video's playlist as its `pls_` payload.
- The upload providers seal the descriptor content of every encrypted upload they send when the switch is on (section 7); the outbox and the optimistic local copy stay readable. An app that writes the current format ahead of the switch asks for the seal on its spec (`MediaUploadSpec.sealDescriptorContent`), which reaches the create request; updates follow the switch.
- Chat's `MessageAttachmentBuilder` is an adapter onto it, so chat, Moments, the feed and Vault documents already build through it.
- Vault (Original, metadata kept, its note preview as app content) and saved stickers build through it too.
- **Photos writes the current format already,** ahead of the switch: nothing but this app has ever read the Photos drive, and its older backups aren't kept readable. Photos and Live Photos build through the builder; their EXIF comes from `MediaMetadataReader`, like a video's location. `UploadService` encrypts them, as it does videos: Photos' spec asks for a payload hash on each part encrypted as it is, and names the hash each untouched part must have, so the check happens in the same read as the encryption and a part that changed since the scan isn't sent (`ContentChangedException`, from `prepare`). A re-encoded part's source is checked by a read of its own. The service then builds and queues the request, and asks the provider to seal. On iOS a photo goes to a URLSession background session instead of the Outbox (iOS gives an upload started in the background low priority): `UploadService.prepare` builds the same request, and the prepared upload is discarded once its body is written. A photo's own bytes decide its content type, the library's type only when they name none. At Original each part is the user's file (`o: 1`), a Live Photo's paired video included; at Standard or HD a photo or video is a re-encode that keeps the source's metadata. A Live or motion photo's clip is always played as a copy (section 3.7). The name and pixel size live only in the descriptor content, and the tiny is plain in `previewThumbnail` like every other app's (section 3.5); `PhotoContent`, the file's encrypted header content, keeps what has no other home and what a search will need, since search reads only headers: the location, a video's included, read from the source because an HLS stream can't hold it; the capture's UTC offset; the camera's make and model and the lens; and what the phone's library knows and the file doesn't (`LibraryFacts`, read at export: Android's folder, the library's kinds such as screenshot or panorama, the favourite mark). A field the file or the library doesn't give is left out; never a place name, which the device works out from the location. The Info sheet can change the time and place there, never in the file: a time set by hand rewrites `userDate` and records `timeSetAtMs`, and rewrites `utcOffsetSeconds` to the zone it was set in (removed when the photo had none); it then wins over the file's EXIF time, and every device counts its days again when such a photo changes. A place set by hand rewrites the GPS fields, drops the altitude and records `placeByHand`, which hides the file's own GPS details. Fields an app version doesn't know are kept on every rewrite.
- **A file for another app is not an upload.** `MediaExport` (homebase-upload) renders a photo at a quality as an upload's final image, or a video as one transcoded MP4, its metadata kept or stripped by the caller's policy, which it applies itself; it stores no thumbnails. Photos' Share is its caller (THUMBNAILS.md, "Photos' Share").
- Link and location previews take their descriptor from `appDescriptor` (layer 7). Public (unencrypted) posts and comments go through `UploadService` too: it stages their payloads unencrypted (`stageBundle`) instead of encrypting them.
- **Who deletes an upload's files.** `UploadService.upload` is `prepare` (encrypt or stage, build the request) then `queue` (seed the cache, enqueue, write the optimistic row). The files a request sends belong to the upload from the call on, payloads handed over already encrypted (`isPreEncrypted`) included: once an Outbox row takes them the Outbox deletes them after the send (all of them, even a file a successor under the same key reuses: #2535), and after the drop, a replace or a cancel, keeping any file a row still queued under the same key lists, and otherwise the service deletes them, a video's HLS folder included, on a refused enqueue, a failure or a cancelled call. `updateFile` follows the same rule. A `PreparedUpload` is queued once; `discard()` after that leaves the row's files alone. A payload handed over encrypted needs its IV and an encrypted upload; otherwise it's refused and deleted. The enqueue itself isn't cancellable, since a cancelled insert may have committed. The person's own files are never in a request: it carries encrypted or staged copies.

## 5. Per app

| App | `keyPrefix` | `quality` | `metadata` | `encrypted` | Transport |
|---|---|---|---|---|---|
| Chat | `chat_web` | its photo setting and video setting (defaults STANDARD, STANDARD) | STRIP | yes | `UploadService` |
| Moments posts / comments | `mmt_` / `mmc_` (existing 4-digit index) | its photo setting and video setting (defaults HD, HD) | STRIP (GPS opt-in kept) | per audience | `UploadService` (a public one staged, not encrypted) |
| Feed posts / comments | `pst_mdi_` / `cmmnt_md` | its photo setting and video setting (defaults HD, HD) | STRIP | per audience | `UploadService` (a public one staged, not encrypted) |
| Stickers (saved) | `sticker_` | ORIGINAL | STRIP | yes | `UploadService` |
| Photos | `photo_main`, `photo_live`, `video_main` (+ `vcp_0000` for a video, or `vcp_0001` for an iPhone Live Photo, at Original) | its photo setting (default ORIGINAL) and video setting (default HD), each STANDARD, HD or ORIGINAL | KEEP | yes | `UploadService` (keeps its hashing, dedupe and `uniqueId`); photos on iOS: its request, sent by a background session |
| Vault | `vlt_pg_` (existing 2-digit index) | ORIGINAL (photos), HD (videos) | KEEP | yes | `UploadService` |
| Filesync | `sync_data` | none (bytes unchanged) | KEEP | yes | its own direct upload |
| WebDrop | existing | none | KEEP | link key | its own outbox path |
| Contact photo | none | its own sizes | STRIP | yes | contacts image API |
| Profile and card photos | none | its own sizes | STRIP | server-side | profile attribute API |
| A card's own photo | `crd_pht0` | STANDARD | STRIP | a circle card's yes, the Public card's no | `UploadService.prepare`, sent at once by `DriveUploadProvider` |
| A link's thumbnail | `lnk_thm0` | STANDARD | STRIP | a Public link's no, any other link's yes | `UploadService.prepare`, sent at once by `DriveUploadProvider` |

Each app that sends media people pick has its own photo setting and video setting, on its page in Settings → Apps. A photo setting is STANDARD, HD or ORIGINAL; a video setting outside Photos is STANDARD or HD, because ORIGINAL there is HD's 1080p (`THUMBNAILS.md`, "The three settings"). The share sheet and view-once send with Chat's settings. Each app starts at its default; the single setting every app shared before (`media_quality`) isn't read.

**A moment copied into Photos** (PHOTOS_SYNC.md section 3.6) is a Photos upload like a dropped file: the payload as received, written to a file as a save writes it, then Photos' own path, at Original with metadata kept. A photo's `uniqueId` is from the BLAKE3 of the received bytes. A video's received bytes may be remuxed differently on each device, so its `uniqueId` is `PhotoUniqueId.fromContentDigests(listOf(blake3("homebase-moment-video-v1:<message uniqueId>/<payload key>")))`: a copy's Photos ID, not a hash of its bytes, and never a backup's. The source hash (section 3.8) goes in its `PhotoContent`, never in its `uniqueId`.

**An old moment moved into Photos** (the Moments app's own moments, on its drive) is a server copy (section 3.9) into the album "Old Moments", one Photos file per photo or video, at status 20. Its payload becomes `photo_main` or `video_main`, with whatever it names; its descriptor content is the source's, sealed. Its `uniqueId` is `PhotoUniqueId.fromContentDigests(listOf(blake3("homebase-old-moment-v1:<moment uniqueId>/<payload key>")))`, the same on every device and whichever way it went. Its date and `PhotoContent` come from the moment's `mediaInfo` for that payload, else the moment's date. A moment the server can't copy (an unencrypted one, or a server without the endpoint) goes the way a moment from chat does, with the same `uniqueId`; its date and details then come from its bytes, as a chat moment's do. One already in Photos is left alone, untagged, so album edits made on another device stay.

**A card's own photo** (a card's background and banner, #3154) is its own file on the standard profile drive, `fileType` 7711, never a profile attribute, so it can't become a profile photo, and never on the home page drive, which anyone can read. It carries its card's access rules: the Public card's photo is readable by anyone and not encrypted; a circle card's is readable by that circle only (`connected` plus the circle) and encrypted. It builds through the builder and `UploadService.prepare`, but is sent at once, not queued: the card stores the file's id (`overrides.ownPhoto`: `fileId` and `key`), which only the server's answer gives. A replaced or removed photo's file is deleted once the card no longer points at it, and an unsaved one when the edit is discarded.

**A link's thumbnail** (the image a card draws beside or across a link) is its own file on the standard profile drive, `fileType` 7712, built and sent as a card's own photo is. It carries the link attribute's access rules: a Public link's thumbnail is readable by anyone and not encrypted; any other link's has the link's ACL (`connected` plus its circles, or `owner`) and is encrypted. The link stores the file's id (`link_thumb`: `fileId` and `key`, beside `link_style` and `link_icon`). The image is one the owner picks, or the page's own image (`og:image`), fetched once, when the owner saves the link with it chosen, through the server's `/links/extract`; a viewer never fetches it. When the link's ACL changes, the thumbnail is uploaded again with the new rules before the link is saved. A replaced or removed thumbnail's file is deleted once the link is saved without it, and a deleted link's with it.

Filesync, WebDrop and the two photo APIs use the builder's rules but keep their transport:

- **Names:** WebDrop cleans the names it sends with `safeFileName`; Filesync keeps its own rule (section 3.2); the photos have none.
- **Content type:** WebDrop records the platform's type, else the extension's, in its encrypted manifest; its payloads stay `application/octet-stream`. A contact photo is an image whatever the platform says, so with no image type its bytes decide.
- **Metadata:** contact, profile and card photos strip it through `MediaMetadataStripper.imageBytes`, the same scrubber as every other app. A profile photo is re-encoded too, but it is stripped on purpose, so a change of encoder can't bring the metadata back.
- **Tiny:** profile photos carry one, as before. Filesync and WebDrop make none, and the contact image API has no field for one; all three wait for the encrypted tiny (section 7).

## 6. Reading old descriptors

`PayloadDescriptor.descriptorInfo()` decides in this order, once per payload:

| `descriptorContent` | Read as |
|---|---|
| null | nothing |
| JSON object with only `e` | sealed: opened when the HomebaseFile arrives (section 1), so readers never see this form |
| JSON object with `"v": 1` | `DescriptorContent` |
| old `VideoMetadata` with `isDescriptorContentComplete: false` | the full metadata, with the playlist, is in the payload its `key` names (`pld_desc<index>`) |
| anything else | today's rules by content type: `AudioFile`, markdown preview, `VideoMetadata`, `ImageFile`, link and location arrays, or the raw string as a file name |

Old files are never rewritten.

## 7. Rollout

**Before the switch flips:** done.

- **Sealed where every encrypted upload passes.** The upload providers seal descriptor content while building the server's manifest (new files, updates, and uploads to a peer's drive), so chat's re-send, Photos' background uploads and any other caller are covered. The rule is `DescriptorContentSeal.appliesTo`: an encrypted file, with the switch on or when the request asks (`sealDescriptorContent`, which Photos sets). The outbox keeps the readable form, and the pre-upload size check measures the sealed one.
- **The guard (section 8) allows `VideoPayloadProcessor`** to write video descriptor content (layer 7).
- **Every uploader builds through the builder** or follows its rules (sections 4 and 5).
- **`ImageFormatDetector` has real signatures** before the bytes decide a type: BMP needs its whole header, GIF its version, and an AVIF reads as `image/avif`, not HEIC.
- **A file's app content is cut to fit once sealed** (a Vault note's preview).
- **A video that isn't transcoded:** only Photos at Original keeps one, with a transcoded copy to play (section 3.6). Every other video is re-encoded (the compressor never returns its input), keeping or dropping its metadata as its app says: kept for Photos and Vault, dropped for everyone else, on all four platforms.

**Later, not part of the switch: encrypt the tiny (#2416).** Today the server can see a 20 px preview of every image, video, sticker and PDF page, on zero-knowledge drives (Photos, Vault) too. It can't go in the sealed descriptor content: a tiny is up to 768 bytes and sealing takes it past the 1,024-byte limit. It needs its own home, one for all apps, for example encrypted with the payload's key in the `previewThumbnail` field itself, which both clients and the server's size check must then agree on.
  At the same time, decide whether the header keeps its own tiny (`appData.previewThumbnail`) beside each payload's. It duplicates the first payload's tiny on every file. In chat-kmp only a group conversation's avatar reads it, as a fallback; whether odin-js reads it is unchecked. It may only be needed for a file with no payloads.

**One switch, at once** (decision D): readers and writers for every app and kind, in chat-kmp and odin-js, in the same release. An app that hasn't updated shows a new upload's descriptor as text until it does.

**The web apps (Michael):** the only web apps in real use are Community and the feed. **Community is standalone** (its own drives and its own descriptor content) and is unaffected. **The feed** (`common-app` in odin-js) reads feed posts' descriptor content, so it's updated in the same release. (odin-js also touches descriptor content in `web-drop-app`, `ui-lib`'s video player and `js-lib`'s upload helpers; they move with the feed where they serve it.)

## 8. Testing

| Test | Checks |
|---|---|
| `DescriptorContent` round trip | Every kind serialises to the short keys and parses back; absent fields aren't written; `v` always is; unknown keys ignored; old quality codes translate; an HLS video writes its playlist as `pls_` and points to it |
| Encrypted descriptor content | Encrypt then decrypt; a fresh IV each time; a flipped byte or another file's key fails to decrypt; app content over the limit is rejected |
| Shared vectors | `homebase-api/src/jvmTest/resources/uploads-descriptor-vectors.json`: plain descriptors of every kind, sealed ones made with an independent AES-GCM (Python `cryptography`), broken seals and older forms. `DescriptorContentVectorsTest` runs them here; odin-js runs the same file |
| Old descriptors | Each row of section 6, with real stored examples, reads as before |
| Name rules | Paths, NFC, `/` and NUL, a long name keeps its extension, an emoji at the cut, a 20-character "extension", blank |
| Content type | Wrong platform MIME, empty MIME, no extension, renamed file |
| Metadata | A GPS-tagged JPEG, HEIC, PNG, AVIF and a video, per policy, on Android, iOS, desktop and web, encrypted and public |
| Per app | One typical upload per app produces section 5's options |
| Guard (Konsist) | No code outside the builder writes `descriptorContent` or calls the thumbnail pipeline for an upload |

## 9. Decisions

| | Decision |
|---|---|
| **A** | The name lives in the descriptor content; an encrypted HomebaseFile seals its payloads' whole descriptor content with AES-GCM (section 2), in both clients. |
| **B** | The tiny stays plain on every file, Photos included since 2026-11-14 (it used to hide its tiny in `PhotoContent`). Encrypting the tiny, for every app at once, is a later change (section 7). |
| **C** | Vault keeps metadata. |
| **D** | One switch, at once, for every kind including plain files. Unencrypted files' descriptors stay plain. |
| **E** | Descriptor content uses short JSON keys (section 1); the server's own keys stay as they are. |
| **F** | An HLS playlist is always its own payload (`pls_`), so descriptor content always fits. |
| **G** | An image the scrubber doesn't handle (AVIF, TIFF) goes out as it is, with a warning in the log: re-encoding it would need a decoder for those formats on every platform, and phones rarely send them (2026-11-18; the earlier plan to re-encode them to WebP was never built). GIFs aren't stripped. |
| **H** | The odin-js half is done by the web side, not in this change: the feed is updated in the same release; Community is standalone and unaffected. |
| **I** | Live and motion photos share one format on both phones (section 3.7): data type 3, the still plus a `photo_live` clip played as SDR H.264, the motion kept in every setting (2026-11-22). |
| **J** | A forward reuses its source's key header and sends its payloads as stored, still encrypted (section 3.3): decrypting and re-encrypting gigabytes of video on a phone costs time and battery and broke HLS forwards, and the forward's payloads are the source's anyway (2026-12-01). |
| **K** | A voice note is typed by the extension its recorder wrote, not the platform's MIME table (section 3.1) (2026-12-16). |

## 10. Today, for reference

| App | Name stored | Content type | Metadata | Tiny |
|---|---|---|---|---|
| Chat | files: the raw string; audio: `AudioFile.name`; photos and videos: none | picked MIME, else extension; a voice note: its extension | stripped in the encryption step | plain |
| Moments, feed | as chat | `file.contentType()` | stripped only when encrypted (#2395) | plain |
| Stickers | none | caller's | stripped | plain |
| Photos (before it moved to the current format) | `PhotoContent.name`, encrypted | platform MIME, can be `""` | kept | in encrypted content |
| Vault | `VaultFileContent.name`, first file only | `PlatformFile.contentType()` | stripped | plain |
| Filesync | `FilesyncNodeContent.name` | `application/octet-stream` | kept | none |
| WebDrop | its manifest, raw | in its manifest: platform MIME, else extension; payloads `application/octet-stream` | kept | none |
| Contact photo | none | `PlatformFile.contentType()` | kept (now stripped) | discarded |
| Profile photos | none | `image/webp` | removed by re-encode (now also stripped on purpose) | yes |

## 11. Bugs found while surveying

| Bug | Fixed by |
|---|---|
| Public feed posts and comments publish GPS (the public path skips the strip) | #2395, right after the builder |
| Audio named by its full device path (`displayName ?: filePath`) | the name rule, 3.2 |
| Vault records only the first picked file's name | the builder, per payload |
| "Save to Vault" from chat names the file with a date | #2393's save-name helper |
