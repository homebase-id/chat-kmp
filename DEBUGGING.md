# Debugging: logs and crash traces

Where each platform's logs are and how to read its crash traces. The rules for finding a cause are in CLAUDE.md,
"Debugging & root cause".

## Android Emulator/Device Logs (adb)

`adb` must be in PATH (ships with the Android SDK under `platform-tools/`).

**Package names:** three build types, three ids — `installDebug` gives
`id.homebase.feed.debug`, the minified `dev` build type gives `id.homebase.feed.dev`, and
release gives `id.homebase.feed`. The examples below use the debug package; substitute as needed.

### On-device log file (preferred — contains all app-level Kermit logs)

```bash
# Read the log file directly
adb shell run-as id.homebase.feed.debug cat files/logs/homebase.log

# Copy to local machine
adb shell run-as id.homebase.feed.debug cat files/logs/homebase.log > homebase.log

# Tail recent entries (filter out stack trace lines)
adb shell run-as id.homebase.feed.debug cat files/logs/homebase.log | grep -v "^\tat " | tail -50
```

The `run-as` prefix is required because the app's data directory is not world-readable.
Note: `run-as` only works on debug builds (or devices with root).

### Logcat (system-level, includes non-Kermit logs)

```bash
# Dump recent logs for the app
adb logcat -d --pid=$(adb shell pidof id.homebase.feed.debug)

# Clear buffer before a fresh capture
adb logcat -c
```

### Reading release crash stack traces

Release and `dev` builds run R8 with `isMinifyEnabled = true` for shrinking and
optimization, but `proguard-rules.pro` sets `-dontobfuscate`, so identifier
renaming is **off**. On-device traces (logcat, `homebase.log`, the crash-recovery
screen, a tester's screenshot) already show the real class/method names — e.g.
`id.homebase.feed.MainActivity` — with exact line numbers (`-keepattributes
SourceFile,LineNumberTable`). No `retrace` and no per-build `mapping.txt` is
needed to read names; a raw trace is directly triageable.

- **Crashlytics / Play Console** still work as before: the Crashlytics Gradle
  plugin uploads `mapping.txt` on every minified build, and these show the exact
  original file + line. Harmless to keep.

(Renaming was disabled because the app is open-source — obfuscating names that
are public on GitHub anyway protected nothing, while readable raw traces make
real-world crash triage from logs/screenshots far easier. Shrinking and
optimization, which is where R8's size win actually comes from, stay on.)

## Desktop App Logs (JVM / Android Studio `desktopApp:run`)

The Desktop App writes its `homebase.log` to the platform-specific app data directory
(determined by `JvmFileSystemUtil.getAppDataDirectory()`).

**Debug build** folder name = `HomebaseChatDev`, **Release** = `HomebaseChat`.

| OS      | Path                                                        |
|---------|-------------------------------------------------------------|
| Windows | `%APPDATA%\HomebaseChatDev\logs\homebase.log`               |
| macOS   | `~/Library/Application Support/HomebaseChatDev/logs/homebase.log` |
| Linux   | `~/.homebase-chat-dev/logs/homebase.log`                    |

```bash
# Windows (Git Bash / MSYS2)
cat "$APPDATA/HomebaseChatDev/logs/homebase.log"

# macOS / Linux
cat ~/Library/Application\ Support/HomebaseChatDev/logs/homebase.log   # macOS
cat ~/.homebase-chat-dev/logs/homebase.log                              # Linux
```

### Windows — installed (MSIX / Microsoft Store) build

The installed desktop app runs in an MSIX container, so `%APPDATA%` is redirected into the package's sandbox. The inner folder is still named `HomebaseChatDev` (the installed build uses the dev `buildConfigField`). Start from `%LOCALAPPDATA%\Packages` and search — the publisher-hash portion of the package name may change with re-signing:

```bash
# Git Bash / MSYS2 — find it from the stable root:
find "$LOCALAPPDATA/Packages" -iname "homebase.log" 2>/dev/null

# Example current path on this machine (publisher hash may differ):
cat "$LOCALAPPDATA/Packages/HomebaseChat_6x99c57gn1sg8/LocalCache/Roaming/HomebaseChatDev/logs/homebase.log"
```

```powershell
# PowerShell equivalent
Get-ChildItem -Path "$env:LOCALAPPDATA\Packages" -Filter homebase.log -Recurse -ErrorAction SilentlyContinue
```

## Web (WASM) crashes

A production web trace is only `wasm-function[N]:0xOFF` frames. Resolve
the first error to Kotlin source lines before reasoning about the cause: see
[`WASM_CRASH_SYMBOLS.md`](WASM_CRASH_SYMBOLS.md).
