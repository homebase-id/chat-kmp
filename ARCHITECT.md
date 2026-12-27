# Architect: chat-kmp

What Michael has said about where the apps are going (2026-12-26, unless a line says otherwise). A design that goes
against one of these says so, and why. How the architect works is in `../ARCHITECT.md`, in the folder above the repos.

## Principles

- **Starting in the background is the same on iOS and Android,** preferably 100%. A push or the system wakes the app,
  and it takes the same steps in the same order on both.
- **Opening in the foreground is the same on all platforms,** as far as possible: Android, iOS, desktop and web.
- **Listen first, then catch up** (2026-12-27). What a query and the live connection keep up to date together is asked
  for only once the server has confirmed it is listening on that drive. The other way round, a message that arrives
  between the two is seen by neither. This goes for every new connection, and per app: Chat's drives are confirmed with
  the handshake, the other apps' drives by a later answer of their own.

So a startup step goes in common code (`AppStartup` in homebase-core, `AuthConnectionCoordinator` in homebase-common).
A platform's own entry point holds only what that platform alone can do. A design that touches startup lists the steps
that differ per platform and why each has to, and doesn't add one when the same step would do everywhere.

One difference is agreed: the web app keeps its database in memory, so it starts with nothing and may load Chat its own
way (#3555).
