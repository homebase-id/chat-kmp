# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this
repository.

# How we work

## Discussions

If I push back and you still think you're right, hold the position and
explain why. Don't cave just because I disagreed. If I've actually
changed your mind with a real argument, say what specifically changed it.

## Issues

Read [`ISSUES.md`](ISSUES.md) before working on an issue or filing one: how to read one, what to write
on screen, how to weigh the options before following the fix an issue prescribes, how to stay with the
problem, how its PR starts, and how to file one.

## Opening a PR

One PR solves one problem. Unrelated fixes are separate PRs, however small; no "Small fixes: …"
grab-bags. If the title needs "and" or a list to say what the PR does, it is probably two PRs.
Two issues share a PR only when the same change fixes both.

### Simplify, then code review

Before opening a PR that changes real code, run both passes, always in this order, each started with exactly
this prompt (`<target>` is the branch, the PR or the commit range):

```
/simplify <target>. Follow SIMPLIFY.md.
/code-review high --max-findings 15 <target>. Check the diff against CODE_REVIEW.md.
```

Read [`SIMPLIFY.md`](SIMPLIFY.md) and [`CODE_REVIEW.md`](CODE_REVIEW.md) before their passes: what each
looks for, what it may fix, and its commit. Each pass ends in a commit of its own with its counts, even one
that changes nothing; the weekly team data reads them.

A PR changes real code when `scripts/pass-stats.py <base>...HEAD`, after `git fetch origin`, reports any
line added or removed; `<base>` is `origin/` and the PR's base branch: `origin/main`, or for a stacked PR
the branch below. Real code is source, build and config files, not docs, tests, translations, resources or
comments. A PR that changes none skips both passes, and its description says so in one line.

### Before handing it over

- **Platforms.** If the diff touches platform code, the description says which of the four
  platforms were verified and how (the `Verified` line below). CI alone covers JVM, plus
  iOS/WASM for `homebase-api` only.
- **Evidence.** A bug fix's description states what proved the root cause (log, trace, failing
  test), and for a platform-specific bug, whether the platform principles held.
- **Watch CI to green**, and read the silent-revert check's summary: it never fails the build,
  so its warnings are only seen if someone looks.
- **PR facts.** End the description with this block, one line each, before the attribution
  lines. The weekly team data reads it.

  ```
  Type: feature | fix | refactor | speed-up | docs | tests
  Part of: #<tracking issue>
  Fixes a problem from: #<merged PR>
  Verified: <per platform: device (which), simulator or emulator, desktop, web, or compiled only>
  ```

  Leave out `Part of` when there is no tracking issue, and `Fixes a problem from` unless the PR
  fixes something a merged PR got wrong. `Verified` names what actually ran: a UI change says
  whether it ran on a phone and on desktop.

### Stacked PRs

GitHub's native stacked pull requests: an ordered chain where each branch targets the branch
below it instead of `main`, so each layer is reviewed on its own diff and the stack merges
atomically. Driven by `gh extension install github/gh-stack` — run `gh stack --help`.

Use a stack only when:

- A single PR has grown too big to review in one sitting and splits cleanly into layers.
- The work spans `homebase-api` → `homebase-chat`/`homebase-common` → `homebase-core` and the
  upper layers can't compile without the lower ones.

Otherwise open one normal PR.

Rules:

- Bottom layers first: API/schema/instrumentation below, the feature that consumes them above.
- Every layer must be correct on its own — `main` stays green if the layers above never merge.
- If two layers can only be reviewed together, they're one PR.
- Work blocked on an undecided question is a separate issue, not a stack layer.
- CI must be green on every layer before merging — the stack merge is all-or-nothing.
- Branch names never contain `/` (this applies to every branch, stacked or not).

## Comments

Default to none: this codebase is over-commented. Don't write what the code already says, how it got here, how it was
tested, or issue and PR numbers; a clearer name beats a comment, and reasoning goes in the PR description. Do write a
**why** the code can't show (a landmine, an ordering constraint, a workaround for someone else's bug, a deliberate
simplification and its ceiling), as one terse line. A comment longer than the code it explains is deleted.

# Debugging & root cause

## Find the cause first

When you hit a freeze, ANR, crash, or unexplained behaviour, do not ship
a workaround that hides the symptom without identifying the cause first.
Capture concrete evidence — a stack trace, an ANR dump, a profiler
sample, a reproducible test — and prove what's broken before fixing it.
If you can't capture evidence, the fix is to install the instrumentation
that will (a watchdog, a logger, a tombstone reader, an `adb logcat`
capture) — not to patch around the symptom and move on.

## Symptom patches to avoid

- Wrapping a state read in `remember { }` because "without it the screen
  freezes" — the underlying read is doing something expensive or
  reactive on every recomposition; fix that, don't snapshot it.
- Adding `try { … } catch (_: Exception) { }` around code that's
  actually misbehaving, so the exception stops surfacing.
- Adding a `delay()`, an extra `LaunchedEffect`, or a manual redraw
  trigger to make a UI glitch "go away" without explaining why it
  helped.
- Reverting or hiding the feature that exposed the bug, when the bug
  itself is still there.

Each of these makes the bug invisible at the cost of leaving the cause
in place to resurface elsewhere later. If you find yourself reaching for
one of these patterns, stop and write down what you actually observed,
what you suspect, and what evidence you'd need to confirm — then go get
that evidence.

## Platform-specific bugs

When a bug shows up on only some platforms, check whether that code
follows the "Platform-specific code" principles below. If it doesn't, step back: the fix brings
the code in line with them, so the same bug can't be waiting on the other platforms. Do it in
the same PR, or as a linked issue when it's too big to hold the fix back.

## Logs and crash traces

Before reading one, from a phone, the desktop app or the web, read
[`DEBUGGING.md`](DEBUGGING.md): where each is, and how to get from a trace to a source line.

# The project

## Project Overview

Homebase Chat — a Kotlin Multiplatform (KMP) chat application targeting Android, iOS, Desktop (
macOS/Windows/Linux), and Web (partial). Built with Compose Multiplatform, using MVVM architecture
with Koin DI.

Before designing a change, read [`ARCHITECT.md`](ARCHITECT.md): where the apps are going, such as one startup path for all
platforms, and which of the pages below a design reads first.

## Module Architecture

```
homebase-api          — Core layer: HTTP client (Ktor), database (SQLDelight), crypto, sync engine
    ↑
homebase-common       — Shared UI components, theme, settings, notifications, permissions, image/audio utils
homebase-auth         — Authentication screens and logic
homebase-chat         — Chat features: conversations, messaging, groups, media, encryption services
    ↑
homebase-core         — App orchestration: navigation (AppNavHost), DI setup (Koin), top-level screens
    ↑
androidApp / desktopApp / iosApp  — Platform entry points
```

**Module namespace:** `id.homebase.*` — api, core, chat, feed (android app)

## KMP Source Set Convention

Each module follows the standard KMP layout:

- `src/commonMain/kotlin/` — Shared code (bulk of logic)
- `src/androidMain/kotlin/` — Android implementations (OkHttp, ExoPlayer, SQLCipher)
- `src/jvmMain/kotlin/` — Desktop implementations (VLC-J, JDBC SQLite)
- `src/nativeMain/kotlin/` — iOS implementations (Darwin networking, native SQLite); `appleMain`
  in some modules
- `src/wasmJsMain/kotlin/` — Web implementations (partial)
- Intermediate sets that share ONE implementation across targets: `skiaMain` (jvm + native +
  wasmJs; homebase-api images, homebase-common), `ffmpegMain` (jvm + wasmJs; homebase-api's
  ffmpeg layer, the only platforms that ship ffmpeg), `cameraStubMain` (jvm + wasmJs),
  `jvmAndNativeTest`

The flag `-Xexpect-actual-classes` is enabled.

## Key Technology Choices

- **DI:** Koin — all modules registered in `homebase-core/.../di/AppModule.kt`
- **Database:** SQLDelight (`OdinDatabase`) with SQLCipher encryption on Android, encrypted JDBC on
  Desktop
- **Networking:** Ktor client with platform-specific engines (OkHttp on Android and desktop, Darwin, Js)
- **Navigation:** Compose Navigation via `AppNavHost` in homebase-core
- **Serialization:** kotlinx.serialization (JSON)
- **Images:** Coil3
- **State:** ViewModels with StateFlow, separate `*UiState` data classes
- **Logging:** Kermit
- **Notifications:** KMPNotifier (cross-platform)

## Building, running and testing

Before building, running or testing anything, read [`BUILD.md`](BUILD.md): the commands per platform, the task names
that differ between library and app modules, the tests, CI, and the build configuration.

# Rules by topic

## Platform-specific code

We ship on four platforms: **iOS, Android, JVM (desktop) and WASM (web)**. Platform code is done
only when it behaves the same on all four.

- **One contract.** Each platform capability has one common interface whose KDoc states the
  behaviour all four must match, edge cases included. An `actual` without a written contract
  is a guess.
- **One implementation where possible.** Prefer a multiplatform library or a shared source set
  (okio, `skiaMain`); write per-platform code only for what is genuinely platform-specific.
  Never copy an `actual` from one platform to another.
- **Tested on the real platforms.** Contract tests run the real implementation, not a fake.
  CI runs `commonTest` on iOS and WASM for `homebase-api` only; elsewhere a green `jvmTest`
  proves nothing about iOS, Android or WASM.

## Performance

Before measuring or optimising anything (cold start, opening conversations,
sending, DB queries, indexes), read [`OPTIMIZE.md`](OPTIMIZE.md): how to run the DB benchmark,
the baselines, and what has already been tried. Record new results and failed ideas there. The Photos
database (gallery days, shelves, albums) has its own: [`PHOTOS_OPTIMIZE.md`](PHOTOS_OPTIMIZE.md).

## Images and thumbnails

Before changing how images are sized, scaled, encoded, picked for
display or stripped of metadata, read [`THUMBNAILS.md`](THUMBNAILS.md): the settings, the size
table, the rules and why, and the tests that pin them. Keep it true when the behaviour changes.
Anything with an image opens in one smooth transition, or you ask first: "Opening something with an
image" in THUMBNAILS.md.

## User uploads

Before changing how anything a user uploads is built or sent (payloads,
thumbnails, descriptor content, content type, file name, metadata, sealing), read
[`UPLOADS.md`](UPLOADS.md). The design keeps one of each:

- `UserUploadBuilder` (homebase-upload) builds every upload's payloads, thumbnails and descriptor
  content. Apps with their own transport (Photos, Filesync, WebDrop, contact and profile photos)
  follow its rules, listed in UPLOADS.md section 5.
- `ContentTypes.kt` (homebase-api) decides every content type, from bytes, platform type or name.
- `safeFileName` cleans every name written or sent; Filesync's own rule is the one exception.
- The upload providers seal descriptor content; nothing else does.
- The metadata scrubber strips per the app's `MetadataPolicy`, never by side effect.

**Stop and ask before writing code that goes against this or against `THUMBNAILS.md`**: a
second builder, detector, name rule or sealing step; an upload that bypasses the builder; a
format change the documents don't describe; a new entry on a guard's allowed list in
`ArchitectureTest` (homebase-common). Say which part of the design it breaks and why it seems
needed. If it's agreed, the document changes first, then the code. Never widen a guard to make
a test pass.

## UI

One UI for phones, tablets, desktop and web: Material 3 Expressive in the Homebase palette. Read first:

- [`UI_DESIGN.md`](UI_DESIGN.md) before designing a screen, or changing how one looks or adapts to a phone, tablet or
  desktop: which component a surface uses where (sheet, dialog, popover, pane), and how UI work is checked.
- [`UI_BEHAVIORS.md`](UI_BEHAVIORS.md) before anything that starts work, names a recipient or takes text: how a screen
  shows work in progress, blocks a second start, reports the outcome and says why an operation failed.
- [`SPECIAL_FIELDS.md`](SPECIAL_FIELDS.md) before a field, picker or viewer for a Homebase ID, phone number, email, time
  zone, emoji, person, avatar, image, video, timestamp or sign-in: each has a shared component.
- [`UI_CODE.md`](UI_CODE.md) before writing or changing UI code or strings, and before cutting or shortening text a user
  wrote, in any layer: the checklist, the Compose and Flow gotchas, and emoji-safe text.

## Adding an add-on app

A self-contained feature with its own icon in the bottom navigation bar follows the recipe in
[`ADDING_ADDON_APPS.md`](ADDING_ADDON_APPS.md).

## Adding a New Typed Message Kind

A new kind of chat message (poll, doodle, sticker) follows the recipe in
[`ADDING_TYPED_MESSAGE_KIND.md`](ADDING_TYPED_MESSAGE_KIND.md). Its descriptor never repeats what the file's envelope
already has: the message's id, its sender and its time.
