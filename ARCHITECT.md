# Architect: chat-kmp

What Michael has said about where the apps are going (2026-12-26, unless a line says otherwise). A design that goes
against one of these says so, and why. How the architect works is in `../ARCHITECT.md`, in the folder above the repos.

After the principles: the pages a design reads before it is written, and what the app's one-of-each rule asks of a
design.

## Principles

- **Starting in the background is the same on iOS and Android,** preferably 100%. A push or the system wakes the app,
  and it takes the same steps in the same order on both.
- **Opening in the foreground is the same on all platforms,** as far as possible: Android, iOS, desktop and web.
- **Listen first, then catch up** (2026-12-27). On a live connection, a drive sync catch-up runs only once the server has
  confirmed it is listening on that drive. The other way round, a file that arrives between the two is seen by neither.
  This goes for every new connection, and per app: Chat's drives are confirmed with the handshake, the other apps' drives
  by the server's answer to their apps being added. With no live connection, as in the background, the catch-up runs at
  once.
- **A start reads the disk only; sign-in fills the disk** (2026-12-31). An open or a background wake reads the token, the
  drive keys, the drive list, the own profile and the database from disk, mounts the drives and shows the app. It sends
  nothing and waits for nothing. Then it hands over to the network part, which begins with the socket (if there is a
  network). Only a missing token stops a start: that is a sign-in, which needs the network, and which stores the drive
  keys and then the drive list before the first start. Missing drive keys or a missing drive list never stop a start:
  keys only open what arrives from the server, and the network part brings both.
  The WASM app runs the same start. It is online only and its database is empty at every open, so each open first runs
  the step a sign-in runs.
  The own name the app shows comes from one reader, `OwnProfileReader` (homebase-api): the public name, from the Profile
  drive on the device, read again when that drive lands a change, and no request is made for it. The profile editors
  still read the server: they need fresh version tags to write. A device without the Contacts sign-in has no Profile
  drive files, so it shows the identity's domain.
  The own picture comes from the same reader, picked for the user's own screens: the "Only me" one, else one for all
  connections, else the public one, never one limited to a circle or to named people. Its bytes are fetched once and then
  kept in the image cache. Without one on the device, and always in the WASM app, it is the public image.

So a startup step goes in common code (`AppStartup` in homebase-core, `AuthConnectionCoordinator` in homebase-common).
A platform's own entry point holds only what that platform alone can do. A design that touches startup lists the steps
that differ per platform and why each has to, and doesn't add one when the same step would do everywhere.

One difference is agreed: the web app keeps its database in memory, so it starts with nothing and may load Chat its own
way (#3555).

- **The first rendering comes from the file header** (2026-12-31). An app designs its files so that everything a screen
  needs at once is in the header: the preview text and the tiny thumbnail. That is why a chat list, a community or a
  post list draws at once from one query, or from the local database. A payload is loaded when the user asks for it,
  by "more" or by opening the item. Something the first rendering needs is never put in a payload. The real image that
  replaces the tiny thumbnail is not such a request: it follows by itself. The rule for every app, with the header's
  limits, is in `../ARCHITECT.md`, "The first rendering comes from the file header".

## Who owns what

The rule is in `../ARCHITECT.md`, "Shared state has one owner" (2027-01-02). In the app one thing comes on top:
**nothing slow under a lock:** no network, no database read, no second lock.

Ask these, tell them what changed, and keep no copy of what they know:

| What | Its owner |
|---|---|
| Whether the socket to our server is open, and the socket itself | `AuthConnectionCoordinator.openOrCloseSocket`, by the one rule `shouldSocketBeOpen` |
| Which drives are on | `DriveSyncManager`. The socket subscribes to what is mounted there |
| The chat list | `ConversationListState` |
| The own name and picture | `OwnProfileReader` |

Why: six places used to open or close the socket, four of them without the lock, and a forgotten one kept reconnecting
in the background. With one owner the code got shorter. A list of drives kept beside `DriveSyncManager`'s own drifted
from it in one case after the other, until the list was gone.

A new owner goes into this table with the PR that adds it.

## The pages a design reads first

How the app is built is written per topic, and nothing loads these pages for you. Read the ones the change touches
before writing the design. The developer reads the same ones before building: `CLAUDE.md` names them under "Rules by
topic". What each means for a design:

| The change has | Read | The design then says |
|---|---|---|
| A screen, or a change to how one looks | [`UI_DESIGN.md`](UI_DESIGN.md) | Which shared surface each part uses (sheet, dialog, pane, menu, viewer: the table in section 3) and how it adapts on a phone, a tablet and the desktop. A layout follows the three gates (room for a dialog, room for two panes, pointer or touch), never the platform. |
| A field, picker or viewer for a value | [`SPECIAL_FIELDS.md`](SPECIAL_FIELDS.md) | The shared component for each: Homebase ID, phone, email, time zone, emoji, people and their names, avatars, images, video, timestamps, sign-in. |
| Something that starts work, names a recipient, can fail or takes text | [`UI_BEHAVIORS.md`](UI_BEHAVIORS.md) | What shows while it runs and when it ends. For a recipient: whether a pending one is queued or told to try again later. Each failure that can be foreseen, with its check and its words. |
| An upload, an image size or a thumbnail | [`UPLOADS.md`](UPLOADS.md), [`THUMBNAILS.md`](THUMBNAILS.md) | That it goes through the one builder and the size table, or which of their rules it changes. |
| Platform code | `CLAUDE.md`, "Platform-specific code" | The one contract all four platforms meet. |
| A new add-on app or kind of message | [`ADDING_ADDON_APPS.md`](ADDING_ADDON_APPS.md), [`ADDING_TYPED_MESSAGE_KIND.md`](ADDING_TYPED_MESSAGE_KIND.md) | Where it leaves the recipe, and why. |

[`UI_CODE.md`](UI_CODE.md) is the developer's checklist for writing UI code: a design decides nothing in it.

## One of each

The app keeps one component for each job, so every screen looks and behaves like the others. For a design:

- **It names what it reuses.** For each surface, field, picker and viewer: the shared component, by name.
- **A new one is a decision, and it is made in the design.** When no shared component fits, the design says which came
  closest, why it doesn't fit, and whether the new one replaces it or stands beside it. That goes under "Not decided"
  until it is agreed. The same holds for everything those pages say to stop and ask about: a second upload builder,
  detector, name rule or sealing step; a format the documents don't describe; a new entry on a guard's allowed list;
  something with an image that opens without the one transition.
- **The developer doesn't meet that choice while building.** One who does stops and reports: the design missed it, and
  the design changes first.
- **A known gap is no precedent.** `UI_DESIGN.md` lists the screens that still use a raw sheet or dialog. A design
  doesn't copy them, and says when it fixes one it touches.
- **The states are part of the screen.** A design lists what the user sees while it loads, when it is empty, when it
  fails (the words, and whether trying again can help) and while someone is pending.
- **What an issue names is the bar.** A placement or a reference app named in the issue decides pass or fail. Chat
  follows Signal, and Feed and other ported features follow the web client (`UI_DESIGN.md`, section 4): read the real
  component before describing what it does.

## Words

- **Drive sync catch-up:** one round that asks a drive for everything changed since the point it was last synced to. Not
  a "query batch catch-up": the query batch is the server call it uses.
- **Chat group status message catch-up:** at a first sign-in, fetching the status messages of chat groups (who was added,
  removed or renamed) since the starting point, so each group's members are right before the chat list opens. A chat group
  is not a circle: circles are the other kind of group.
