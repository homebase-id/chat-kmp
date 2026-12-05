# Plan: one key per app, one sign-in for all of them

**Status:** Possible plan, for discussion with Todd before odin-core work is cut. Decisions so far: Michael, 2026-12-03.
**Spans:** odin-core (YouAuth, app registration, notifications), odin-js (the consent page), chat-kmp (the base app).
**Sources:**
- odin-core main 3d47dfc80;
- a read-only audit of chat-kmp's code, 2026-12-03. Server claims marked *(verify on main)* were read from an older checkout.

## 1. Why

The Homebase app (chat-kmp, "the base app") works as several Homebase apps, but today it signs in as one: the chat app. That app holds app permissions on almost every drive: Contacts, Profile, Feed, Vault, Email, Location, WebDrop, Filesync, Photos. So:
- **A leaked chat token opens everything,** the vault and the mailbox included.
- **Each feature asks for its own owner-console trip.** There are eleven separate ones today: Chat/Contacts/Profile, Stickers, Feed, Moments, Vault, Circles, Email, Location, WebDrop, and the Filesync and Photos installs.
- **An app can't heal the drive permissions of a drive it doesn't own.**

The plan:
- **Every app signs in with its own key and reaches only its own drives.**
- **One browser trip gets every key.**
- **The base app moves data between apps itself.**

## 2. Terms

- **App permissions** are what an app itself may do: its access to drives, and permission keys such as ReadConnections. Only the owner expands them, in the browser.
- **Drive permissions** are who may use a drive an app owns: the circles granted on it, and its settings such as anonymous reads. The owning app changes these with its own key, with no popup.
- **A drive grant** is a grant on an actual drive. Never use the term for an app's own access; that is an app permission.
- **System apps** are part of Homebase itself. odin-core defines them in code, and an identity always has them.
- **Pre-installed apps** are installed when an identity is created, from the hosting provider's Odin configuration. They are the provider's choice, more like the hosting provider's bloatware than part of Homebase, and they're ordinary apps otherwise: the owner may remove them. *(Michael, 2026-12-03; preferably in Odin config.)*
- **The base app** is chat-kmp: one client that holds every app's key.

## 3. The apps and their declarations

Each app has its own app id and key. **Feed is its own app:** anyone could build a richer feed, blog or social app on the Feed app and its drives.

| App | System or pre-installed | Drives (all owned by the app unless noted) | Permission keys |
|---|---|---|---|
| **Chat** | *open point 1* | Chat R/W/React; Stickers R/W | UseTransitWrite (sends, calls, live relay), UseTransitRead, SendPushNotifications, SendIntroductions, ReadConnections, ReadConnectionRequests |
| **Contacts** | system | Contacts R/W; Profile R/W, with Read carrying the storage key | ManageContacts (160), ReadConnections, ReadConnectionRequests, ReadCircleMembers, ManageProfile, UseTransitRead |
| **Feed** | *open point 1* | Feed R/W/React; Public Posts R/W/React/Comment; every channel drive it creates; Stickers R/W (comments, owned by Chat) | ManageFeed, ReadWhoIFollow, ReadMyFollowers, UseTransitWrite, UseTransitRead, PublishStaticContent, ReadCircleMembers |
| **Drive** (Filesync) | pre-installed | Filesync R/W/React/Comment | ReadConnections, ReadCircleMembers, UseTransitRead, UseTransitWrite |
| **Photos** (Photobase) | pre-installed | Photos R/W/React/Comment | UseTransitWrite, UseTransitRead, SendPushNotifications, ReadConnections, ReadCircleMembers |
| **Location** | *open point 1* | Location R/W | UseTransitRead |
| **Vault** | *open point 1* | Vault R/W | none |
| **Email** | *open point 1* | Email R/W | none |
| **WebDrop** | *open point 1* | WebDrop R/W (anonymous reads) | none |

How to read the table:
- **When unsure, declare it.** A missing key costs every identity a second trip; an extra one costs nothing. That's why ReadConnectionRequests (Chat), PublishStaticContent and ReadCircleMembers (Feed) and ReadConnections and ReadCircleMembers (Photos) are in.
- **Stickers are the one shared drive:** "easy, not sensitive". Every app that uses stickers (Chat and Feed) has R/W on them directly.
- **Moments is being retired.** It gets no key, and the chat app's access to the Moments drive goes with the feature.
- **Photos is Photobase** (`704334ed…`, drive `e3e5d4ed…`). odin-core's PhotoAppId (`32f0bdbf…`) and PhotoLibraryDrive belong to the old photo app, which is being retired (#2136).
- **Feed's channels:** the Feed app creates them itself with its own key (`app-drive-management/create`, #2248). A new channel needs no owner trip.

### Share, don't grant

Apart from Stickers, no app holds an app permission on another app's drive. Data that crosses apps goes through the base app, which holds every key:
- **A Drive file sent to a chat:** the Drive app shares the file with its own key and its own sharing circles, and the chat app sends a message that links to it (the FileShare kind). Chat gets no access to Drive.
- **A photo from the library sent to a chat:** read with the Photos key, sent as a copy with the chat key.
- **People in a picker:** read with the Contacts key.
- **Saving to the Vault from a chat, or sending from the Vault to WebDrop:** read with one key, written with the other.

### Cross-app needs that moving data doesn't solve

1. **Calls and live location stay on the Chat key.** The server delivers live relay only to the recipient's sockets of the same app (`LiveRelayService`, `AppNotificationDispatcher` *(verify on main)*). Moving it would break it with every client that isn't updated. It needs no drive access, only Chat's transit keys.
2. **Contact data stored under Chat.** The per-contact app-data slot (`/contacts/{id}/app-data`) is keyed by the calling app, and the iCanLocate flag and the contact overrides sit under Chat's id. **Plan:** migrate it once on the client, by reading the old slot and writing it under Contacts. The alternative, Chat keeping ManageContacts and Contacts Read, is a cross-app grant.
3. **Circles the user made are owned by Chat**, and they grant Profile Read, which belongs to Contacts. Adding a member needs Profile Read with its key; without it the server queues an enrollment that Chat can't complete. **Plan:** odin-core moves user-made circles to Contacts. Contacts then changes their members as their owner, as every app does with its own circles, so it needs no ManageCircleMembership (51), the key for changing circles an app does not own. The alternative is for Chat to keep Profile Read with its key.

## 4. Sign-in: one trip for every key

### What's true today (odin-core main 3d47dfc80)

- **One authorize means one app and one key.** Authorize, the consent page and the token exchange produce one new client per authorize.
- **An app's sign-in is never silent.** Every authorize for an app shows the consent page (`NeedConsent`).
- **Nothing ties an app's redirect.** For an app, `redirect_uri` is bound to nothing, so the consent page is the only guard against one page collecting another app's token.
- **YouAuth never updates an existing app.** `AppNeedsRegistration` ignores the permission request once an app is registered.
- **Revocation is per app and per client** (`RevokeClientAsync`, `RevokeAppAsync`).

### Rules

1. **The consent page names every app it hands a key to.** A request never gets a token for an app the owner didn't see there.
2. **One key pair, one client and one token per app.** Nothing is merged.
3. **App permissions change only on the owner's Allow on that page.** That covers installing, granting and narrowing.
4. **Revocation and expiry stay per app.**

### Protocol: one authorize for N apps

- **Request.** The authorize keeps its parameters for the primary app (Chat) and adds:

  ```
  additional_apps = base64url(JSON [ { "client_id", "public_key" (P-384 JWK), "zk_app_key", "permission_request" }, ... ])
  ```

  - At most 8 extra apps.
  - Each entry has its own fresh key pair and carries its declaration (section 3). The server stores no declaration, so the request is what it compares against.
- **Compare.** For each app, the server compares the declaration with the registration:
  - **install** a missing app;
  - **grant** what is missing;
  - **narrow** what is no longer declared, such as the chat app's access to Vault and Email;
  - otherwise nothing.

  A revoked app is left out. This is new server work: today nothing updates an existing registration on sign-in.
- **Consent.** One page lists every app: its name, and under it what will be installed, granted or removed. It shows the device, with one Allow and one Deny, and states plainly which apps you're signing in to.
  - On Allow, the changes run with the owner's master key, which `UpdateAppPermissionsAsync` needs.
  - With nothing to change, the page is just the list of apps.
- **Tokens.** One client per app, each sealed to that app's own `public_key`.
- **Redirect.** The primary app's parameters stay, and the extra apps' results come back as:

  ```
  additional = base64url(JSON [ { "client_id", "public_key" (server ephemeral), "salt" }, ... ])
  ```

  Eight entries are about 2 KB.
- **Exchange.** Unchanged: each app's digest is posted to `/token` on its own.
- **Compatibility.**
  - An old server ignores `additional_apps`, and the client falls back to one sign-in per app.
  - An old client gets what it gets today.

### When the trip happens

- **A new identity** has its system apps, plus whatever pre-installed apps the provider configured. Its first sign-in returns every key with nothing to change.
- **An existing identity** takes one catch-up trip: the same sign-in, with installs, grants and narrowing on its consent page.
- **Later**, a trip comes back only when a newer base app declares more, and then it's one trip for everything.

## 5. Live updates and push

- **Sockets.** A WebSocket closes if it asks for a drive its token can't read. Pending enrollments and send results go only to the owning app's sockets. With one key per app, the base app would need about **8 sockets instead of 1**.
  - **Plan:** odin-core lets one socket authenticate with several app tokens and route each app's events. This is a new server feature.
  - Until then, open sockets only for the apps the user has turned on.
- **Events every socket gets:** connection requests, introductions, new followers and circle changes go to every socket. Handle them on one.
- **Push on mobile:** register exactly one Firebase subscription, on the Chat key. It already receives every app's payloads, so more subscriptions would repeat each push.
- **Push on the web:** filtered by the subscribing app, so each app that wants web push subscribes itself.
- **Scheduled push jobs** belong to the app that scheduled them. The Photos backup wake job and the event reminders were scheduled under Chat today, so cancel them once with the Chat key when they move.
- **Pending enrollments:** each app that owns circles sends its own `processEnrollments`. That's Contacts, Location, Feed, Drive, Photos and Chat.

## 6. Traps

- **Processing an inbox with the wrong key deletes it.** If an app processes the inbox of a drive it can't write, each item fails its security check and is marked `DeleteFromInbox` (`PeerInboxProcessor`, *confirmed in code, not tested*). Each app's `processAllInboxes` must name only its own drives.
- **Zero-knowledge drives** (Vault, Email, Drive, Photos): today the chat app's ZK key unlocks Vault and Email. Does a grant on the consent page seal the drive key to the new app's ZK key? *(Open point 3.)*
- **Echo suppression** works per token. A write made with one app's key also comes back on that app's other sockets.

## 7. What the chat app loses

- **Drives:** Contacts, Profile (including the circle-create Profile key), Feed, Public Posts, Moments, Vault, Email, Location, WebDrop, Filesync and Photos. On the server it also loses Lists, and Moments and Lists in its circle member grant.
- **Permission keys:** ManageProfile, ManageFeed, PublishStaticContent, ReadWhoIFollow, ReadMyFollowers, plus ManageContacts and ManageCircleMembership once section 3's points 2 and 3 are done.
- **Chat keeps** Chat, Stickers and its transit, push, introduction and connection keys.

## 8. Open points

1. **Which apps are system apps and which are pre-installed.** Contacts is clearly system. Is Chat, given that the base app needs it? Feed, Location, Vault, Email and WebDrop are probably pre-installed: the provider's choice, from Odin config. This decides how odin-core #2136 cuts things: Filesync and Photobase as pre-installed through config, not as built-in code.
2. **Narrowing Chat and Feed and the web apps.** The web Chat and Feed apps use the same app ids. Narrowing a registration narrows every client of that app, so the web apps must work within the same declarations, or narrowing waits until they do.
3. **Zero-knowledge sealing** on the consent page (section 6).
4. **Server claims to re-check on main.** Live relay routing, the app-data slot, pending enrollments for an app that can't grant, the socket closing on an unreadable drive, inbox deletion, and whether `contacts/sync` and the temporal location reads need exactly UseTransitRead.
5. **ManageContacts (160)** is missing from the client's permission enum. The server calls ReadCircleMembers (50) ReadCircleMembership; this plan uses the client's name.

## 9. Work, in order

1. **odin-core:**
   - pre-installed apps from Odin config, with Filesync and Photobase among them (#2136);
   - `additional_apps` on authorize, with the install, grant and narrow comparison;
   - N tokens;
   - `additional` on the redirect;
   - user-made circles move to Contacts;
   - one socket for several app tokens;
   - tests for: an app the owner didn't see gets nothing; nothing changes without Allow; revoking one app leaves the others working.
2. **odin-js:** the consent page lists every app, with what each will be installed with, granted or lose.
3. **chat-kmp:**
   - an `AppSession` per app, generalising `FilesyncSession`;
   - a drive-to-key router for queries, payloads, images and the cache;
   - the sign-in asks for every app, with a fallback for old servers;
   - one catch-up check instead of the per-feature trips;
   - each app's traffic, sync, inbox and enrollments on its own key;
   - the contact app-data migration;
   - one push subscription;
   - ManageContacts in the enum.
