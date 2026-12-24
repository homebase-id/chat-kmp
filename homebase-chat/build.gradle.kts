import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.kotlinSerialization)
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

    android {
        namespace = "id.homebase.chat"
        compileSdk {
            version = release(libs.versions.android.compileSdk.get().toInt()) { minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt() }
        }
        minSdk = libs.versions.android.minSdk.get().toInt()
        // Enable the Android resource pipeline so PlayerView's XML layout in
        // src/androidMain/res/layout/ is picked up and an R class is
        // generated for this module's namespace. Matches homebase-common /
        // homebase-api / image-editor-ui.
        androidResources.enable = true
        withHostTest { isIncludeAndroidResources = true }
    }

    jvm()

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser()
        binaries.executable()
    }

    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "homebase-chatKit"
            isStatic = true
        }
    }

    compilerOptions {
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
        optIn.add("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":homebase-api"))
            // `api` (not implementation): PayloadBundle and the encryptor are part of chat's
            // public API surface (e.g. sendNewMessage(payloadBundle), MessageAttachmentBuilder),
            // which the app modules call — so the types must be transitively visible. Not exported
            // to the iOS Swift framework (no export()), so it stays off the Swift surface.
            api(project(":homebase-upload"))
            implementation(project(":homebase-common"))
            implementation(project(":image-editor-ui"))

            implementation(libs.kermit)
            implementation(libs.jetbrains.compose.runtime)
            implementation(libs.jetbrains.compose.foundation)
            implementation(libs.jetbrains.compose.resources)
            implementation(libs.jetbrains.compose.material3)
            implementation(libs.jetbrains.compose.material3.adaptive)
            implementation(libs.jetbrains.compose.material3.adaptive.layout)
            implementation(libs.jetbrains.compose.material.icons.extended)
            implementation(libs.jetbrains.compose.ui.backhandler)
            implementation(libs.jetbrains.compose.ui.tooling.preview)
            implementation(libs.navigation.compose)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation(libs.kotlinx.immutableCollections)
            implementation(libs.kotlinx.datetime)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
            implementation(libs.ktor.logging)
            implementation(libs.coil3)
            implementation(libs.coil3.compose)
            implementation(libs.coil3.network)
            implementation(libs.richeditor.compose)
            // Drag-to-reorder list (Calvin-LL/Reorderable) — the Poll composer's
            // option rows. Also declared in homebase-core for the Desktop
            // distributable's repackaged platform JAR (see the markdown note below
            // for the same transitive-strip reason).
            implementation(libs.reorderable)
            // mikepenz read-only markdown renderer (m3 styling; remote images render as
            // links, never fetched). m3 ships commonMain +
            // android/jvm/ios/wasmJs, so no per-target block is needed.
            //
            // The CORE artifact is declared explicitly because MarkdownRenderer.kt
            // imports com.mikepenz.markdown.annotator.{annotatorSettings,
            // buildMarkdownAnnotatedString}, which live in the core module — a
            // first-order use, not merely a transitive of m3/coil3. Without this
            // line the core only reached the compile classpath transitively; the
            // Desktop distributable (which consumes homebase-chat via a repackaged
            // platform JAR in desktopApp, see homebase-core below) dropped it at
            // runtime → NoClassDefFoundError com/mikepenz/markdown/annotator/
            // AnnotatorSettingsKt at first render.
            implementation(libs.markdown.renderer)
            implementation(libs.markdown.renderer.m3)
            implementation(libs.markdown.renderer.code)
            implementation(libs.filekit.core)
            implementation(libs.filekit.dialogs.compose)
        }
        // Android + Apple share one webrtc-kmp engine; webrtc-kmp has no JVM variant, so it cannot live in commonMain.
        val webrtcKmpMain = create("webrtcKmpMain") {
            dependsOn(commonMain.get())
            dependencies { implementation(libs.webrtc.kmp) }
        }
        // Everything but the web: okio's openZip needs zlib, which wasmJs lacks, and the web draws motion clips' frames itself.
        val nonWebMain = create("nonWebMain") { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(nonWebMain)
        jvmMain.get().dependsOn(nonWebMain)
        nativeMain.get().dependsOn(nonWebMain)
        val nonWebTest = create("nonWebTest") { dependsOn(commonTest.get()) }
        getByName("androidHostTest").dependsOn(nonWebTest)
        jvmTest.get().dependsOn(nonWebTest)
        nativeTest.get().dependsOn(nonWebTest)
        androidMain.get().dependsOn(webrtcKmpMain)
        appleMain.get().dependsOn(webrtcKmpMain)
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.robolectric)
            implementation(libs.androidx.ui.test.junit4)
            implementation(libs.androidx.ui.test.manifest)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
            implementation(libs.androidx.media3.exoplayer)
            implementation(libs.androidx.media3.exoplayer.hls)
            implementation(libs.androidx.media3.ui)
            implementation(libs.androidx.ui.tooling)
            implementation(libs.play.services.location)
            // On-device subject segmentation for the "Remove background" sticker tool.
            // Model is downloaded via Google Play services (not bundled) → ~0 APK cost.
            implementation(libs.mlkit.subject.segmentation)
        }
        appleMain.dependencies {
            implementation(libs.ktor.client.darwin)
            implementation(libs.ktor.server.core)
            implementation(libs.ktor.server.cio)
        }
        jvmMain.dependencies {
            implementation(libs.vlcj.get().toString()) {
                // jna-jpms is a second copy of com.sun.jna that Gradle cannot dedupe
                // against jna; two versions leave Conveyor's native-library extraction
                // with one libjnidispatch that mismatches whichever copy loads first.
                exclude(group = "net.java.dev.jna", module = "jna-jpms")
                exclude(group = "net.java.dev.jna", module = "jna-platform-jpms")
            }
            implementation(libs.jna)
            implementation(libs.jna.platform)
            implementation(libs.composemediaplayer)
            implementation(libs.webrtc.java)
            implementation(libs.multiplatform.settings)
            listOf("macos-aarch64", "macos-x86_64", "windows-x86_64", "linux-x86_64", "linux-aarch64").forEach {
                runtimeOnly("${libs.webrtc.java.get().module}:${libs.versions.webrtcJava.get()}:$it")
            }
        }
        // Uncomment when enabling the wasmJs target (post-pre-flight),
        // paired with the `wasmJs { browser() }` block above.
        // ktor-client-js provides the browser engine (fetch/WebSocket).
        wasmJsMain.dependencies {
            implementation(libs.ktor.client.js)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.jetbrains.compose.ui.test)
            // Composing a real composer field pulls koinInject<UserPreferences>, which a test can
            // only satisfy by building one over a Settings.
            implementation(libs.multiplatform.settings)
        }
        jvmTest.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.sqldelight.sqlite.driver.get().toString()) {
                exclude(group = "org.xerial", module = "sqlite-jdbc")
            }
            implementation(libs.sqlite.jdbc.crypt)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
            implementation(libs.okio.fakefilesystem)
            implementation(libs.androidx.navigationevent)
            implementation(libs.androidx.navigationevent.compose)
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

// Create platform-specific JARs that only include native libs for that platform

// Define a custom attribute to identify the target platform
val targetPlatformAttribute = Attribute.of("targetPlatform", String::class.java)

val platformConfigs = mapOf(
    "LinuxX64" to "linux-x64",
    "LinuxArm64" to "linux-arm64",
    "MacosX64" to "macos-x64",
    "MacosArm64" to "macos-arm64",
    "WindowsX64" to "windows-x64"
)

val platformJarTasks = mutableListOf<TaskProvider<Jar>>()

platformConfigs.forEach { (platformName, resourcePath) ->
    val taskName = "jvmJar$platformName"

    // Create the JAR task
    val jarTask = tasks.register<Jar>(taskName) {
        // Get the base jvmJar task
        val baseJar = tasks.named<Jar>("jvmJar")

        // Copy all compiled classes from the base JAR
        from(baseJar.map { zipTree(it.archiveFile) }) {
            exclude("ffmpeg/**")  // Exclude all ffmpeg directories
        }

        // Add only the platform-specific ffmpeg resources
        from(kotlin.sourceSets.named("jvmMain").map { sourceSet ->
            sourceSet.resources.sourceDirectories.files.map { dir ->
                fileTree(dir) {
                    include("ffmpeg/$resourcePath/**")
                }
            }
        })

        archiveClassifier.set(platformName.lowercase())

        // Make this task depend on the base jvmJar
        dependsOn(baseJar)
    }

    platformJarTasks.add(jarTask)

    // Create a consumable configuration for this platform
    val configurationName = "jvmJar$platformName"
    configurations.create(configurationName) {
        isCanBeConsumed = true
        isCanBeResolved = false
        attributes {
            attribute(targetPlatformAttribute, platformName)
        }
    }

    // Add the JAR as an artifact to the configuration
    artifacts.add(configurationName, jarTask)
}

// Ensure all platform JARs are built when building the module
tasks.named("assemble") {
    dependsOn(platformJarTasks)
}

// Also wire them up to the jvmJar task for good measure
tasks.named("jvmJar") {
    finalizedBy(platformJarTasks)
}

// Without this the CI log shows a bare AssertionError, not its message.
tasks.withType<Test>().configureEach {
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
}

// commonTest's Compose UI tests are Skiko-backed and don't run on the mocked Android host classpath,
// so the Android host run is limited to the Android-only tests until those move to jvmTest/.
tasks.withType<Test>().matching { it.name == "testAndroidHostTest" }.configureEach {
    filter {
        includeTestsMatching("org.webrtc.*")
        includeTestsMatching("id.homebase.chat.widget.ComposerSelectionToolbarTest")
        includeTestsMatching("id.homebase.chat.widget.LinkLongPressTest")
        includeTestsMatching("id.homebase.chat.widget.PressShrinkTest")
        includeTestsMatching("id.homebase.chat.services.calling.WebRtcKmpConfigurationTest")
    }
}
