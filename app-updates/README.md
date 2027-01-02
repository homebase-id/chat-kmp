# Required updates

`minimum-builds.json` holds the oldest build each platform may still run. An app below its number shows a dialog that
only offers **Update now**. Offline, or when this file or the store can't be reached, the app works as usual. `0` requires nothing.

**To require a version,** open a PR that raises the platform's number. It is the last part of the version: for
1.4.**1951**, write `1951`. Each platform counts its own builds, so iOS, Android and desktop numbers differ.

- Use it for security problems, data loss or broken messaging. For anything else the normal prompt is enough.
- It takes effect on merge to `main`, at each app's next update check (GitHub caches the file for a few minutes).
- An app is blocked only once its store offers that build or a newer one, so merging early locks nobody out.
- **Desktop:** the app can't tell that a release needs a newer macOS, Windows or Linux than the computer has. Don't require a
  build that dropped support for a system people still use: they couldn't update, and would be locked out.
- It applies to production builds only, and only to versions that know this file.
- **Never move or rename the file.** Installed apps keep asking for this address. Keep the three names, with whole
  numbers: an app that can't read the file requires nothing.
