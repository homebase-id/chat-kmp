import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.buildConfigPlugin)
}

compose.resources {
    publicResClass = true
    packageOfResClass = "id.homebase.resources"
    nameOfResClass = "MR"
    generateResClass = auto
}

buildConfig {
    // Checks pin this: a new value each build makes every module above this one miss the build cache.
    buildConfigField(
        "APP_BUILD_TIME",
        System.getenv("APP_BUILD_TIME") ?: LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
    )
    useKotlinOutput { internalVisibility = false }
}

kotlin {
    applyDefaultHierarchyTemplate()

    sourceSets.matching { it.name.startsWith("wasmJs") }.configureEach {
        languageSettings.optIn("kotlin.js.ExperimentalWasmJsInterop")
    }
    sourceSets.matching { s -> listOf("native", "apple", "ios").any { s.name.startsWith(it) } }.configureEach {
        languageSettings.optIn("kotlinx.cinterop.BetaInteropApi")
    }
    sourceSets.matching { it.name.endsWith("Test") }.configureEach {
        languageSettings.optIn("kotlinx.coroutines.ExperimentalCoroutinesApi")
    }

    // Target declarations - add or remove as needed below. These define
    // which platforms this KMP module supports.
    // See: https://kotlinlang.org/docs/multiplatform-discover-project.html#targets
    android {
        namespace = "id.homebase.common"
        compileSdk {
            version = release(libs.versions.android.compileSdk.get().toInt()) { minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt() }
        }
        minSdk = libs.versions.android.minSdk.get().toInt()
        androidResources.enable = true
        withHostTest { isIncludeAndroidResources = true }
    }

    jvm()

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser()
        binaries.executable()
    }

    // For iOS targets, this is also where you should
    // configure native binary output. For more information, see:
    // https://kotlinlang.org/docs/multiplatform-build-native-binaries.html#build-xcframeworks

    // A step-by-step guide on how to include this library in an XCode
    // project can be found here:
    // https://developer.android.com/kotlin/multiplatform/migrate
    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "homebase-commonKit"
            isStatic = true
            export(libs.kmpnotifier)
        }
    }

    compilerOptions {
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
        optIn.add("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
    }

    sourceSets {
        // Shared Skia-backed implementations for the targets that bundle skiko:
        // Desktop/JVM, iOS/native, and Web/wasmJs. Android is intentionally
        // excluded — it uses Coil's android.graphics-backed decoders (coil-gif
        // animates GIFs there via AnimatedImageDecoder; see PR #663). Lets the
        // in-house animated-GIF/WebP Skia decoder live in one place instead of
        // three near-identical per-platform copies.
        val skiaMain = create("skiaMain") { dependsOn(commonMain.get()) }
        jvmMain.get().dependsOn(skiaMain)
        nativeMain.get().dependsOn(skiaMain)
        wasmJsMain.get().dependsOn(skiaMain)

        val cameraStubMain = create("cameraStubMain") { dependsOn(commonMain.get()) }
        jvmMain.get().dependsOn(cameraStubMain)
        wasmJsMain.get().dependsOn(cameraStubMain)

        // Every target but iOS: the paste menu (iOS takes UIKit's own paste: slot) and the no-op HDR photo overlay.
        val nonIosMain = create("nonIosMain") { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(nonIosMain)
        jvmMain.get().dependsOn(nonIosMain)
        wasmJsMain.get().dependsOn(nonIosMain)

        // FileKit's PlatformFile.path and lastModified() exist on every target but the web.
        val nonWebMain = create("nonWebMain") { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(nonWebMain)
        jvmMain.get().dependsOn(nonWebMain)
        nativeMain.get().dependsOn(nonWebMain)

        // Tests that build a PlatformFile from a path, which the web has no constructor for.
        val nonWebTest = create("nonWebTest") { dependsOn(commonTest.get()) }
        getByName("androidHostTest").dependsOn(nonWebTest)
        jvmTest.get().dependsOn(nonWebTest)
        nativeTest.get().dependsOn(nonWebTest)

        nonWebMain.dependencies {
            implementation(libs.kermit.io)
            // No wasmJs artifact, so it stays off commonMain; api for androidApp/desktopApp/iOS export.
            api(libs.kmpnotifier)
        }

        commonMain.dependencies {
            api(project(":homebase-api"))
            implementation(libs.androidx.navigationevent)
            implementation(libs.androidx.navigationevent.compose)
            api(project(":homebase-notifshared"))

            implementation(libs.atomicfu)
            implementation(libs.jetbrains.compose.runtime)
            implementation(libs.jetbrains.compose.foundation)
            implementation(libs.jetbrains.compose.resources)
            implementation(libs.jetbrains.compose.material3)
            implementation(libs.jetbrains.compose.material3.adaptive)
            implementation(libs.jetbrains.compose.material.icons.extended)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation(libs.kotlinx.datetime)
            implementation(libs.kotlinx.immutableCollections)
            implementation(libs.kotlinx.io.core)
            implementation(libs.multiplatform.settings)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
            implementation(libs.ktor.logging)
            implementation(libs.filekit.core)
            implementation(libs.filekit.dialogs.compose)
            implementation(libs.richeditor.compose)
            api(libs.coil3)
            api(libs.coil3.compose)
            api(libs.coil3.network)
            api(libs.coil3.svg)
            api(libs.zoomimage.compose.coil3)
            implementation(libs.kermit)
            api(libs.filekit.core)
            api(libs.koin.core)
            api(libs.koin.compose)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.jetbrains.compose.ui.test)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.ui.test.junit4)
            implementation(libs.androidx.ui.test.manifest)
        }
        jvmTest.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.sqldelight.sqlite.driver)
            implementation(libs.konsist)
            implementation(libs.ktor.client.mock)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.appcompat)
            implementation(libs.androidx.biometric)
            implementation(libs.androidx.camera.core)
            implementation(libs.androidx.camera.camera2)
            implementation(libs.androidx.camera.lifecycle)
            implementation(libs.androidx.camera.video)
            implementation(libs.androidx.camera.compose)
            implementation(libs.androidx.browser)
            implementation(libs.androidx.pdf.viewer)
            implementation(libs.ktor.client.okhttp)
            implementation(libs.accompanist.permissions)
            implementation(libs.firebase.crashlytics)
            api(libs.coil3.video)
            // coil-gif is an Android-only aar in Coil 3.4.0 and Coil has no Skia animated decoder,
            // so the other targets animate through our AnimatedSkiaDecoder in skiaMain.
            api(libs.coil3.gif)
            // Location add-on tracker: fused provider (batched background
            // PendingIntent updates) + app-foreground observation.
            implementation(libs.play.services.location)
            implementation(libs.androidx.lifecycle.process)
            // Unbundled: Google Play services holds the scanner and the Latin text model, so ~0 APK cost.
            implementation(libs.mlkit.document.scanner)
            implementation(libs.mlkit.text.recognition)
        }
        appleMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        jvmMain.dependencies {
            implementation(libs.kotlinx.io.core.jvm)
            implementation(libs.nucleus.notification.common)
            implementation(libs.nucleus.notification.windows)
            implementation(libs.nucleus.notification.macos)
            implementation(libs.nucleus.notification.linux)
            implementation(libs.pdfbox)
            implementation(libs.jna)
            implementation(libs.jna.platform)
        }
        // Uncomment when enabling the wasmJs target (post-pre-flight),
        // paired with the `wasmJs { browser() }` block above.
        // ktor-client-js provides the browser engine (fetch/WebSocket).
        wasmJsMain.dependencies {
            implementation(libs.ktor.client.js)
        }
    }

    targets.all {
        compilations.all {
            compileTaskProvider.configure {
                compilerOptions {
                    freeCompilerArgs.add("-Xexpect-actual-classes")
                }
            }
        }
    }
}
// commonTest's Compose UI tests are Skiko-backed and don't run on the mocked Android host classpath,
// so the Android host run is limited to the Android-only tests until those move to jvmTest/.
tasks.withType<Test>().matching { it.name == "testAndroidHostTest" }.configureEach {
    filter {
        includeTestsMatching("id.homebase.core.contacts.DeviceContactSaverAndroidTest")
        includeTestsMatching("id.homebase.core.ui.ViewerHostAndroidTest")
        includeTestsMatching("id.homebase.core.util.WindowHoldsAndroidTest")
        includeTestsMatching("id.homebase.core.util.AwaitImeControlAndroidTest")
    }
}

// Konsist holds its whole-project parse (about 500 MB) in statics until the JVM exits, so it gets a JVM of its own.
val architectureTest = "id.homebase.core.architecture.ArchitectureTest"
val jvmTest = tasks.named<Test>("jvmTest")
val jvmArchitectureTest = tasks.register<Test>("jvmArchitectureTest") {
    // From the compilation, not jvmTest: mapping jvmTest would make this task depend on it and skip when it fails.
    val compilation = kotlin.jvm().compilations.getByName("test")
    testClassesDirs = compilation.output.classesDirs
    classpath = files(compilation.output.allOutputs, compilation.runtimeDependencyFiles)
    filter { includeTestsMatching(architectureTest) }
    maxHeapSize = "1g"
}
jvmTest {
    filter { excludeTestsMatching(architectureTest) }
    // Finalized, not depended on: each still runs when the other fails.
    finalizedBy(jvmArchitectureTest)
}
