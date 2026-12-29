# Photos sync: background library sync and simple gallery — plan (chat-kmp)

Status: **Built, unproven on devices** (see `PHOTOBASE_OVERNIGHT_REPORT.md`). Date: 2026-11-04.

Scope: background photo and video backup in chat-kmp (Android and iOS), plus a simple read-only
gallery as the Photobase add-on app (all four platforms). This is Phase 0 of Photobase; the
standalone app and everything in §11 "Out of scope" come later.

Goal: keep the phone's photo and video library backed up to the user's Homebase drive, regularly
and without the user opening the app, within what each OS actually allows.

The core fact everything below follows from: **neither OS lets an app decide when it runs.** A
reliable backup is therefore a stack of independent triggers that all call one idempotent,
resumable `PhotoBackupRun`, plus a full catch-up every time the app comes to the foreground.
Missing a trigger must only ever cost latency, never a photo.

Sources: Immich mobile (`immich/mobile/`, HEAD 8cdf9ff64), Ente Photos mobile
(`ente/mobile/apps/photos/`), Apple and Android developer docs (URLs in §13). Immich and Ente are
AGPL — this plan uses their *behaviour* only; no code is to be copied.

## Decisions

| Topic | Decision |
|---|---|
| Drive | Photos drive, `SelectiveShare` sharing model |
| App | Photobase add-on with its own newly minted `appId`; `PHOTO_APP_ID` is removed |
| Module | `homebase-photobase` |
| Photo IDs | `uniqueId` calculated from the BLAKE3 content hash, not keyed (§3.2) |
| Photo quality | Photos and videos each Standard, HD or Original, defaulting to Original and HD (THUMBNAILS.md, "Where each caller lands") |
| Videos | Handled the way chat-kmp does today (HLS), including re-encoding rotated videos; reconsidered in v2 |
| Edited photos | Saved as a separate photo; reconsidered in v2 |
| Live and motion photos | One Homebase file on both phones: the still plus a clip, played as SDR H.264, the motion kept in every setting; the viewer plays it once when the photo opens (THUMBNAILS.md, "Live and motion photos"; UPLOADS.md 3.7; 2026-11-22) |
| Gallery platforms | All four, read-only; backup runs on Android and iOS only |
| Backup wake-ups | The app schedules recurring silent pushes through odin-core, with an adjustable interval (§6.2) |
| Sending uploads | The ledger feeds one shared Outbox, with one upload slot reserved for chat (§3.4) |
| Gallery data | The Photos drive is a mounted drive: the drive sync keeps a copy on the device and the gallery reads it (§3.5; 2026-11-23, replacing v1's server queries) |
| Push entry | `onPushArrived` only calls `PhotoBackupTrigger.onWake()`, so backup can be lifted out later (§3.3) |

---

## 1. Principles

1. **One backup run, many triggers.** Every trigger (media change, periodic job, push, app
   foreground, "Back up now") calls the same `PhotoBackupRun.run(budget)`. The run never assumes which
   trigger called it.
2. **Change detection uses OS change counters, not timestamps.** iOS `PHPersistentChangeToken`,
   Android MediaStore generations. Timestamps (capture date, date added) miss assets that arrive
   with old dates (AirDrop, restores, downloads) and miss edits.
3. **Checkpoint only after success.** The change-token / generation is saved only once every asset
   it covers is recorded in the local ledger. An interrupted run redoes work instead of skipping
   it (Immich: `lib/domain/services/local_sync.service.dart:113,144`).
4. **A ledger, not a cursor, decides what's left.** A local table records every device asset's
   state. "What to upload" is a query over the ledger, so failed items are retried automatically
   on the next run rather than being stranded behind a cursor.
5. **Content-hash dedupe.** The Homebase `uniqueId` is derived from the BLAKE3 hash of the
   content (§3.2), so re-running anything is safe and the same photo from two devices lands once.
6. **Work in small committed units under an explicit budget.** Every run gets a deadline from the
   trigger (≈25 s, a few minutes, or open-ended) and stops cleanly before it.
7. **The background task must not finish before the upload does.** Either the run awaits the
   upload, or the upload is handed to something that outlives the process (iOS background
   URLSession). Fire-and-forget into an in-process queue and then reporting the task complete
   loses the upload when the OS suspends the app.
8. **Foreground always catches up.** Opening the app runs a full `PhotoBackupRun` with no budget limit.

---

## 2. What chat-kmp already has to build on

| Piece | Where | Use for backup |
|---|---|---|
| Encrypted upload pipeline | `homebase-upload/.../UploadService.kt:42` (`upload(spec)`) | Upload each asset as a Homebase file |
| Multipart POST transport | `homebase-api/.../client/OdinApiProviderBase.kt:312-329` | Same; note it's one in-process POST per file (no chunking) |
| Outbox + retries | `homebase-api/.../sync/database/Outbox.sq`, `OutboxSync.kt` | Sends backup uploads; retry, storage-full and auth handling stay here |
| Scheduled push client | `homebase-api/.../client/notifications/ScheduledPushNotificationProvider.kt`, `OutboxSync.enqueueScheduledPush` | Recurring silent backup push (§6.2) |
| Add-on recipe with own app registration | `ADDING_ADDON_APPS.md`, `filesyncAppRegistration` in `AppConfig.kt` | Photobase app, drive and circle (§3.5) |
| Push wake path, Android | `androidApp/.../DriveFcmService.kt` (FCM → expedited worker + inline drain, ~10 s) | "Server says sync now" hint |
| Push wake path, iOS | `iosApp/iosApp/iOSApp.swift:199-215` (`didReceiveRemoteNotification` → `NotificationEntry.onPushArrived`) | Same |
| Background sync entry | `homebase-common/.../sync/BackgroundSyncOrchestrator.kt:32` (`syncIfAuthenticated`, waits for auth restore) | Pattern for "run with credentials from a cold background launch" |
| iOS short background grant | `homebase-api/.../platform/BackgroundExecutionAssertion.kt` (KDoc already says long uploads need a background NSURLSession) | Bridges the ~30 s after backgrounding |
| iOS continued processing (iOS 26) | `iosApp/iosApp/ContinuedProcessingBridgeImpl.swift` | "Back up now" with a system progress Live Activity |
| Gallery access + in-process observer | `homebase-common/.../gallery/AndroidGalleryManager.kt`, `IOSGalleryManager.kt`, `IOSGalleryLibraryObserver.kt` | Asset enumeration; observer only while running |
| iOS background modes | `iosApp/iosApp/Info.plist:49-55` has `fetch`, `remote-notification` | Need to add `processing` and BGTask identifiers |

Gaps to fill: no periodic/processing background tasks for backup, no MediaStore content trigger,
no change-token/generation tracking, no background URLSession. Chunked/resumable upload is v2.

---

## 3. Architecture

New module **`homebase-photobase`**, holding backup and the gallery, depending on `homebase-api`, `homebase-upload`,
`homebase-common`, `homebase-chat` (for the viewer, §3.5). Apps wire platform schedulers to it.

```
            triggers (platform)                         homebase-photobase (common)
 ┌──────────────────────────────────┐        ┌──────────────────────────────────────┐
 │ Android: content-URI job,        │        │ PhotoBackupRun.run(budget)           │
 │   periodic job, FCM, UIDT job    │──────▶ │   1. DeviceChangeSource.changes()    │
 │ iOS: BGAppRefresh, BGProcessing, │        │   2. Ledger.apply(changes)           │
 │   silent push, URLSession events,│        │   3. checkpoint token/generation     │
 │   BGContinuedProcessing          │        │   4. In parallel: hash, dedupe,      │
 │ Both: app foreground             │        │      prepare, Outbox uploads         │
 └──────────────────────────────────┘        │ BackupStatus (StateFlow for UI)      │
                                             └──────────────────────────────────────┘
```

Components (interfaces in commonMain, `expect`/`actual` or injected per platform):

- **`DeviceChangeSource`** — returns `Changes(inserted, updated, deleted, newCheckpoint, isFull)`
  since a stored checkpoint; falls back to a full enumeration when the checkpoint is missing or
  invalid. Also exposes `export(asset) → file path` (original bytes, iCloud download allowed).
- **`BackupLedger`** (SQLDelight table `DeviceBackupAsset`) — one row per device asset:
  `deviceAssetId, albumIds, mediaType, modifiedAt, size, contentHash?, uniqueId?, state
  (NEW|HASHED|QUEUED|UPLOADING|DONE|FAILED|SKIPPED|DELETED_ON_DEVICE), attempts, lastError,
  nextAttemptAt`. Plus a `BackupCheckpoint` key/value per identity + volume.
- **`Hasher`** — streams the original through `Blake3Hasher` and derives the `uniqueId` (§3.2);
  batched and cancellable.
- **`Uploader`** — turns `HASHED` rows into Homebase uploads after a dedupe check against the
  server by `uniqueId`. Two implementations: the shared Outbox (§3.4) and, while the iOS app is
  in the background, the background URLSession (§6.3).
- **`BackupScheduler`** — platform; arms/cancels triggers from `BackupSettings`.
- **`PhotoBackupTrigger`** — the only thing push handling knows about backup (§3.3).
- **`PhotoBackupRun`** — the orchestrator; a process-wide mutex so only one run is active; honours the
  budget; publishes `BackupStatus`.

### 3.1 `PhotoBackupRun` steps

In order:
1. Skip if another `PhotoBackupRun` is already going.
2. Wait for credentials to load (cold background launches restore them late).
3. Stop and record why if backup is off or blocked (network, battery, permissions).
4. Ask the OS what changed since the saved checkpoint, or list everything if there's no valid
   checkpoint.
5. Record new, changed and deleted photos in the ledger, in one transaction.
6. Save the new checkpoint, only after that transaction commits.

In parallel, until nothing is left or time runs out:
- **Hash:** hash several photos at once and calculate each `uniqueId`.
- **Dedupe:** check several photos at once against Homebase, and mark any already there as `DONE`.
- **Prepare:** prepare several photos at once (thumbnails, EXIF, encryption), with HLS video one at
  a time because it's heavy on CPU and disk.
- **Hand off:** give prepared items to the Outbox, or the iOS background URLSession when the app is
  in the background.
- **Upload:** start the Outbox with `send(force = true)`, because a plain `send()` is skipped during
  a background wake when the WebSocket is offline. Up to two uploads at once.
- **Record results:** mark each photo `DONE` when the server confirms it, or schedule a retry.

In order, at the end:
1. Stop starting new work when time runs out.
2. Wait for in-flight uploads to finish, or until the deadline.
3. Publish status for the UI and re-arm the triggers.

Order inside the run: oldest-first for the initial backup, **newest-first for incremental**
(people expect the photo they just took to appear). Photos before videos in short budgets.

### 3.2 Hashing and dedupe

**BLAKE3 everywhere backup writes, no SHA** — the same choice as the filesync Rust app, and it
reuses what chat-kmp already has:

| Piece | Where |
|---|---|
| BLAKE3 (one `Blake3Hasher` on all four platforms, native C on Android and iOS; official test vectors, on a phone and the iOS simulator too) | `homebase-api/.../crypto/Blake3Hasher.kt`, `IncrementalHasherTest.kt` |
| Encrypt + hash in one streaming pass → `PayloadHash(storedHash, contentHash)`; the server verifies the upload | `homebase-api/.../crypto/PayloadHashing.kt` (`encryptWithPayloadHash`) |
| Download verification against the same hash | `PayloadDownloadService.streamVerified` |
| Precedent: BLAKE3 payload hashes, 4105 treated as success | `homebase-core/.../filesync/FilesyncUploader.kt:76`, `FilesyncUploaderTest.kt:38` |

`PayloadHashAlgorithm.Sha256` stays for existing chat files; backup never writes it.

**`uniqueId` comes from the content hash.** It's derived from the plaintext BLAKE3 digest of the
original bytes, so the same bytes produce the same id on every device. For a Live Photo it's
derived from both parts; an Android motion photo is one file, so its id comes from that file. Video is hashed from the original file, before HLS.
- Accepted tradeoff: the calculation is public, so anyone who can read the drive's `uniqueId`s can
  check whether the user holds a known photo.
- The scheme must be fixed before Phase 1 ships: changing it later re-hashes and re-uploads
  every backed-up asset.

**Two reads per uploaded asset.**
1. *Hasher:* plaintext BLAKE3 → `uniqueId` → dedupe check. Nothing is encrypted or written for an
   asset that is already on Homebase.
2. *Uploader:* `encryptWithPayloadHash(..., Blake3)` re-computes the plaintext digest while
   encrypting. **It must equal pass 1's digest**; if not, the asset changed in between — return
   the row to `NEW` instead of uploading new bytes under the old id. Videos go through chat-kmp's
   HLS path instead; how this check applies there is settled when that task is built.

**Dedupe across devices.**
- Before uploading: ask the server (query by `uniqueId` on the Photos drive, live files and tombstones;
  the device's copy may lag another device's backup). If present → mark `DONE`, no upload. If it's a
  tombstone → mark `SKIPPED`: the photo was deleted for good from the bin, whose deletes keep the
  `uniqueId` on the tombstone (`tombstone.keepUniqueId`, odin-core v0.1.997), and is never sent again;
  "check the drive again" passes over it. Deletes from before that, or by an older app, cleared the
  `uniqueId`, so those photos are still backed up again.
- A 4105 counts as `DONE` even when the `uniqueId` is held by such a tombstone: an upload already in the
  Outbox while another device deletes the photo for good. Sending it back through the check instead could
  loop, so the rare case counts as backed up until "check the drive again".
- Two devices racing on the same photo both pass the check; the server keeps one file per
  `uniqueId` per drive and rejects the second with `ExistingFileWithUniqueId` (4105,
  `ClientException.isExistingFileWithUniqueId()`). Backup treats 4105 as **success** → `DONE`,
  never a retry or failure.
- Known limit: only byte-identical copies dedupe. iCloud-synced originals match; a photo
  AirDropped as JPEG, recompressed by a messenger, stripped of location, or edited does not and
  lands as a second file. Perceptual/metadata matching is out of scope for v1.

**Edits.** Rows edited on the device (iOS "updated", Android `GENERATION_MODIFIED`) get re-hashed;
a new hash is saved as a separate photo in v1. How to handle edits properly is reconsidered in v2.

**Throughput.** Android runs the official BLAKE3 C library with NEON through JNI (`homebase-blake3`), behind the same
`Blake3Hasher` and test vectors: 453–933 MB/s against 44 MB/s for the Kotlin port on a Pixel 5. Desktop, web and iOS
still run the port. iOS could take the same C library through cinterop. Numbers per device: `MEDIA_BENCHMARKS.md`.

### 3.3 Entry from a push wake

`NotificationEntry.onPushArrived` makes one call, `PhotoBackupTrigger.onWake()`, and knows nothing
else about backup, so backup can later be lifted out of chat-kmp. The interface lives in
`homebase-common`, because `homebase-photobase` depends on that module; `homebase-core` binds the
implementation in Koin.

- **Android:** `onWake()` only enqueues a separate backup worker with its own unique work name.
  Running the backup inside `DriveSyncWorker` would hold its `KEEP` slot, and pushes arriving
  meanwhile would lose their payloads.
- **iOS:** `onWake()` starts `PhotoBackupRun` alongside `captureAndUpload`, limited to what's left
  of the ≈30 s fetch window.

### 3.4 Ledger and Outbox

The ledger decides whether a photo is backed up; the Outbox only sends. There is no separate
backup outbox, because it would duplicate `OutboxSync`'s retry, storage-full and auth handling.

- `HASHED` rows enter the Outbox in small batches, so a whole library is never encrypted up front.
- One of the Outbox's three upload slots is reserved for chat, so backup can't hold up a message.
- Outbox success → ledger `DONE`. `OutboxItemDropped` → ledger back to `HASHED` with a backoff, so a
  drop never loses a photo.
- The iOS background URLSession bypasses the Outbox (§6.3).

### 3.5 Photobase add-on and gallery

- Follows `ADDING_ADDON_APPS.md`: onboarding, permissions, nav icon, settings toggle.
- Registers its own app, Photos drive (`SelectiveShare`) and circle, following
  `filesyncAppRegistration` in `AppConfig.kt`. Sharing UI is out of scope.
- Gallery, on all four platforms and read-only: tiny thumbnail first, then larger sizes.
- **Data:** the Photos drive is mounted like any add-on's drive, and only `DriveSyncManager` syncs it.
  The gallery reads the device's copy, so it works offline. It syncs on Photos' own sign-in, in a round
  of its own beside Chat's, so a first sync of a big library holds up no other drive. (v1 queried the server and never
  mounted the drive, to keep tens of thousands of records off the device and out of wake-ups;
  2026-11-23 reversed that so the gallery can scroll the whole library.)
- **Updates:** a sync round writes without events and sends `Stopped` once it's done; after that each
  change arrives with its file in `BatchReceived`, over the WebSocket. The gallery follows both, shows
  the drive sync's progress, and its refresh button asks the drive to sync.
- **Activation:** `OptionalDriveActivation`, once the setup check finds Photobase installed. Once it's
  found uninstalled, the drive is unmounted and its records and sync position deleted.
- **Grid:** a new control, kept simple, modelled on `MomentsAlbumGrid` (grouped by capture date).
  `MomentsAlbumGrid` itself is tied to Moments and isn't reused.
- **Viewer:** `FullScreenMediaViewer` as is, plus chat-kmp's video player. It lives in
  `homebase-chat` and is keyed by `messageId`, so `homebase-photobase` depends on `homebase-chat` and
  passes file IDs as message IDs. Untangle this before lifting Photobase out of chat-kmp.
- **Where a photo shows: its archival status.** Plain values, matched exactly. Each shelf has a base
  (0 library, 1 archive, 2 bin), and a photo that didn't come from the user's own camera roll carries a
  band on top, which it keeps as it's archived, binned and restored, so restoring puts it back where it
  came from:

  | Status | Meaning | Shows in |
  | --- | --- | --- |
  | 0, 1, 2 | The user's own photo: library, archived, binned | the timeline, Archive, Bin |
  | 10, 11, 12 | From a phone app folder (`PhoneFolderStatus`) | its phone folder, Archive, Bin |
  | 20, 21, 22 | From an app, e.g. a moment copied from chat (`FromAppStatus`) | From apps and its albums, Archive, Bin |

  The timeline shows only 0. Albums show the library and archive statuses of every band, so a copy
  from chat shows in its Moments album and never in the main grid. The Library screen's From apps
  gallery shows every copy at 20, so one taken out of its last album, or whose album is deleted, is
  still seen. Moments copied from chat are the copies at 20 (§3.6). "Add to library" (From apps' toolbar, an
  album's when every pick is at 20, and the viewer) moves it to 0 with `PhotoMover.toTimeline`, the same
  move that takes a phone folder's 10 to 0; Undo puts each photo back at the status it had. An album or
  Favorites archives, unarchives and bins each photo from its own shelf, keeping its band.
  `ArchivalStatus` keeps a number this app doesn't name, so an app that doesn't know a band still
  writes it back unchanged; one from before that change (2026-12-08) reads it as 0, so nothing writes
  a new band until a release that knows it has shipped.
- **Live and motion photos:** the viewer plays the clip once when the photo opens, then cross-fades
  to the still; on the web, where a clip can't play, it shows the largest thumbnail (THUMBNAILS.md,
  "Live and motion photos").

### 3.6 Moments albums: copies from chat

A moment in a chat (ADDING_TYPED_MESSAGE_KIND.md, "Moment") is copied into the Photos library of each
member who has Photos set up, so it stays theirs whatever happens to the chat.

- **When.** `MomentPhotoCopyService` (homebase-chat) scans on whatever can bring a moment to copy: a chat batch
  that arrives, a REST sync round of the chat drive that found something, an own moment's send that completes,
  Photos set up or signed in again, the chats loaded, and the app's start. Each scan, one at a time, reads
  every moment message, shared or marked, not yet done. One it can't copy yet (its chat or its marked message not
  synced, the contacts not loaded to name the album, Photos locked, a failure) stays to the next scan. One that never can is done: its marked message deleted, no photo or video
  (stickers and audio aren't copied), a descriptor that doesn't parse, an own send that failed, every item held by
  an earlier moment, or hidden from me by my leaving the chat (`exitedAt`), as the chat hides it.
  It copies only while Photos is set up and unlocked on this device.
- **Older moments too.** A moment from before Photos was set up on this device is copied once it is, as is
  every moment already synced to a device that signs in again (its newest 1,000
  chat files, plus what its chats loaded since).
- **Per chat, on by default.** The chat's settings screen has "Copy moments to Photos". Off is a local tag
  on the conversation file (`ConversationMomentsNotCopiedTag`), so it follows the user to their other
  devices. A moment that arrives while it's off is handled without a copy and isn't copied when it's
  turned back on.
- **Once per item.** The chat media auto-save's local table (`AutoSavedMedia`) also records each moment and
  payload handled, its payload key prefixed, and each moment done, so a
  re-sync, an edit or a reaction doesn't copy it again. An item that fails (offline, the drive locked) isn't
  recorded and is tried again on the next trigger. Two devices copying the same item land one copy: the
  server keeps one file per `uniqueId`.
- **What is copied.** Each photo or video the moment shows: its own payloads, or the marked message's chosen
  ones. The payload as received is written to a file as a save does (`PayloadReader.writePlayable`: an HLS
  video becomes its MP4) and goes through the same path as a dropped file (`PhotoDrops`): `BackupRequestBuilder`,
  so `UserUploadBuilder`'s rules (UPLOADS.md section 5), then the Outbox. Always at Original, photos and
  videos alike, whatever the backup's quality settings: the copy is the picture as it was sent.
- **Its date and place.** Its metadata is kept, as for every Photos upload, but a chat photo was stripped
  by its sender (UPLOADS.md section 3.4), so there is usually none: the capture time falls back to when the
  message was sent, and there is no location.

**The copy rules.**

| Case | What happens |
| --- | --- |
| The moment's source hash is a photo on my Photos drive (e.g. my own photo coming back, or one I shared from Photos, whose source hash is its Photos ID: UPLOADS.md section 3.8) | No copy; that photo gets the chat's album tag and stays where it is |
| The bytes I received are already a photo on my Photos drive (the same photo from a second chat) | No copy; that photo gets this chat's album tag too |
| Neither | A new copy at status 20, tagged with the chat's album. A photo's `uniqueId` = `PhotoUniqueId.fromContentDigests(listOf(blake3(received bytes)))`; a video's, whose received bytes are a remux that may differ by device, is made from the message's `uniqueId` and payload key, so it never equals a backup's (UPLOADS.md section 5) |
| The source hash, or the new copy's `uniqueId`, was deleted for good before | No copy, as backup doesn't send it again (§3.2) |
| An older app sent it without a source hash | Only the received bytes are checked; the copy is still made |

The source hash is kept beside the copy, in `PhotoContent.sourceHash`; a copy found by its received bytes
keeps what it had. Tags go on through the Outbox (`TagUntouchedFileOutboxRequest` with `onlyIfUntouched` off, one row
per photo and tag), after the copy's own upload, whatever else the photo's local data holds; after a heart still
queued for the same photo too, which stands down once anything has written its local data.

**Albums.**

- One album per chat, a record of its own file type (`MomentsAlbumFileType`, 7206) so Photos tells it from
  the user's albums; its photos carry its id as a local tag, like an album's. Its id is the conversation's
  `uniqueId`: computed from both names for a one-to-one chat (`XorIdUtil.getNewXorId`), the creator's
  random id for a group, the fixed `ConversationWithYourselfId` for the chat with yourself (it never
  goes through the XOR, so it can't come out all zeros). The chat and the album are on different drives.
  Every device computes the same id, so two devices copying at once write the same record (the second
  write finds the first and updates it) and tag into the same album.
- Named when it's made, the same in every language: the group's title, or for an untitled group its other
  members' names as saved in contacts (domains otherwise, and not before the contacts load), the contact's name for a one-to-one chat, the user's own
  domain for the chat with yourself. A copy into an album already there leaves its name. When the chat's name
  changes (a group is renamed, a saved contact's name changes), the album is renamed; an album that's gone isn't made
  again by a rename.
- Albums shows one Moments entry, listed while any Moments album exists, which opens the chats' albums;
  each is an ordinary album gallery (grid by date). Moments albums can't be renamed or deleted in Photos:
  the chat names them.

**Separate lives.** Removing a moment in chat, or deleting the chat, never touches the copy; deleting or
binning the copy never touches the moment. Nothing in either direction is listened for.

**Release gate.** Nothing writes 20 until a release whose `ArchivalStatus` keeps an unknown status, and
that knows the band (#3151), has shipped; until then this stays unmerged.

### 3.7 Folder import on desktop

For moving one large folder into Photos, such as years of a camera roll kept on a computer or in OneDrive.
It's its own action, "Import folder…", and not a drop: a drop leaves the files where they are, an import
moves them.

- **The folder is the record.** Each file moves out of the folder once it's in Photos, into a folder beside
  it named `<folder> (in Homebase)`; for a drive's root, which has no name to build on, into `Completed
  import` inside it. These names aren't translated, so a folder imported on one computer reads the same
  on another. What's left in the folder is what's left to do: no ledger rows, no hash cache.
- **When a file moves:** once the Outbox reports it sent (`ItemCompleted`), or as soon as it's checked when
  the drive already has it or it was deleted from Photos for good. Under the folder beside it, it keeps the
  path it had under the imported one. Files that aren't photos or videos, and files that failed, stay.
- **Never replace, never delete.** A move is a rename on the same volume and never replaces a file already
  there (`FileOperationsProvider.moveFile`); one that can't move stays and counts as failed. Nothing in the
  folder is deleted: deleting what was imported is a separate, later step.
- **Sent as a drop is:** the same `uniqueId`, dedupe, `BackupRequestBuilder` and `OutboxBackupUploader`
  (§3.2), but read in batches, so uploads start while the rest is still being hashed.
- **Carries on by itself.** The app remembers one unfinished import: its folder, and the video quality read
  when it started, which every run of it uses. The first time Photos opens after the app starts or a sign-in,
  it runs again over what's left; a folder not there then (a drive unplugged) is kept for next time. A file
  still with the Outbox from an earlier run moves when its `ItemCompleted` arrives; one the app closed
  before that is found on the drive next time and moves then.
- **One at a time.** While an import is unfinished, picking another folder is refused and says so;
  picking its own folder again carries it on.
- **Never a sync service's top folder.** The OneDrive, Dropbox or Sync.com folder itself is refused, saying
  why: the done folder would be outside it, so the service would delete the moved files from its cloud. A
  folder inside one is fine: its done folder stays inside too.
- **Ends** when nothing is left uploading: finished, with what failed listed. It's desktop only, where
  a folder on disk can be picked.

---

## 4. Change detection per platform

### Android
- Android 11+ (API 30): store `MediaStore.getVersion(volume)` and the highest
  `GENERATION_MODIFIED` per volume. Delta = rows with `GENERATION_MODIFIED > stored OR
  GENERATION_ADDED > stored`. If the version string changes → full enumeration.
  (Android docs; Immich does exactly this: `android/.../sync/MessagesImpl30.kt:44-100`.)
- Android ≤10: always full enumeration (cheap compared with uploading).
- Deletions aren't in the generation delta: diff the ledger's asset ids against a full id list
  of the whole device, whatever the album choice. It is asked for only by a run the user started or
  the open app, at most once a day or after "Check for missing backups" is pressed, never by an
  automatic background run. A pass that lists the whole device anyway counts as the check: Limited
  access is always a full scan, and so is a volume scanned in full (Android 10 and below always
  are). An iOS album choice that isn't the whole library lists only the choice, which finds no
  deletions. A volume that isn't mounted (an SD card that is out) isn't checked: its rows keep
  their state, and exporting one waits for the card. Android 9 has one volume name for all
  storage, so it can't tell a card that is out from deleted photos.
- A photo outside the album choice isn't deleted: a backed-up one stays done, and one in the Outbox
  is still sent. "Check for missing backups" sends done photos back through the server check from
  the listing of the run that answers it, so only those in the album choice go. One not yet handed to the Outbox (new, hashed or failed) is forgotten, and comes
  back as new when the choice includes it again; one that crashed the app while preparing stays
  failed, and "Retry failures" leaves it out until the choice includes it again; meanwhile it isn't
  counted or listed as a failure.
- Permissions: `READ_MEDIA_IMAGES` + `READ_MEDIA_VIDEO` (13+), `ACCESS_MEDIA_LOCATION` plus
  `MediaStore.setRequireOriginal()` or GPS EXIF is redacted; handle partial access
  (`READ_MEDIA_VISUAL_USER_SELECTED`, 14+) by backing up only what's granted and saying so.

### iOS
- iOS 16+: store a `PHPersistentChangeToken`; `fetchPersistentChanges(since:)` gives inserted,
  updated and deleted local identifiers. On `persistentChangeTokenExpired`, no token, or limited
  library access → full enumeration. (Apple docs; Immich: `ios/Runner/Sync/MessagesImpl.swift:81-206`.)
- iOS 15 and below: full enumeration each run (fetch ids only, diff against ledger).
- Shared/iCloud shared albums are not in the change history — re-diff them on foreground only.
- "All" (and the camera roll, which is all on iOS) backs up the user library and albums synced
  from a computer; PhotoKit leaves synced ones out unless asked. iCloud shared albums stay out, as
  the album picker leaves them out. Every listing's whole-device set also counts shared ones, so
  no path marks one deleted that another listed.
- Use `authorizationStatus(for: .readWrite)`; the old API reports `.authorized` for limited access.
- After a background launch, the first foreground run does a full enumeration (Immich found
  deltas can miss assets after a background launch: `app_life_cycle.provider.dart:68-72`).

---

## 5. Android triggers

| Trigger | Mechanism | Constraints | Notes |
|---|---|---|---|
| New photo/video | One-time WorkManager job with `addContentUriTrigger` on `MediaStore.Images/Video` EXTERNAL (and INTERNAL), descendants = true; update delay 30 s, max delay 5 min | network per settings; charging if set | Fires once — re-enqueue it at the **start** of every run and at app start. Not persisted across reboot; WorkManager re-registers on boot, but also re-arm on process start (Immich admits a lost trigger after process kill: `ImmichApp.kt:12-21`) |
| Safety net | Periodic WorkManager, 1 h (min 15 min), `ExistingPeriodicWorkPolicy.UPDATE` | network per settings | Calls the same run |
| Overnight catch-up | Periodic 6–12 h, requires charging + unmetered (+ idle) | charging lifts standby-bucket limits | Where the big first backup actually finishes |
| Server hint | Existing push path → `onPushArrived` → `PhotoBackupTrigger.onWake()` enqueues a separate expedited backup worker (§3.3) | — | Expedited quota can downgrade to deferrable (already observed, #987) |
| "Back up now" / first import | **User-initiated data transfer job** (API 34+, `setUserInitiated(true)`, `RUN_USER_INITIATED_JOBS`, notification required); on API <34 an in-app run, and leaving the app hands over to the background workers | network | Must be started while the app is visible; not for automatic work, except the mid-transcode job below, started as the app is left for a video the open app's run already began. Below 34 queued work could start later in the background, where Android 12+ refuses a foreground service |
| App foreground | Start `PhotoBackupRun` in the app scope | — | Delta; the full id list (deletions) at most once a day |
| Leaving the app mid-transcode | A second user-initiated job (API 34+, its own id) scheduled as the app is left, while a video is being transcoded | network | Keeps the process running so the open app's run finishes that video's transcode in place, then stops it at the hand-off to the Outbox; the rest goes to the background workers, armed as the app is left since the job may never start (it needs a network, as every user-initiated job does); a worker starting once the job has started returns at once, and the hold's end arms them again, while one starting before it (offline) stops the video and runs as if the app had been left without a hold. The system stopping the job (the network lost) stops the run as leaving would have. Returning to the app lets the job go and the run carries on. The video's prepare count stays while held; in the next process, before its first run, the held video's attempt is taken back unless the last exit reason (`ApplicationExitInfo`) was a crash, native crash or ANR, so a converter that crashes still reaches the crash guard. Below 34, if the job is refused, and on iOS, the run is cancelled as before and the transcode starts over |

Budget handling: WorkManager stops a worker after ~10 min; budget the run at **9 min** and
return `Result.success()` with work remaining (next trigger continues). Use `Result.retry()` only
for "nothing uploaded because of a transient error", with exponential backoff from 1 min.

Foreground service: only inside the UIDT path, type `dataSync`. Android 15 caps
`dataSync` at **6 h per 24 h** — handle `onTimeout()` by stopping within seconds.

Battery: Doze and standby buckets (Restricted after 8 days unused on 13+) will throttle all of
this. Offer, never force, the battery-optimisation exemption ("photo management" is an accepted
use case in Android's Doze docs) and link to dontkillmyapp.com for the phone's maker.

Constraints mapping: "Wi-Fi only" → `NetworkType.UNMETERED` on the job (so it doesn't wake just to
decline — Ente uses CONNECTED and skips in app code: `lib/utils/network_util.dart:4-16`);
"charging only" → `setRequiresCharging(true)`; always `setRequiresBatteryNotLow(true)`.

---

## 6. iOS triggers

### 6.1 Background tasks
- `BGAppRefreshTask` `…backup.refresh`: earliest +15 min; ≈30 s total. Use for: apply changes to
  the ledger, hash a few photos, **hand uploads to the background URLSession**. Budget 25 s.
- `BGProcessingTask` `…backup.processing`: `requiresNetworkConnectivity = true`,
  `requiresExternalPower = true` (also disables the CPU monitor); several minutes, usually
  overnight on the charger. Hashing and big batches go here.
- Register both in `application(_:didFinishLaunchingWithOptions:)` before launch finishes. Add
  `processing` to `UIBackgroundModes` and both ids to `BGTaskSchedulerPermittedIdentifiers`.
- **Resubmit each request at the start of its handler** (one request = one launch), and on every
  app launch. If the refresh task fires while a processing task is running, end it immediately
  with success so the time isn't counted against us.
- Always set `expirationHandler` → cancel the run, save state, `setTaskCompleted` within ~2 s.

### 6.2 Silent push
- A `content-available` push reaches `PhotoBackupTrigger.onWake()` through the existing
  `didReceiveRemoteNotification` → `onPushArrived` path (§3.3); the run shares the ≈30 s window
  with chat sync and location capture. Apple: no more than 2–3 per hour; not delivered after the user
  force-quits; held pushes are collapsed to the newest. Treat as a hint only.
- **The app schedules these itself** with odin-core's scheduled push: `OutboxSync.enqueueScheduledPush`
  with `silent = true` and a `recurrenceInterval`. No new API client is needed.
- The interval is a setting. The API floor is 5 minutes, faster than Apple's 2–3 per hour; Proposed:
  default about 1 hour, minimum 30 minutes.
- One shared schedule per identity, not one per device, because a push is expected to reach all of
  the identity's phones.
- Silent pushes stay on the chat `appId`, not Photobase's; pushes under any other `appId` are
  expected to be rejected. Confirm by test.
- Confirm that a scheduled silent push actually wakes a backgrounded iPhone; so far only one-shot,
  visible event reminders use this API.

### 6.3 Background URLSession uploads (the main iOS lever)
- The OS daemon keeps uploading after the app is suspended or even terminated, then relaunches
  the app via `handleEventsForBackgroundURLSession` to report results.
- Requirements: **upload from a file**, one session identifier, recreate the session on relaunch,
  queue in batches (≈50–100), not thousands. Tasks queued from the background are discretionary
  and each background relaunch adds a growing delay before new tasks start.
- What this needs in chat-kmp: today an upload is an in-process Ktor multipart POST
  (`OdinApiProviderBase.kt:312-329`). Add a path that **writes the fully encrypted multipart body
  to a file** (headers + encrypted payloads + thumbnails) and hands `(URLRequest, bodyFile)` to a
  Swift `BackgroundUploadBridge`. Auth headers/cookies must be on the request (they can't be
  refreshed mid-transfer); completion callbacks update the ledger and remove the body file.
- `BackgroundExecutionAssertion` stays for small in-process work; it's the documented ceiling
  (`BackgroundExecutionAssertion.kt` KDoc) this replaces for media.

### 6.4 "Back up now" and the first big backup
- `BGContinuedProcessingTask` (iOS 26) via the existing `ContinuedProcessingBridgeImpl.swift`:
  user-started only, shows system progress, cancellable; must report progress or it is killed
  first. Apple explicitly says not to use it for automatic backups or photo syncing.
- Fallback on <26 and for very large libraries: a "keep the app open" backup screen that keeps the
  screen on and dims it (Ente's "Backup mode", `lib/ui/home/large_backup_screen.dart`), plus
  telling the user to plug in.

### 6.5 PhotoKit Background Resource Upload extension (iOS 26.1+) — evaluate, don't build yet
- The only API where **the system watches the photo library and runs the app's extension when it
  changes**, and the system does the upload (including iCloud originals), with retries.
- Fit problems for Homebase, to resolve before adopting:
  - The request body is the **raw asset bytes** only; Homebase uploads are encrypted multipart
    (metadata + encrypted payload + thumbnails). Would need a server endpoint that accepts a raw
    (or client-encrypted-in-extension?) stream and a separate metadata call — needs odin-core
    owner input.
  - Needs full library access, a fixed `BackgroundUploadURLBase` in Info.plist (reportedly only
    used for a connectivity check), and server support for the IETF resumable-upload draft
    (`OPTIONS`/`Upload-Limit`, `104` interim response).
  - Reported: replaced in iOS 27 by `PHBackgroundResourceUploadJobExtension`. Verify on Apple's
    pages before design work; this came from a research pass, not read first-hand.
- Decision gate: spike in Phase 4. If the server can accept it, this becomes the primary
  automatic iOS path and BGTasks become catch-up.

### 6.6 Not doing
- Significant-location-change / region-monitoring wake-ups (OneDrive, PhotoSync, Nextcloud used
  them): App Review 2.5.4 / 5.1.5 risk, needs "Always" location, and a May 2026 developer report
  says they no longer relaunch a force-quit app on iOS 26.4.
- Silent audio, Live Activity or VoIP keep-alive hacks.

---

## 7. Uploading large files within budgets

- Today Homebase upload is one POST per file. A 2 GB video over a weak link won't fit an Android
  9-min window and is fragile even on a background URLSession.
- **v2, server ask (odin-core, needs owner):** chunked/resumable upload for payloads (Ente keeps
  20 MB parts with per-part state in SQLite and resumes after interruption:
  `lib/db/upload_locks_db.dart:109-135`, `lib/module/upload/service/multipart.dart:258-287`).
  Ideally the IETF resumable-upload draft so §6.5 can reuse it.
- In v1: a failed upload is retried from the start; photos first; videos only on unmetered + charging or in the foreground; per-file
  size ceiling for short budgets (Ente skips background videos unless resumable is on:
  `remote_sync_service.dart:658-659`).
- Encrypted temp bodies live in cache, are keyed by `uniqueId`, survive process death (so an
  iOS relaunch can resume), and are swept when the ledger row reaches `DONE`/`FAILED`.

---

## 8. Settings and user-facing status

Settings (per identity): backup on/off · which albums (default: Camera / Recents) · Wi-Fi only
(default on) · videos on cellular (default off) · charging only (default off) · backup push interval
· "only back up new items from now".

Status screen: last successful run time, pending count, uploading now, failures with reason and
"retry", and **why it's paused** (no network, waiting for Wi-Fi, low battery, Low Power Mode,
Background App Refresh off, battery optimisation on, limited library access, storage full).
While Android withholds photo locations (no `ACCESS_MEDIA_LOCATION`), the status screen and the backup
settings both say so, with **Include locations**. With **Back up locations** on (the default), backup
pauses until they're allowed (`LocationsWithheld`), turning it back on stops a run going without them, and
the gallery says "Backup paused due to missing permissions" once per pause (for `NoLibraryAccess` too);
turned off, backup goes on without them.

User guidance shown in-app (every serious app ends up here — Google Photos, Dropbox, OneDrive,
Immich, Ente all say it): don't swipe the app away; keep Background App Refresh on; plug in and
keep the app open for the first backup; on Android allow unrestricted battery for best results.

Notification: low-importance, only for ongoing user-started transfers (Android UIDT requires one)
and for "N items keep failing".

---

## 9. Failure handling

- `OutboxSync` retries sends. When it drops a row, the ledger's `attempts` + `nextAttemptAt` back
  it off (1 min → 6 h cap) before it re-enters the Outbox; permanent errors (unsupported type, asset
  gone, too large) → `SKIPPED` with reason, not retried.
- Storage full on the Homebase drive → pause all uploads, surface it, retry on foreground.
- Auth lost → pause; never call logout from backup code.
- Asset deleted on device (absent from a whole-device listing, on storage that was read, not just
  outside the album choice): mark `DELETED_ON_DEVICE`; **never delete from Homebase automatically**
  (backup, not mirror). Proposed later option: "remove from Homebase when deleted on phone", off.
- Foreground and background runs share one mutex; the iOS URLSession is the only thing allowed
  to keep uploading while the app is suspended, and the ledger's `UPLOADING` state records the
  task id so a foreground run doesn't double-send.

---

## 10. Testing

- **jvmTest (common):** ledger state machine; checkpoint saved only after commit; deletion diff;
  dedupe by `uniqueId`; 4105 → `DONE`; pass-2 digest mismatch → `NEW`; Outbox drop → back to
  `HASHED`; budget/deadline stop; resume after a kill mid-run (fake `DeviceChangeSource`, fake `Uploader`, virtual time).
- **commonTest on all four platforms:** `uniqueId` derivation is identical on each.
- **Gallery:** tests on all four platforms.
- **Android instrumentation (emulator):** insert images via MediaStore → content trigger fires;
  `adb shell cmd jobscheduler run -f` to force jobs; `adb shell dumpsys deviceidle force-idle` for
  Doze; `am set-standby-bucket … rare/restricted`; reboot re-arm.
- **iOS (simulator + device):** `e -l objc -- (void)[[BGTaskScheduler sharedScheduler]
  _simulateLaunchForTaskWithIdentifier:@"…"]` in LLDB to launch tasks; `_simulateExpiration…` for
  expiry; background URLSession resume after the app is killed by the debugger (not force-quit);
  limited-library mode. PhotoKit upload extension is not available in the simulator.
- **Soak test:** a week on real phones (one Pixel, one Samsung, one iPhone) with the app not
  opened, counting the delay from capture → on Homebase. That number is the real success metric.

---

## 11. Task list

### Phase 1: Backup works while the app is open
- [x] Create `homebase-photobase` module
- [x] Add ledger and checkpoint tables
- [x] Derive `uniqueId` from the content hash
- [x] Android change detection
- [x] iOS change detection
- [x] Full enumeration fallback
- [x] Deletion detection
- [x] Build the Hasher
- [x] Build dedupe check
- [x] Read capture date and location from EXIF
- [x] Generate thumbnails on upload
- [x] Back up Live Photos as one file with two payloads
- [x] Derive the Live Photo `uniqueId` from both parts
- [x] Back up videos through chat-kmp's HLS
- [x] Feed the Outbox from the ledger
- [x] Reserve one Outbox upload slot for chat
- [x] Support several upload streams for bulk import
- [x] Build `PhotoBackupRun`
- [x] Run hashing, dedupe, preparing and uploading in parallel
- [x] Run a `PhotoBackupRun` on app foreground
- [x] Handle failures and retries
- [x] Schedule, update and cancel the recurring backup push
- [x] One shared schedule per identity, not one per device
- [x] Push interval setting
- [x] Backup settings screen
- [x] Backup status screen
- [x] Media permissions flow

### Phase 2: Simple gallery add-on
- [x] Mint the Photobase `appId`
- [x] Register the Photobase app, drive and circle
- [x] Remove the unused `PHOTO_APP_ID`
- [x] Add-on setup (onboarding, permissions, nav icon, settings toggle)
- [x] Query the Photos drive from the server, paged
- [x] Query on open, plus a refresh button in the top bar
- [x] New gallery grid by capture date, modelled on `MomentsAlbumGrid`
- [x] Tiny thumbnail first, then larger sizes
- [x] Use `FullScreenMediaViewer` as is
- [x] Reuse chat-kmp's video player

### Phase 3: Android background
- [x] Set wake-time budget and order alongside chat sync
- [x] Add `PhotoBackupTrigger` and call `onWake()` from `onPushArrived`
- [x] Android: `onWake()` enqueues a separate backup worker
- [x] New-photo trigger
- [x] Periodic job
- [x] Overnight job
- [x] "Back up now"
- [x] Battery guidance

### Phase 4: iOS background
- [x] Register background refresh task
- [x] Register overnight processing task
- [x] iOS: `onWake()` starts `PhotoBackupRun` alongside `captureAndUpload`
- [ ] Confirm a scheduled silent push actually wakes a backgrounded iPhone
- [x] Write encrypted upload body to file
- [x] Background URLSession bridge
- [x] Handle upload results on relaunch
- [x] "Back up now"
- [x] "Keep the app open" backup screen
- [x] Remove or wire up the unused `fetch` mode
- [ ] Spike PhotoKit background upload against Homebase

### Testing
- [x] Ledger and `PhotoBackupRun` tests
- [x] BLAKE3 and `uniqueId` tests on all four platforms
- [x] Gallery tests
- [ ] Android background tests
- [ ] iOS background tests
- [ ] One-week soak test on real phones

### v2
- [x] Measure BLAKE3 speed on real phones and replace the port with a fast implementation if needed (Android, native; `MEDIA_BENCHMARKS.md`)
- [ ] Resume huge videos mid-upload (client and odin-core)
- [x] Compression options (Standard, HD and Original, 2026-11-14)
- [ ] Storage management
- [ ] Consider how to handle edited photos
- [ ] Live Photo and motion photo playback (designed 2026-11-22: THUMBNAILS.md, "Live and motion photos")
- [ ] Reconsider how videos are stored, including rotated-video quality and offering the original file
- [x] Reconsider syncing the Photos drive to the device instead of querying the server (2026-11-23: mounted)

### Out of scope
- Standalone Photobase app and SDK split
- Unencrypted local copies, unencrypted server option
- Wider format support, including RAW
- Import from Google Takeout and iCloud
- Albums, search and map views
- Native rendering and fast-scrolling work
- Viewer upgrade and image editor
- ML
- Sharing and collaboration

---

## 12. Open questions

1. Could odin-core accept the iOS upload extension's raw-bytes request, with metadata sent
   separately? Answered by the Phase 4 spike.
2. Multiple devices per identity: do we track which device each file came from?
3. How does the server handle two phones creating the shared push schedule at the same time?

## 13. References

Apple
- Background tasks strategy: https://developer.apple.com/documentation/backgroundtasks/choosing-background-strategies-for-your-app
- BGProcessingTaskRequest: https://developer.apple.com/documentation/backgroundtasks/bgprocessingtaskrequest
- WWDC19 707 Advances in App Background Execution: https://developer.apple.com/videos/play/wwdc2019/707/
- WWDC20 10063 Background execution demystified (transcript): https://nonstrict.eu/wwdcindex/wwdc2020/10063/
- WWDC25 227 Finish tasks in the background: https://developer.apple.com/videos/play/wwdc2025/227/
- BGContinuedProcessingTask: https://developer.apple.com/documentation/backgroundtasks/performing-long-running-tasks-on-ios-and-ipados
- Background URLSession: https://developer.apple.com/documentation/foundation/downloading-files-in-the-background
- PHPersistentChangeToken: https://developer.apple.com/documentation/photos/phpersistentchangetoken
- WWDC22 Explore PhotoKit change history: https://developer.apple.com/videos/play/wwdc2022/10132
- PhotoKit background upload: https://developer.apple.com/documentation/photokit/uploading-asset-resources-in-the-background
- Silent push: https://developer.apple.com/documentation/usernotifications/pushing-background-updates-to-your-app
- Limited library: https://developer.apple.com/documentation/photokit/delivering-an-enhanced-privacy-experience-in-your-photos-app
- App Review Guidelines: https://developer.apple.com/app-store/review/guidelines/

Android
- WorkManager define work: https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work
- JobInfo.Builder (content triggers, user-initiated): https://developer.android.com/reference/android/app/job/JobInfo.Builder
- Data transfer options: https://developer.android.com/develop/background-work/background-tasks/data-transfer-options
- User-initiated data transfer: https://developer.android.com/develop/background-work/background-tasks/uidt
- FGS types / timeout: https://developer.android.com/develop/background-work/services/fgs/service-types , https://developer.android.com/develop/background-work/services/fgs/timeout
- Power limits by bucket: https://developer.android.com/topic/performance/power/power-details
- Doze & standby: https://developer.android.com/training/monitoring-device-state/doze-standby
- MediaStore generations: https://developer.android.com/reference/android/provider/MediaStore.MediaColumns#GENERATION_ADDED
- Partial photo access: https://developer.android.com/about/versions/14/changes/partial-photo-video-access
- https://dontkillmyapp.com/

Apps
- Immich mobile backup docs: https://docs.immich.app/features/mobile-backup
- Ente backup docs: https://ente.com/help/photos/features/backup-and-sync/
- Immich discussion on the PhotoKit extension: https://github.com/immich-app/immich/discussions/23245
- Google Photos iOS backup help: https://support.google.com/photos/answer/6193313?co=GENIE.Platform%3DiOS
- OneDrive mobile troubleshooting: https://support.microsoft.com/en-us/onedrive/troubleshoot-onedrive-mobile-app-problems
- Dropbox camera uploads: https://help.dropbox.com/create-upload/camera-uploads-overview

Unconfirmed (check before relying on): force-quit cancelling background URLSession transfers
(widely stated, not found in Apple's text); iOS 26 behaviour of location wake-ups after
force-quit; current Play policy wording for the battery-optimisation exemption.
