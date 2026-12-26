# Build, run and test

## Build & Run Commands

```bash
# Android
./gradlew androidApp:installDebug
./gradlew androidApp:assembleRelease    # requires HOMEBASE_KEYSTORE_PASS env var

# Desktop
./gradlew desktopApp:run
./gradlew desktopApp:hotRunJvm --auto   # hot reload

# iOS — open iosApp/ in Xcode and run

# Web
./gradlew webApp:wasmJsBrowserDevelopmentRun --no-configuration-cache
```

### Per-module compile checks (type-check one KMP library across targets)

To verify a change in a library module (e.g. `homebase-api`) compiles on each target
without building the whole app, use the **target-named** Kotlin compile tasks. KMP library
modules do NOT have the AGP app-style `assembleDebug` / `compileDebugKotlinAndroid` tasks —
those exist only on the application modules (`androidApp`). Using them on a library fails with
"task not found".

```bash
./gradlew :homebase-api:compileKotlinJvm        # JVM/Desktop
./gradlew :homebase-api:compileAndroidMain      # Android (NOT compileDebugKotlinAndroid)
./gradlew :homebase-api:compileKotlinWasmJs     # Web/wasmJs
./gradlew :homebase-api:compileKotlinIosSimulatorArm64   # iOS (only on a macOS host)
# test sources: :homebase-api:compileTestKotlinJvm, etc.
```

## Testing

```bash
# JVM tests (common + auth + chat + api modules)
./gradlew homebase-chat:jvmTest homebase-auth:jvmTest homebase-common:jvmTest homebase-api:jvmTest --rerun-tasks

# Platform-specific
./gradlew testAndroidHostTest            # library modules' Android host tests (Robolectric; CI runs these)
./gradlew androidApp:testDebugUnitTest
./gradlew desktopApp:desktopTest
./gradlew iosSimulatorArm64Test          # requires booted iOS simulator
```

## CI/CD

GitHub Actions workflows in `.github/workflows/`:

- `build-check.yml` — assembleDebug + createDistributable + unit tests on push/PR to main
- `lint.yml` — code linting
- `silent-revert-check.yml` — flags a PR that silently reverts a recent main commit
- `build-desktop-release-dev.yml`, `build-desktop-release-prod.yml` — desktop releases
- `build-mobile-release-dev.yml`, `build-mobile-release-prod.yml` — mobile releases
- `build-mobile-release-promote-android.yml`, `build-mobile-release-promote-ios.yml` — store promotion

There is no `test.yml`; unit tests run inside `build-check.yml`.

## Build Configuration

- **Java 21** (Temurin) in CI; the Play-publish step still pins 17
- **Gradle config cache** enabled
- **Version catalog:** `gradle/libs.versions.toml` — all dependency versions managed here
- **Android:** compileSdk 37.1, minSdk 28, targetSdk 36
- **Kotlin:** 2.4.21, Compose Multiplatform 1.13.0-beta01

## iOS Framework

homebase-core exports as `ComposeApp` framework, transitively exporting homebase-api and
homebase-common. Other modules export individual frameworks (`homebase-commonKit`,
`homebase-authKit`, `homebase-chatKit`).
