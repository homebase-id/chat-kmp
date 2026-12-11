# Photos performance: how we measure, what we found, what we tried

The record of performance work on the Photos database: the gallery's day queries, the shelves (library, archive,
bin) and albums. Every entry has a date, the platform and numbers. Record failed ideas too: knowing why something
didn't help is worth as much as a win. Chat and image work is in [`OPTIMIZE.md`](OPTIMIZE.md); thumbnails in
[`THUMBNAILS.md`](THUMBNAILS.md).

## How to measure

### PhotoGridDbBench on an Android phone

`PhotoGridDbBench` (homebase-api androidDeviceTest) builds a 40K-photo library plus 50K chat rows in a
SQLCipher database through the production upsert path, then times the queries a Photos grid needs: photos per
day, a photo count, and a page of headers near a date, each through `SqlDriver.executeQuery` with a fixed
identifier (prepared once, as SQLDelight's generated queries are), against today's `QueryBatch` page. The
database is kept between runs (about 3 minutes to build on a Pixel 5); `-e photoGridRebuild true` builds it again.

```bash
./gradlew :homebase-api:assembleAndroidDeviceTest
adb install -r -t homebase-api/build/outputs/apk/androidTest/homebase-api-androidTest.apk
adb shell am instrument -w -r -e class id.homebase.api.sync.database.PhotoGridDbBench -e photoGridBench true \
  id.homebase.api.test/androidx.test.runner.AndroidJUnitRunner
adb shell cat /sdcard/Android/data/id.homebase.api.test/cache/photo-grid-bench.txt
```

The album benches run on the same database and leave it as they found it (they drop their tags and any index they
built):

```bash
# Tag counts and indexes: typical, one big album, heavy (runs longer than adb's patience: use -r and read the file)
adb shell am instrument -w -r -e class id.homebase.api.sync.database.PhotoGridDbBench#measureAlbums -e photoAlbumsBench true \
  id.homebase.api.test/androidx.test.runner.AndroidJUnitRunner
adb shell cat /sdcard/Android/data/id.homebase.api.test/cache/photo-albums-bench.txt

# Query shapes on the heavy set, with and without extra indexes
adb shell am instrument -w -r -e class id.homebase.api.sync.database.PhotoGridDbBench#measureAlbumQueries -e photoAlbumQueriesBench true \
  id.homebase.api.test/androidx.test.runner.AndroidJUnitRunner
adb shell cat /sdcard/Android/data/id.homebase.api.test/cache/photo-album-queries-bench.txt

# The shipped album queries (PhotoDays) against the tag-first shape, no new index; add -e photoAlbumCoversOnly true for covers alone
adb shell am instrument -w -r -e class id.homebase.api.sync.database.PhotoGridDbBench#measureAlbumRowIds -e photoAlbumRowIdsBench true \
  id.homebase.api.test/androidx.test.runner.AndroidJUnitRunner
adb shell cat /sdcard/Android/data/id.homebase.api.test/cache/photo-album-rowids-bench.txt
```

Tag sets: favorites take every n-th row by `rowId` (rows went in shuffled, so they spread over the years); a trip
is a run of consecutive photos by `userDate`; the big album is 10,000 rows by `rowId`. The heavy set is 5,000
favorites, 50 trips of 400 and an album of 10,000: 35,000 tag rows on 40,000 photos.

## Baselines

### 2026-11-23, Photos grid database (PhotoGridDbBench), Pixel 5 (Android 14), synthetic 40K photos

40,000 photos on 2,519 days over 10 years, bursty, headers averaging 2,760 characters of JSON (four thumbnails,
the tiny, 8% Live photos, 10% videos), plus 50,000 chat rows: 323 MB. Medians of 15; Europe/Copenhagen.

| Query | Existing indexes | With a Photos index `(identityId,driveId,fileType,fileState,userDate DESC,rowId)` |
|---|---|---|
| Photos per day, `GROUP BY date(userDate/1000,'unixepoch','localtime')` | 58.7 ms | 59.0 ms |
| The same, first query on a fresh connection | 305 ms | 61 ms (run second, so not cold) |
| Photos per day, dates from SQL, grouped with kotlinx-datetime | | 1,101 ms |
| Photo count | 18.2 ms | 18.1 ms |
| 100 headers near 7 years back, fixed SQL | 6.0 ms | 1.8 ms |
| 30 headers (one screen), fixed SQL | | 0.7 ms |
| Parse 100 headers into `HomebaseFile` | | 33.7 ms |
| 100 headers + parse, fixed SQL | | 35.8 ms |
| 100 headers through `QueryBatch` (today's gallery), which parses them | 43.1 ms (p90 182) | |

- **The table is enough.** Counting per day uses `Idx3` already as a covering index; the Photos index only
  speeds up the header page (6.0 → 1.8 ms).
- **The day list is small:** 2,519 days as two `IntArray`s is 19 KB, so it can be held in memory once the
  gallery has opened.
- **Group in SQL, not in Kotlin:** kotlinx-datetime's `toLocalDateTime` over 40K dates took 1.1 s, against
  59 ms for SQLite's `localtime`, and the two agreed on every day.
- **Parsing is the cost of a page, not SQL:** 34 ms of a 36 ms page. A grid reading only what a tile needs
  would make it cheaper.
- Not measured: a truly cold read (the OS page cache can't be dropped without root), so the 305 ms first query
  includes an unknown share of connection setup.

### 2026-11-24, the shipped day queries (PhotoGridDbBench), same phone and library

`PhotoDays.sq` runs on today's indexes. The bench now also times it, and checks it counts the same days as its own
SQL. Medians of 15, after the phone cooled (thermal status 0).

| Query | Existing indexes |
|---|---|
| All days, `PhotoDays.dayCounts` (shipped) | 65.1 ms |
| All days, the bench's own SQL, same run | 62.6 ms |
| First day counts on a fresh connection | 80.2 ms |
| One day, `PhotoDays.dayOf`, the median day (7 photos) | 2.4 ms |
| One day, `PhotoDays.dayOf`, the busiest day (1,813 photos) | 42.0 ms |

- **A day's count costs about 23 µs per photo on it:** the range on `userDate` comes from `Idx2`, but each row is
  read for its `fileType` and `fileState`. A Photos index would make it covering; at these numbers it isn't needed,
  because `PhotoDayIndex` counts a day only while the gallery is open, once per day per batch of arriving photos,
  off the main thread.
- **The 305 ms first query of 2026-11-23 was the OS cache:** 80 ms this time without the Photos index.
- **Unexplained:** parsing 100 headers took 61 ms in both runs today against 34 ms on 2026-11-23, and the
  `QueryBatch` page 114 ms against 43 ms, on a cool phone. The SQL parts didn't change.
- **One day's count by `dayCounts`' own day expression** (`photosOnDay`, over a UTC range with a spare day each
  side), replacing local midnights from `strftime(…, 'utc')`, which SQLite's guessed summer time made disagree with
  the day counts before 1970 in some zones (Pacific/Kiritimati): median day 3.8 ms (was 2.7), busiest 46.5 ms (was
  42.8). A photo's day alone (`dayNumberOf`, no table) is 2.2 ms through the read lane.
- **Leaving out photos SQLite has no date for** (a `userDate` outside the years 0 to 9999, which `date()` turns into
  NULL), measured on all days:
  - `HAVING day IS NOT NULL`: 82.0 ms.
  - `AND userDate BETWEEN …`: 924 ms. SQLite switches to `Idx2` for the range, which doesn't cover `fileType` and
    `fileState`, so it reads all 40,000 rows.
  - `AND +userDate BETWEEN …` (shipped): 64.8 ms. The `+` stops SQLite using an index for that term, so it stays on
    the covering index.

### 2026-11-24, the library and the bin (PhotoGridDbBench), same phone and library

The bin is a photo with `archivalStatus = 2`, so every day query also filters on `archivalStatus` (0 for the library).
`Idx3` doesn't hold that column, so the filter took SQLite off its covering index. Medians of 15, thermal status 0.

| Query | Before | Filtered, today's indexes | Filtered, with `IdxPhotoShelf` (shipped) |
|---|---|---|---|
| All days, library | 62.6 ms | 937 ms | 63.4 ms |
| All days, bin (empty) | | 855 ms | 4.1 ms |
| One day, busiest day (1,813 photos) | 47.4 ms | | 8.5 ms |
| One day, median day | 3.9 ms | | 4.5 ms |
| Building the index, once per install | | | 1,488 ms |

- **`IdxPhotoShelf(identityId, driveId, archivalStatus, fileState, userDate) WHERE fileType = 7201 AND
  fileSystemType = 0`:** photos only, so chat writes don't keep it. A query uses a partial index only when it names
  the same terms itself, so the photo queries say `fileType = 7201` rather than taking it as a parameter.
- **No version bump:** `Schema.create` runs every `CREATE INDEX IF NOT EXISTS` on each open, so an installed app
  builds it at its first start with this version: 1.5 s on this 562 MB database, inside the database open at
  startup. A device with no photos still reads the table, but builds an empty index.

### 2026-12-09, a third band: copies from an app (JVM query plans only)

Copies from an app add 20-22 (`PhotobaseProtocol.FromAppStatus`), so the archive and the bin read three
statuses and an album six. `PhotoDaysWrapperTest` now pins both: three statuses keep `IdxPhotoShelf` on every
shelf query, and six give the tagged queries the same plans as two. No new index; not measured on a phone.

### 2026-12-08, the archive and the bin hold two statuses (JVM query plans only)

A photo from a phone app folder has its shelf's status plus 10 (`PhotobaseProtocol.PhoneFolderStatus`): 10 in its
folder, 11 archived, 12 binned. So the archive and the bin read `archivalStatus IN (1, 11)` and `IN (2, 12)`; the
library still reads one status, which SQLite treats as `=`, so its plans are unchanged.

- **With two statuses SQLite left `IdxPhotoShelf`** for one day's count and a page (`Idx2`, the page's whole date
  range, library photos too) and for the bin's headers (`Idx3`, every active photo: Empty bin would read the whole
  library). `photosOnDay`, `photosOnDays` and `headersOnShelf` say `INDEXED BY IdxPhotoShelf`; the day counts kept it
  on their own. `PhotoDaysWrapperTest.aShelfOfTwoStatusesHoldsBothAndReadsAsAShelfOfOneDoes` pins the plans.
- **Not measured on a phone** (PhotoGridDbBench): the archive and the bin are small; the library's queries are as
  before.

### 2026-11-25, albums: what a tag costs, and indexes (measureAlbums), same phone and library

Albums and Favorites are local tags (`DriveLocalTagIndex`, only `UNIQUE(identityId, driveId, fileId, tagId)`). The
shipped reads started from the tag rows (`CROSS JOIN`) and looked each photo up by `fileId`. Medians of 15.

| Read | Typical (1,500 tag rows) | One big album (13,000) | Heavy (35,000) |
|---|---|---|---|
| Library covers, all albums | 52 ms | 523 ms | 1,316 ms |
| The same with a tag-first index `(identityId, driveId, tagId, fileId)` | 47 ms | 287 ms | 1,043 ms |
| Favorites' day counts (500 / 2,000 / 5,000 photos) | 27 ms | 74 ms | 156 ms |
| A trip's day counts (100 / 100 / 400 photos) | 5 ms | 16 ms | 40 ms |
| The big album's day counts (10,000 photos) | | 270 ms | 255 ms |
| Building the tag-first index | 50 ms | 200 ms | 121 ms |

- **About 25 µs per tagged photo per read**, whatever the album: the cost is reaching each photo, not the tag
  scan. The tag-first index saves the scan of the drive's other tag rows (25 ms at 35,000) and little else.
- **A covering photo-id index** `(identityId, driveId, fileId, fileState, archivalStatus, userDate)`: SQLite used
  it and nothing got faster (Library 286 vs 287 ms); 1.8–2.6 s to build. With it, one Favorites page took 95 s:
  the planner walked it the wrong way. Dropped.
- **Cold first covers** (fresh connection): 191 ms → 73 ms typical with the tag index, 5.6 s → 1.5 s heavy; the
  OS page cache makes these unreliable run to run.

### 2026-11-26, albums: query shapes (measureAlbumQueries, measureAlbumRowIds), heavy set, SQLite 3.51.2

| Read | Tag rows first (before) | Shipped: shelf index first, the album as rowIds |
|---|---|---|
| Big album (10,000): day counts | 285 ms | 97 ms |
| Big album: a page of 19 days | 253 ms | 59 ms |
| Big album: one day's count | 252 ms | 68 ms |
| Favorites (5,000): day counts | 158 ms | 75 ms |
| Favorites: a page of 39 days | 144 ms | 51 ms |
| Favorites: one day's count | 142 ms | 54 ms |
| Trip (400): day counts | 38 ms | 48 ms |
| Trip: a page of 11 days | 40 ms | 37 ms |
| Trip: one day's count | 38 ms | 34 ms |
| Library covers, 51 albums | 1,314 ms | unchanged |

Shipped (`PhotoDays.sq`, "this build" lines): the tag's rows join the `fileId` unique index to give rowIds
without reading a photo (42 ms for 10,000, 26 ms for 400, most of it scanning the drive's 35,000 tag rows), then
the shelf index (`IdxPhotoShelf`, or `Idx2` for a page's date range) walks the photos and keeps the album's
(`+m.rowId IN (...)`), checking the rowId before reading the row. Only the album's photos on the shown days are
read. Through `PhotoDays` it costs 4–7 ms over the raw SQL.

- **Why it's faster:** the old shape read every tagged photo's row (about 20 µs each in a 570 MB SQLCipher
  database); counting the tag rows through the `fileId` index alone took 42 ms against 247 ms with the photo
  filters. The new one reads a row only for a photo it returns.
- **Small albums lose a little** (trip day counts 38 → 48 ms): the shelf walk is about 45 ms whatever the album,
  and it grows with the library: about 1.1 µs per photo, so near 225 ms for a 10-photo album in a 200,000-photo
  library (extrapolated, not measured), where the tag-first shape cost a few ms. Accepted for now (2026-11-26); if
  it bites, pick the shape by the album's size, or build the tag-first index.
- **With two new indexes** (`IdxPhotoShelf` + `fileId`, 1.5 s to build; tag-first, 0.12 s) the same shape was
  faster still: big album day counts 62 ms, pages 6.5 ms, Favorites 50 ms. Not built: no new index was the brief.

### 2026-11-29, the backup ledger's status counts, Pixel 5 (Android 14), 40,000-photo ledger

The backup status refreshes at most once a second while someone watches it, and once per run. Each refresh used three
whole-table aggregates over `DeviceBackupAsset` (`countByState`, `bytesByState`, `unknownSizeByState`). `SUM(size)`
fetched every row, because the only state index was `(state, nextAttemptAt)`.

| | Before | After: one `statusByState` over `idx_device_backup_state_size (state, size)` |
|---|---|---|
| Pixel 5, a status refresh (`SlowDbRead`, which logs reads over 50 ms) | `bytesByState` 120–580 ms, plus `unknownSizeByState` about 110 ms, about every 1.5 s | 3 reads over 50 ms in two minutes (59–68 ms); the rest under 50 ms |
| JVM, 40,000 rows, median of 15 (`DeviceBackupStatusQueryBench`, `DB_BENCH=1`) | 18.8 ms for the three | 3.3 ms |
| Pixel 5, first database open after the update (the index is built) | 83–216 ms, usually 90–150 | 402 ms, once |

`DeviceBackupStatusQueryTest` (commonTest, so iOS runs it too) pins the covering-index plan and the same numbers as
the three queries.

Not tried:
- **One index `(state, nextAttemptAt, size)` in place of the two.** `CREATE INDEX IF NOT EXISTS` leaves an existing
  `idx_device_backup_due` as it is, so phones that have it would need a drop-and-rebuild migration. The second
  index costs a few seconds of writes over a 40,000-photo run.
- **Running totals kept as rows change state.** Ten statements change `state` or `size`, four of them bulk updates,
  so it needs triggers and a backfill. Totals can drift, and only a recount repairs them. An index-only scan of
  40,000 entries is a few milliseconds.

**2026-12-08, added to that refresh: when waiting photos are tried again.** Not measured on a phone; `nextRetry`'s
plan is pinned, `anyDue`'s is not. While anything is due, `anyDue` ends at the first row a run would take. Only when
everything waits does `nextRetry` run, once per pending state: with `state = ?` the order comes from
`idx_device_backup_due` and the read stops at the first row a run would take
(`theNextRetryIsReadInTheDueIndexsOrderWithoutASort`). Both read past videos over the run's limit, row by row, to get
there. Asked as `state IN (New, Hashed)` in one query, `nextRetry` sorts every waiting row, 40,000 of them when a
whole library has failed once.

### 2026-12-02, Recently added (PhotoAddedSinceBench, JVM, in-memory SQLite 3.51.2), synthetic 40K photos

Recently added is the library's photos with `created` (when the file reached the Homebase) in the past day, on the
local days they were added and newest added first, so a drop of old photos sits above the morning's backup.
`PhotoDaysWrapperTest` pins the plans on JVM and iOS: counts, a day and a page all search `Idx0DriveMainIndex
(identityId, driveId, fileSystemType, created>?)`, and a page comes in `created` order off the index, with no sort.
`+fileState` and `+archivalStatus` keep them off `IdxPhotoShelf`, which has no `created`. No new index.
2,700-character headers; medians of 15; `DB_BENCH=1`.

| Query | 500 added | 10,000 added |
|---|---|---|
| Library day counts (for scale) | 15.6 ms | 15.8 ms |
| Day counts, shipped (Idx0's created range) | 0.37 ms | 7.7 ms |
| Day counts through IdxPhotoShelf | 23.4 ms | 40.9 ms |
| One added day's count (Idx0) | 0.29 ms | 3.7 ms |
| One added day's headers, newest added first (Idx0) | 0.56 ms | 9.3 ms |
| The library's headers for a day, for scale | 0.33 ms | 4.6 ms |

- **Everything by `created`:** the gallery is only the past day's arrivals, so Idx0's range reads exactly its own
  photos; the shelf index would read every library row for `created`.
- **The cost grows with the gallery:** the gallery spans about two local days, so a day's count or page reads every
  photo added since the cutoff, not only that day's: 3.7 ms for a day's count at 10,000 added on the JVM. During a
  big first backup the day index counts a day every 2 s; at about 20 µs a row on a phone that is near 400 ms per count
  at 20,000 added (extrapolated, not measured). Not built: a covering photo index on `created`
  (`identityId, driveId, archivalStatus, fileState, created`), which would read index entries only; measure on a phone
  during a large backup before adding one.
- **Recounts:** the cutoff moves to the start of each minute; while the gallery or the Albums screen is watched, its
  day index counts again once a minute (one count above) and re-reads days only if the counts changed.

### 2026-12-08, iPhone backup: which albums each photo is in (IosDeviceChangeSource), simulator and iPhone 15

Phone folders on iPhone need each asset's albums on every pass. PhotoKit has no asset-to-album index, so
`albumsByAsset` reads each messenger album's members once per pass (`fetchAssetsInAssetCollection`, one `PHAsset`
per member) and maps asset id to albums. The table below read every user album; only messenger albums (WhatsApp,
Telegram, ...) are read now, so it is an upper bound. It runs only when a pass lists assets (lazy: an empty change-token pass
skips it), not with albums chosen by id (those are tagged from the chosen albums already read). Each pass logs
`album members: N albums, M members in T ms`.

| Device, Debug build | Members | Album read | Scan stage of that pass |
|---|---|---|---|
| iPhone 18 Pro simulator (iOS 27.0, M1 Pro Mac), 14 photos, 2 albums | 4 | 8 ms | 18 ms (full listing) |
| Same, 6,014 photos, 22 albums | 4,007 | 129 ms | 2,375 ms (6,000 new on the change path) |
| Same, 20,014 photos, 22 albums | 13,327 | 367 ms | 4,435 ms (14,000 new on the change path) |
| iPhone 15 (iOS 27.2.1), the owner's library (size not logged), 15 albums | 70 | 293 ms | 743 ms (first full listing) |

On the simulator that is about 27 µs a member, about a tenth of the scan it runs in. On the phone the read is mostly
fixed cost (15 album fetches for 70 members). The simulator's photos were made by a seeding app (a third in no album,
the rest spread over 20 albums), dated 2020 and skipped by "Only new items from now", so nothing uploaded.

Not tried:
- **Asking per asset on small deltas** (`fetchAssetCollectionsContainingAsset`): a second code path. Worth it
  only if a phone's log shows the read as a real part of a short background run.
- **Caching the map across passes**: album membership changes are album changes, not asset changes, and a stale
  map would route photos wrongly.

### Tried for albums, and why not

| Idea | Result |
|---|---|
| Tag ids first, then `fileId IN (500 ids)` per statement, merged in Kotlin | 17.6 s big album, 0.9 s trip: SQLite picks the shelf index for each chunk and walks the whole library |
| Shelf first, `m.fileId IN (tag subquery)` without a covering index | 926 ms: reads every photo's row for its `fileId` |
| A page: shelf first, `EXISTS` on the tag per photo | 19.6 ms big, 2.3 ms trip, but it reads every library photo in the window: a sparse album's page can span the whole library (estimated near the 926 ms full read; not measured) |
| Day counts by the album's rows in rowId order (`m.rowId IN` as the driver) | SQLite plans it as shelf first anyway: same time |
| Covers: shelf first, then each photo's tags | about 600 s |
| Covers: counts and newest date first, then one header per album | 1,083 ms, no better |
| Covers: the album rowIds `AS MATERIALIZED`, shelf first | 95 s: SQLite scans the materialized list per photo, with no automatic index |
| Covers: rowIds and shelf dates read separately, counted in Kotlin | 576 ms heavy, 2.3× faster, but it reads all 40,000 library dates whatever the albums, so a typical library would likely lose its 52 ms (not measured). Not shipped |
| A 64 MB page cache (`PRAGMA cache_size`) for the big album's day counts | 264 ms vs 259 ms at 2 MB: the cost isn't page misses |

- **Covers stay as they were:** 52 ms typical, 1.3 s at 35,000 tag rows. A fast heavy case needs either an index
  or counts kept per album as tags change.
