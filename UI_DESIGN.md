# UI design

How a screen should look and adapt on a phone, a tablet and the desktop, so every screen looks like it
came from the same app. How a screen behaves while the user works with it is
[`UI_BEHAVIORS.md`](UI_BEHAVIORS.md); which component to use for a value is
[`SPECIAL_FIELDS.md`](SPECIAL_FIELDS.md).

## 1. Design language

- **Material 3 Expressive on every new screen.** `HomebaseTheme` already wraps `MaterialExpressiveTheme`:
  take motion from `MaterialTheme.motionScheme`, shapes from `MaterialTheme.shapes`, and use the
  Expressive components (button groups, loading indicator, split buttons, FAB menu) where they fit.
  `LoginContent.kt` and `SharePickerScreen.kt` are the examples to copy. An existing screen moves to
  Expressive only when it's being redesigned, not as a side effect of a fix.
- **The Homebase palette everywhere, never the wallpaper's.** No dynamic colour (Material You), on
  Android 12+ either: iOS, desktop and web can't follow the wallpaper, and the app must look the same on
  all four. Colours come only from `MaterialTheme.colorScheme`, light and dark, with the one exception
  below.
- **White over a photo or video.** Text and icons drawn straight on a picture (a tile's video length,
  favourite heart and unpicked selection ring, a viewer's play button) are white on a dark scrim from
  `colorScheme.scrim` (a glow, a gradient or a dimmed disc), in both themes: the picture under them
  doesn't follow the theme. A control with a themed container of its own (a bar, a tonal button, a
  chip) and a picked state keep their colour roles. Photos follows this; the video tiles in chat,
  Moments and Vault don't yet. OpenStreetMap tiles stay light in both themes too: a route drawn on
  them keeps the light-theme inks (`MapTraceColorsOnTiles`) and a white casing.
- **The checklist in [`UI_CODE.md`](UI_CODE.md) applies to every screen** (auto-mirrored icons, `start`/`end`, colour roles,
  typography, `stringResource()`, content descriptions).
- **Motion on every new flow:** a screen that appears without a transition isn't finished.
- **Opening anything with an image** is one transition from what was tapped, with the image already
  shown: [`THUMBNAILS.md`](THUMBNAILS.md), "Opening something with an image".

## 2. Phone, tablet and desktop

Three questions decide the layout, and each has one answer. Never test the platform (`isDesktopOrWeb()`,
`isMobile()`, `isWasm()`) to choose a layout: a tablet is a touch device with a wide window, not a phone and
not a desktop.

| Question | Gate | Decides |
|---|---|---|
| Is there room for a dialog? | `AdaptiveSheet`'s own check, 600dp and up | A sheet becomes a centred dialog (portrait iPad, small desktop window) |
| Is there room for two panes? | `isExpandedLayout()`, 840dp wide and at least 480dp tall | Navigation rail with list and detail, or bottom bar with one pane; a landscape phone is wide but short, so it keeps the bottom bar |
| Is the main input a pointer? | `usesPointerUx()`, `supportsHoverActions()`, `supportsTouchGestures()` | Hover icons and right-click, or long-press and swipe; a hybrid device gets both |

Read the gates live, never inside `remember { }`: a rotated phone kept showing wide dialogs (#1890), and a
window resized across a gate must follow it.

## 3. Which component, where

Use the shared component in the first column; never a raw `ModalBottomSheet` or `Dialog` for these.

| Surface | Use | Phone | Tablet / iPad | Desktop / web |
|---|---|---|---|---|
| A form, editor or picker opened over a screen (edit contact, create circle, choose cards, share target, recipients, forward, reactions list) | `AdaptiveSheet` | Bottom sheet | Dialog from 600dp | Dialog (max 520 × 680dp) |
| The same, when closing it would lose typed work (event, poll, Groodle composers) | `GuardedComposerSheet` | Sheet, asks before discarding | Dialog | Dialog |
| A full flow with its own screen (new post, settings, new group, conversation and group settings, contact detail) | `paneDestination` | Full-screen route | Floating dialog from 840dp* | Floating dialog from 840dp, full window below |
| Actions on an item (message, conversation, comment, photo) | The item's menu popup, opened by `supportsTouchGestures()` and `onSecondaryPress` | Long-press | Long-press | Hover icons and right-click open the same menu |
| An overflow menu (⋮) | `DropdownMenu` | Same everywhere | | |
| Emoji and attachment pickers in the composer | `usesComposerPopovers()` | Docked under the composer | Docked (touch) | Popover anchored to its button |
| A confirmation | `ConfirmDialog` / `DiscardChangesDialog` / `AlertDialog` | Same everywhere | | |
| Photo and video viewer, attachment editor | `ViewerHost` where the viewer replaces the screen and a tile flies into it; `SharedMediaOverlay` where it is drawn over a screen that stays | The whole window, over every pane: never inside a pane (#2717) | | |
| Date and time | M3 `DatePickerDialog` / `TimePicker` | Same everywhere | | |
| A short message after an action | `SnackbarHost`; `SnackbarAboveInput` in a chat | Same everywhere | | |
| A suggestion the owner can act on or put off (update the app, run the data upgrade, turn on your public page) | `FloatingNudgeCard`; `NudgeSnooze` for one an identity puts off for a week | Under a tab's content, never over it; never under an open conversation | Same | Same, centred, at most 480dp wide |

\* `paneDestination` still gates on `isDesktopOrWeb()`, so tablets get the full-screen route (#2631).
Follow the table when fixing it.

**Known gaps** (fix them when you touch the screen; don't copy them):
- Raw `ModalBottomSheet`s with no wide branch, most visibly chat's reactions list and forward sheet, and
  the Moments recipient sheet. Find them with `git grep -n "ModalBottomSheet("`.
- Detail popups that are raw `Dialog`s (event, poll, Groodle, contact card), and hand-rolled confirmations
  in the conversation list and group settings.
- Layout chosen by platform instead of a gate (#1320); crossing 840dp rebuilds the pane and drops its dialog (#2645); two snackbar mechanisms in chat (#2544).

**Other rules:**
- Text and forms don't stretch across a wide pane. Cap reading width and centre it, as the feed
  (`FeedContentMaxWidth`) and the post composer (`ComposerMaxWidth`) do.
- A picker whose point is watching something else change (the card's own colours) never covers it. On a
  phone it is a scrim-free sheet; wider, it takes the place of the options panel, which may shrink the
  preview above it but never hides it.
- A dialog's branch animates in too (#1730). A sheet that's still working can't be dismissed: use
  `AdaptiveSheet`'s `dismissible`.

## 4. Matching the references

- **When an issue names a placement or a reference app, it is the pass/fail bar:** position,
  alignment, colour emphasis, full screen or in-pane, and motion. Review against the issue text, not
  just "it works".
- **Chat follows Signal.** Read its real component before describing what Signal does:
  [signalapp/Signal-Android](https://github.com/signalapp/Signal-Android) (the chat list FABs, for
  example, are `app/src/main/java/org/thoughtcrime/securesms/main/MainFloatingActionButtons.kt`).
  Clone it locally if you'll read a lot of it.
- **Feed and other ported features follow the web client** (dotyoucore-js,
  `packages/common/common-app/src/socialFeed/...`): the same icons, order and left/right placement.

## 5. How UI work is done

- **Polish stays in scope.** Fix the issue's own UI inside the existing layout. Never move, hide or
  restyle something the issue doesn't name, and never ask for alternative layouts. Compare before (main)
  and after shots; anything moved or removed that the issue didn't ask for is a blocker.
- **After one rejected visual fix, show the look before building again.** A render or mock of the
  exact approach, with its limits, and a yes from the owner.
- **A UI feature is done when its entry point works on a real device** with realistic data, not when
  its unit tests pass. A cosmetic change only needs a compile.
- **Desktop UI is checked live by the owner** on a packaged build (`createDistributable`), one instance
  at a time.
- **Screenshots stay out of PRs**: they show real people's data. Describe what was checked in a table.
