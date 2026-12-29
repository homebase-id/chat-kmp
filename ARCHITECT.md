# Architect: chat-kmp

What Michael has said about where the apps are going (2026-12-26, unless a line says otherwise). A design that goes
against one of these says so, and why. How the architect works is in `../ARCHITECT.md`, in the folder above the repos.

## Principles

- **Starting in the background is the same on iOS and Android,** preferably 100%. A push or the system wakes the app,
  and it takes the same steps in the same order on both.
- **Opening in the foreground is the same on all platforms,** as far as possible: Android, iOS, desktop and web.
- **Listen first, then catch up** (2026-12-27). On a live connection, a drive sync catch-up runs only once the server has
  confirmed it is listening on that drive. The other way round, a file that arrives between the two is seen by neither.
  This goes for every new connection, and per app: Chat's drives are confirmed with the handshake, the other apps' drives
  by the server's answer to their apps being added. With no live connection, as in the background, the catch-up runs at
  once.

So a startup step goes in common code (`AppStartup` in homebase-core, `AuthConnectionCoordinator` in homebase-common).
A platform's own entry point holds only what that platform alone can do. A design that touches startup lists the steps
that differ per platform and why each has to, and doesn't add one when the same step would do everywhere.

One difference is agreed: the web app keeps its database in memory, so it starts with nothing and may load Chat its own
way (#3555).

## Words

- **Drive sync catch-up:** one round that asks a drive for everything changed since the point it was last synced to. Not
  a "query batch catch-up": the query batch is the server call it uses.
- **Chat group status message catch-up:** at a first sign-in, fetching the status messages of chat groups (who was added,
  removed or renamed) since the starting point, so each group's members are right before the chat list opens. A chat group
  is not a circle: circles are the other kind of group.
