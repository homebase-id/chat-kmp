# Plan: one key per app, one sign-in for all of them

**Status:**
- **Built:** the sign-in (section 4): one trip gives every app its own client, token and key. odin-core #2305 (merged) and #2306 (open), odin-js #1117 (merged, the consent page), and chat-kmp's client on branch `multi-app-signin` (pull request to come). Tested end to end on a dev server on 2026-12-10.
- **Next:** the cleanup (section 9): each app uses its own key, gets its own permissions, and Chat stops borrowing.
- **Built when needed:** permission requests in the sign-in (section 4).

**Decisions:** Michael, 2026-12-03 and 2026-12-10.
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
| **Contacts** | system | Contacts R/W; Profile R/W (anonymous reads); Friends circle | ManageContacts (160), ReadConnections, ReadConnectionRequests, ReadCircleMembers, ManageProfile, UseTransitRead, SendIntroductions |
| **Feed** | *open point 1* | Feed R/W/React; Public Posts R/W/React/Comment; every channel drive it creates; Stickers R/W (comments, owned by Chat) | ManageFeed, ReadWhoIFollow, ReadMyFollowers, ReadConnections (People you may know), UseTransitWrite, UseTransitRead, PublishStaticContent, ReadCircleMembers |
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
- **Not a server-side copy, for now.** Saving a chat photo to Photos re-uploads it with the Photos key and a fresh file key. A server-side copy could save the re-upload for big files: the sending app seals the file key to the target drive's public key (`lockKeyHeader(sealedTo=)`), which needs only Write without Read on that drive. Build it only if re-uploading hurts. It needs a new odin-core copy route, and the source drive must be zero knowledge first: the copy keeps the source's file key, so a Server Share source would let the server open the copy, and identical bytes link the two files.

### Cross-app needs that moving data doesn't solve

1. **Calls and live location stay on the Chat key.** The server delivers live relay only to the recipient's sockets of the same app (`LiveRelayService`, `AppNotificationDispatcher` *(verify on main)*). Moving it would break it with every client that isn't updated. It needs no drive access, only Chat's transit keys.
2. **Contact data stored under Chat.** The per-contact app-data slot (`/contacts/{id}/app-data`) is keyed by the calling app, and the iCanLocate flag and the contact overrides sit under Chat's id. **Plan:** migrate it once on the client, by reading the old slot and writing it under Contacts. The alternative, Chat keeping ManageContacts and Contacts Read, is a cross-app grant.
3. **Circles the user made are owned by Chat**, and they grant Profile Read, which belongs to Contacts. Adding a member needs Profile Read with its key; without it the server queues an enrollment that Chat can't complete. **Plan:** odin-core moves user-made circles to Contacts. Contacts then changes their members as their owner, as every app does with its own circles, so it needs no ManageCircleMembership (51), the key for changing circles an app does not own. The alternative is for Chat to keep Profile Read with its key.

## 4. Sign-in: one trip for every key

### Built (odin-core #2306, odin-js #1117, chat-kmp `multi-app-signin`)

- **Request.** The authorize keeps its parameters for the app signing in (Chat) and adds `also_apps=<id or slug>,...`: a plain list, at most 10 apps. One `zk_app_key=1` covers every app.
  - Refused with `invalid-request`: naming the app that signs in, or one app twice (by id and by slug alike). Repeating the parameter is a 400.
- **Consent.** A sign-in that names other apps always shows the consent page, which lists every app under the Login and Cancel buttons. An app that isn't installed, is revoked, or whose key the browser can't give is marked "won't log in". The browser seals each app's zero-knowledge key and posts it in `also_apps_zk_app_keys`.
- **Token.** One key pair and one exchange for the whole sign-in. The token response keeps its fields for the app signing in and adds `apps`, in the order asked: each app's own token and shared secret, locked with the exchange secret under their own IVs, and its own zero-knowledge key sealed to the sign-in's key pair. Or an error instead: `app-not-registered` (also uninstalled), `app-revoked`, `zk-app-key-missing` or `server-error`.
- **Partial success.** The app signing in never fails because of another; each app's error is its own.
- **One client per app,** listed under that app in the owner console and revoked on its own. Renewing one app later is a plain sign-in for it.
- **Consent is bound to the sign-in's key pair** (odin-core #2305) **and to the apps it names** (#2306), so no other sign-in can ride on a consent.
- **Compatibility.** A server without #2306 ignores `also_apps` and answers no `apps`; the client then treats every other app as unavailable (Drive falls back to its own sign-in). Released clients don't send it.

**In chat-kmp:** an `AppSession` per app (token, shared secret, its zero-knowledge key) in one keychain entry, restored with the app's own session at every start, background ones included, and forgotten at sign-out. A refused app forgets its session; a server error keeps the old one. Every sign-in and sign-in-again names every mini app (`MINI_APPS`). Chat's own sign-in and storage are unchanged.

**Feed** has its own sign-in (odin-core's built-in `FEED_APP_ID`), and its drives are on Feed's token, as are its comment, reaction, permission and channel reads, a followed post's media (`PeerFileRef.app`) and following (`AppClient.follows`, the contact page's follow lines included). So are its over-peer sends and the web Feed pages the app opens. Chat no longer asks for Feed's drives, and `ChatGrantTrim` drops Chat's grant on every mini-app drive Chat no longer asks for. Posting to a custom channel the web Feed made still goes on Chat's token: those drives aren't among Feed's, and neither token holds them until odin-core #2342.

**Contacts** (odin-core's built-in `ContactsApp`) has its own sign-in, and its Contact and Profile drives sync, take socket events and serve payloads on Contacts' token, still mounted on every device. Contact edits, the profile editor, connection requests, reviews and introductions go on Contacts' token, and each circle is changed on its owning app's: Contacts' circles and a new one on Contacts', any other on Chat's. Chat asks for neither drive, and none of this falls back to Chat's token: a device without Contacts' sign-in doesn't do it. Chat keeps its existing grants on both drives for older versions of the app. Existing identities get Contacts' permission keys through an odin-core data upgrade.

### Built when needed: permission requests in the sign-in

An app named in `also_apps` gets exactly what its registration already grants. It can't ask for more, and the sign-in installs, grants and narrows nothing. The first plan had each app send its own permission request, and the server install a missing app, grant what's missing and narrow what's no longer declared, with each change shown on the consent page. That is still the way to one catch-up trip instead of a trip per app. Until it's built, an app that lacks a permission asks for it with its own extend-permissions trip, as Drive does for ReadConnections.

### Rules

1. **The consent page names every app it hands a key to.** A request never gets a token for an app the owner didn't see there.
2. **One client and one token per app.** Nothing is merged. (One key pair serves the whole sign-in: every token goes to the same device in the same moment.)
3. **App permissions change only on the owner's Allow.**
4. **Revocation and expiry stay per app.** App tokens don't expire; a revoked or uninstalled app's token is refused with a 401.

## 5. Live updates and push

- **Sockets.** A WebSocket closes if it asks for a drive its token can't read. Pending enrollments and send results go only to the owning app's sockets. With one key per app, the base app would need about **8 sockets instead of 1**.
  - **Plan:** odin-core lets one socket authenticate with several app tokens and route each app's events. This is a new server feature. A possible shape: an "add app token" message on the open socket; each subscription and each event checked against the token that asked for it, and encrypted with that token's secret; every frame naming its app; one app's revocation dropping only its part. Never one context with several apps' permissions.
  - Until then, open sockets only for the apps the user has turned on.
- **Events every socket gets:** connection requests, introductions, new followers and circle changes go to every socket. Handle them on one.
- **Push on mobile:** register exactly one Firebase subscription, on the Chat key. It already receives every app's payloads, so more subscriptions would repeat each push.
- **Push on the web:** filtered by the subscribing app, so each app that wants web push subscribes itself.
- **Scheduled push jobs** belong to the app that scheduled them. The Photos backup wake job and the event reminders were scheduled under Chat today, so cancel them once with the Chat key when they move.
- **Pending enrollments:** each app that owns circles sends its own `processEnrollments`. That's Contacts, Location, Feed, Drive, Photos and Chat.

## 6. Traps

- **Processing an inbox with the wrong key deletes it.** If an app processes the inbox of a drive it can't write, each item fails its security check and is marked `DeleteFromInbox` (`PeerInboxProcessor`, *confirmed in code, not tested*). Each app's inbox catch-up on connect (`handshakeAnswered`) must name only its own drives.
- **Zero-knowledge drives** (Vault, Email, Drive, Photos): today the chat app's ZK key unlocks Vault and Email. Every app now gets its own ZK key at sign-in, and each drive key comes under the key of the app whose grant reaches it. Moving a drive to its own app means that app's grant must carry it.
- **Echo suppression** works per token. A write made with one app's key also comes back on that app's other sockets.

## 7. What the chat app loses

- **Drives:** Contacts, Profile (including the circle-create Profile key), Feed, Public Posts, Moments, Vault, Email, Location, WebDrop, Filesync and Photos. On the server it also loses Lists, and Moments and Lists in its circle member grant.
- **Permission keys:** ManageProfile, ManageFeed, PublishStaticContent, ReadWhoIFollow, ReadMyFollowers, plus ManageContacts and ManageCircleMembership once section 3's points 2 and 3 are done.
- **Chat keeps** Chat, Stickers and its transit, push, introduction and connection keys.

## 8. Open points

1. **Which apps are system apps and which are pre-installed.** Contacts is clearly system. Is Chat, given that the base app needs it? Feed, Location, Vault, Email and WebDrop are probably pre-installed: the provider's choice, from Odin config. This decides how odin-core #2136 cuts things: Filesync and Photobase as pre-installed through config, not as built-in code.
2. **Narrowing Chat and Feed and the web apps.** The web Chat and Feed apps use the same app ids. Narrowing a registration narrows every client of that app, so the web apps must work within the same declarations, or narrowing waits until they do.
3. **Zero-knowledge sealing:** answered by the sign-in (section 6).
4. **Server claims to re-check on main.** Live relay routing, the app-data slot, pending enrollments for an app that can't grant, the socket closing on an unreadable drive, inbox deletion, and whether `contacts/sync` and the temporal location reads need exactly UseTransitRead.
5. The server calls ReadCircleMembers (50) ReadCircleMembership; this plan uses the client's name.

## 9. Work, in order

1. **Built: the sign-in** (section 4): odin-core #2305 and #2306, odin-js #1117, chat-kmp `multi-app-signin`. Next for it: merge, release on bleeding edge, test there.
2. **The cleanup: each app stops borrowing.** In this order, so that released app versions keep working and nobody has to sign in again unasked:
   1. **Each app uses its own key** for its own drives, circles and shares, while Chat keeps its grants. In chat-kmp: a drive-to-key router for queries, payloads, images, the cache, sync and the upload queue; each app's inbox and enrollments on its own key (mind the inbox trap, section 6); scheduled push jobs moved to their own app.
   2. **Each app gets its own permissions,** through its own extend-permissions trip, or through the sign-in once permission requests are built (section 4).
   3. **Chat is narrowed** (section 7) by the client itself, never by a data upgrade: whenever Chat's own grant read (at each start, and on the return from the owner console) finds Chat still holding a drive a mini app owns, a client that no longer reads other apps' drives with Chat's key gives up Chat's grants on it (`POST /app-drive-management/drop-grants`, odin-core #2337: shrinks only, skips what Chat must keep). Grants are the identity's, not the device's: once any of its devices runs such a client, its devices on older versions lose the mini apps' drives until they update. Until odin-core takes those drives out of Chat's definition, new identities get them and the next start drops them. Narrowing also narrows the web Chat and Feed apps (open point 2).
3. **Built when needed:** permission requests in the sign-in (section 4).
4. **odin-core:** one socket for several app tokens (section 5); user-made circles move to Contacts; pre-installed apps from Odin config (#2136).
5. **chat-kmp:** the contact app-data migration; one push subscription; Moments retired with no key.

Live relay (calls, live location) stays on Chat's key (section 3), so it needs no ordering.
