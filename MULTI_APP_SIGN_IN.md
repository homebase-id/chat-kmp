# Proposal: one sign-in that returns several app keys

**Status:** Draft for feedback. Shape (b), pre-installed apps and a single catch-up trip agreed with Michael on 2026-12-03.
**Spans:** odin-core (YouAuth), odin-js (the consent page), chat-kmp (the client).
**Server facts:** odin-core main 3d47dfc80, `docs/youauth-unified-authorization.md`, steps [030]..[140].

## 1. Why

The Homebase app works as more than one Homebase app. Chat is the main login. Filesync (Drive) has its own app and key, and so will Photos. Today each extra app needs its own browser sign-in: Filesync asks when sharing is turned on.

Using each app's own key for its own drive also removes a different kind of browser trip. The chat app no longer needs app permissions on the Filesync and Photos drives, so the two owner-console app updates for those drives go away.

The goal: **one browser trip, one consent page, a key for each app.**

### Pre-installed apps, and one catch-up trip

- **A new identity has every app the Homebase app needs already installed**, each with its current declaration. That means chat and the companion apps: Filesync (Drive) and Photos. This builds on odin-core #2136, which makes Filesync and Photobase built-in apps.
- **An existing identity takes one browser trip to bring its apps up to date.** That trip installs any app that's missing and grants any app permission that's missing, and it returns every app's key. It is the sign-in described below, with an update step on its consent page.
- After that, the only time a trip comes back is when a newer version of the app declares more. That is again one trip for everything, never one per feature.

### Terms

- **App permissions** are what an app itself may do: its access to drives, and permissions such as Read Connections.
- **Drive permissions** are who may use a drive an app owns, such as the circles granted on it.

This proposal changes neither. Each app keeps its own app permissions, and expanding them still takes a browser trip.

### Which apps sign in with their own key

The base app (chat-kmp) signs in to each of these apps and holds each one's key (Michael, 2026-12-03):

| App | Own key | Drives it owns, with full access |
|---|---|---|
| Chat | yes | Chat, Stickers (every app that uses stickers has Read and Write on it) |
| Drive (Filesync) | yes | Filesync |
| Photos (Photobase) | yes | Photos |
| Vault | yes | Vault |
| Email | yes | Email |
| Contacts | yes | Contacts, Profile |
| Feed | yes | Feed, plus every channel drive it creates (Public Posts and any others) |
| Location | yes | Location |
| WebDrop | yes (provisional) | WebDrop |

Moments is being retired, so it gets no key, and the chat app's access to the Moments drive goes when the feature does.

**Share, don't grant.** Within the base app, each app reaches only its own drives. Data that crosses apps goes through the base app, which holds every key:
- **A Drive file sent to a chat:** the Drive app shares the file, with its own key and its own sharing circles, and the chat app sends a message that links it (the FileShare kind). Chat gets no access to Drive (Michael: safer).
- **A photo from the library sent to a chat:** the base app reads it with the Photos key and sends a copy with the chat key.
- **People in a picker:** read with the Contacts key, used in the other app.
- **Stickers are the exception: easy, not sensitive** (Michael, 2026-12-03). Every app that uses stickers declares Read and Write on the Stickers drive and uses it directly with its own key.

So, apart from Stickers, no app holds an app permission on another app's drive, and the catch-up trip removes the cross-app access the chat app has today: Contacts, Profile, Vault, Email, Feed, Posts, Location, WebDrop, Filesync and Photos.

*Open point 5:* other clients of the same app id, such as a web Feed app that lists people, may still declare Read on Contacts for themselves.

## 2. Rules any design must keep

1. **The consent page names every app it hands a key to.**
   - For an app, odin-core binds `redirect_uri` to nothing: any registered, unrevoked app id makes any redirect trusted.
   - So the consent page is the only thing stopping one page from collecting another app's token.
   - A request must never mint a token for an app the owner didn't see on that page.
2. **One key pair, one client and one token per app.** Nothing is shared or merged between apps. Each app's token is sealed to its own public key.
3. **App permissions change only with the owner's approval on that same page.** A sign-in that finds an app missing, or its app permissions narrower than its declaration, lists the change on the consent page. Nothing is installed or granted unless the owner approves it there. With nothing to change, each app's registration is returned as it stands.
4. **Revocation and expiry stay per app and per client**, as today:
   - `RevokeClientAsync` and `RevokeAppAsync` act on one app;
   - a 401 on one token says nothing about another.

## 3. Today (one app per sign-in)

- **[030] Authorize.** `GET /api/v2/youauth/authorize` takes:
  - `client_id`, an app id or slug;
  - `client_type=app`;
  - `client_info`;
  - `permission_request`;
  - `public_key` (P-384 JWK);
  - `state`, `redirect_uri`, `cipher` and `zk_app_key`.
- **[045] Not registered.** An app that isn't registered is sent to `/owner/appreg` first, one app per page.
- **[050] Consent.** For an app, consent is always shown (`NeedConsent`).
- **[070] Token.** `CreateClientAccessTokenAsync` runs `RegisterClientAsync(appId)`. That mints one client, does ECDH with `public_key` and a random salt, seals the CAT and shared secret, and caches them for 5 minutes.
- **[080] Redirect.** Back to `redirect_uri` with `identity`, `public_key` (the server's ephemeral key), `salt` and `state`.
- **[100] Exchange.** `POST /token` returns the sealed CAT, the shared secret and, with `zk_app_key=1`, the app's ZK key, once.

## 4. Proposal: shape (b), one authorize for N apps

### Request

The authorize keeps its single-app parameters for the **primary** app (chat) and adds one parameter:

```
additional_apps = base64url(JSON [
  { "client_id": "<app id or slug>", "public_key": "<P-384 JWK, base64url>", "zk_app_key": true },
  ...
])
```

- Each extra app brings its own fresh key pair, generated by the client as it does now.
- Each entry also carries the app's `permission_request`, its current declaration, as the primary app's already does. The server stores no declaration, so the request is what it compares the registration against (rule 3).
- At most 8 extra apps per sign-in: the base app needs eight besides Chat (section 1).

### Server

1. **[045] What needs updating.** For each app, the primary one included, the server compares the request with the registration:
   - not registered: to be **installed** with its declaration;
   - registered, but with app permissions narrower than its declaration: to be **updated**;
   - registered with app permissions its declaration no longer asks for, such as the chat app's access to Vault and Email: to be **narrowed** to its declaration;
   - otherwise nothing to change.

   A revoked app is left out; only the owner can bring it back.
2. **[050] Consent.** One page lists every app that will get a key:
   - each by its name;
   - under each, what will be installed, granted or removed, if anything;
   - the device (`client_info`);
   - one Allow and one Deny.

   The page states plainly which apps you're signing in to (Michael, 2026-12-03).
   - **Allow** installs and updates as listed. The owner is signed in to the browser with the master key, which `UpdateAppPermissionsAsync` needs. The page then goes on to the tokens.
   - With nothing to install or update, the page is just the list of apps.
3. **[070] Tokens.** For each app on the page, `CreateClientAccessTokenAsync` runs against that app's own `public_key`. That gives one new client per app, each with its own salt and cached digest.
4. **[080] Redirect.** The existing parameters stay for the primary app, and one is added:

   ```
   additional = base64url(JSON [ { "client_id": "...", "public_key": "<server ephemeral>", "salt": "..." }, ... ])
   ```

   A revoked app that was left out isn't in the list.
5. **[100] Exchange.** Unchanged: the client posts each app's digest to `/token` on its own.

### Old servers and old clients

- **An old server** ignores `additional_apps` and returns only the primary app. A client that finds no `additional` on the redirect falls back to today's per-app sign-in.
- **An old client** never sends `additional_apps` and gets what it gets today.

## 5. Client (chat-kmp)

- **A session per app.** Today's `FilesyncSession` becomes an `AppSession` per app id: token, shared secret and app ZK key, stored per identity in `SecureStorage` on all four platforms. Filesync's stored sign-in moves over as it is.
- **What the main login asks for:** chat, plus every companion app: Filesync and Photos, each with its current declaration.
- **One "bring Homebase up to date" check.** At start, the client compares each app's registration with its declaration, as the per-feature permission checks do today. If anything is missing, it asks once for the catch-up sign-in. That single trip replaces today's per-feature owner-console trips: Chat/Contacts/Profile, Stickers, Feed, Moments, Vault, Circles, Email, Location, WebDrop, and the Filesync and Photos installs.
- **"Sign in again"** refreshes all of them in the same single trip.
- **A 401 or revoke on one app** forgets only that app's session. Its next use asks for one sign-in, which includes the other apps only if they need it too.
- **Logout** forgets every app's session.
- **Each app's drive traffic moves to its own key:**
  - Filesync's file browser, uploads and marker reads, which use the chat key today;
  - later, Photos.

  Once that is done, the chat app's app permissions on those drives aren't needed. Their appupdate trips go, and so does the 403 behind the Filesync share spinner.

## 6. Open points

1. **Photos is Photobase.** Its app id is `704334ed…` and its drive `e3e5d4ed…`. odin-core's PhotoAppId (`32f0bdbf…`) and PhotoLibraryDrive belong to the old photo app, which is being retired; #2136 removes their definitions. Settled.
2. **The redirect length:** each extra result is about 250 characters, so eight make about 2 KB of base64. That fits well inside the usual URL limits; check this on the platforms' browser tabs.
3. **Settled:** the apps and their keys are listed in section 1. Moments is retired, and WebDrop's own key is provisional.
4. **Feed's channel drives** are created by the Feed app itself (`app-drive-management/create`). A new channel needs no owner page, but every channel drive must be declared as owned by Feed.
5. **Cross-app Read for other clients** (section 1).

## 7. Work, in order

1. **odin-core:**
   - #2136: Filesync and Photobase become built-in, so every new identity has them;
   - `additional_apps` on authorize;
   - the install-or-update comparison at [045];
   - the multi-app consent hand-off, with the approved installs and updates;
   - N tokens at [070];
   - `additional` on the redirect;
   - tests for: an app the owner didn't see gets nothing; nothing is installed or granted without Allow; a revoked app is left out; revoking one app leaves the others.
2. **odin-js:** the consent page lists every app, with what each will be installed with or granted.
3. **chat-kmp:**
   - `AppSession` per app;
   - the main login and "Sign in again" ask for every companion app;
   - one catch-up check at start in place of the per-feature permission trips;
   - a fallback for old servers;
   - then each app's traffic on its own key: Filesync, Photos, Vault, Email, Contacts, Feed, Location and WebDrop;
   - cross-app features go through the base app (share, don't grant);
   - the chat app's declaration drops every drive but Chat and Stickers, so the catch-up trip narrows it.
