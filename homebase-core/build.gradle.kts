import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.sqldelight)
    alias(libs.plugins.kotlinSerialization)
}

sqldelight {
    // Necessary to fix Gradle intellij build error => Collection is Empty.
    databases {
        create("Dummy") {
            packageName = "id.homebase.dummy"
        }
    }
}

kotlin {
    applyDefaultHierarchyTemplate()

    sourceSets.matching { it.name.startsWith("wasmJs") }.configureEach {
        languageSettings.optIn("kotlin.js.ExperimentalWasmJsInterop")
    }
    sourceSets.matching { it.name.endsWith("Test") }.configureEach {
        languageSettings.optIn("kotlinx.coroutines.ExperimentalCoroutinesApi")
    }

    android {
        namespace = "id.homebase.core"
        compileSdk {
            version = release(libs.versions.android.compileSdk.get().toInt()) { minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt() }
        }
        minSdk = libs.versions.android.minSdk.get().toInt()
        withHostTest {}
        withDeviceTest {}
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
            baseName = "ComposeApp"
            isStatic = true
            linkerOpts("-lz", "-lbz2", "-liconv")

            freeCompilerArgs += listOf("-Xbinary=bundleId=id.homebase.core")
            // CI-only escape hatch for the release-link OOM (build-mobile-release-prod.yml
            // sets the property). DevirtualizationAnalysis is the K/N LTO phase whose
            // call-graph condensation holds ~5.1 GB live during
            // linkReleaseFrameworkIosArm64 (MAT dominator analysis of run 27407420160's
            // heap dump) — far beyond the 7 GB macos-15 runner. Disabling it is a
            // supported configuration: the compiler runs the same phase with
            // disable = !optimize (TopLevelPhases.kt), DevirtualizationPhase then finds no
            // devirtualizedCallSite annotations and no-ops, DCE falls back to
            // "conservatively assume the worst" for virtual calls (sound, keeps more
            // code), and EscapeAnalysis — which for a framework already refuses to unfold
            // non-devirtualized call sites — degrades to pessimistic lifetimes.
            // Trade-off: a somewhat larger, slower binary; local/dev builds are unaffected.
            // RemoveRedundantCallsToStaticInitializersPhase: without devirtualization its call graph
            // grew to 11.8 GB live and 54 min (IOS_RELEASE_LINK_OOM.md); debug builds skip it too.
            if (buildType == org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE &&
                providers.gradleProperty("homebase.native.disableDevirtualization").orNull == "true"
            ) {
                freeCompilerArgs += "-Xdisable-phases=DevirtualizationAnalysis,RemoveRedundantCallsToStaticInitializersPhase"
            }
            // Only the Kotlin API Swift uses gets ObjC bridges: a Swift call to anything else fails to
            // compile until it is added to the list. Every exported member is a DCE root, so the full
            // export gave LLVM a 19% bigger framework to compile (IOS_RELEASE_LINK_OOM.md). Debug uses it
            // too, so Xcode shows a missing entry at once. The input line relinks when only the list changes.
            val objcEntryPoints = project.file("objc-entry-points.txt")
            freeCompilerArgs += "-Xbinary=objcExportEntryPointsPath=${objcEntryPoints.absolutePath}"
            linkTaskProvider.configure { inputs.file(objcEntryPoints).withPropertyName("objcExportEntryPoints") }
            export(project(":homebase-api"))
            export(project(":homebase-common"))
            export(project(":image-editor-ui"))
            export(libs.kmpnotifier)
        }
    }

    compilerOptions {
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
        optIn.add("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
    }

    sourceSets {
        val nonWebMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                // composenativewebview has no wasmJs artifact — must stay off commonMain.
                implementation(libs.composenativewebview)
            }
        }
        androidMain.get().dependsOn(nonWebMain)
        jvmMain.get().dependsOn(nonWebMain)
        nativeMain.get().dependsOn(nonWebMain)

        val skiaMain = create("skiaMain") { dependsOn(commonMain.get()) }
        jvmMain.get().dependsOn(skiaMain)
        nativeMain.get().dependsOn(skiaMain)
        wasmJsMain.get().dependsOn(skiaMain)

        commonMain.dependencies {
            // Use api so it can be exported to Swift
            api(project(":homebase-api"))
            api(project(":homebase-common"))
            api(project(":image-editor-ui"))
            // `api` (not implementation): upload types appear in core's public API (Vault/Moments
            // senders, etc.) used by the app modules, so they must be transitively visible.
            api(project(":homebase-upload"))
            implementation(project(":homebase-auth"))
            implementation(project(":homebase-chat"))
            implementation(project(":homebase-photobase"))

            implementation(libs.ktor.client.core)
            implementation(libs.jetbrains.compose.runtime)
            implementation(libs.jetbrains.compose.foundation)
            implementation(libs.jetbrains.compose.ui.backhandler)
            implementation(libs.jetbrains.compose.resources)
            implementation(libs.jetbrains.compose.material3)
            implementation(libs.jetbrains.compose.material.icons.extended)
            implementation(libs.jetbrains.compose.material3.adaptive)
            // desktopApp strips homebase-chat's transitive deps, so the pane scaffold classes
            // reach the desktop runtime classpath only if a module core depends on declares them.
            implementation(libs.jetbrains.compose.material3.adaptive.layout)
            implementation(libs.jetbrains.compose.ui.backhandler)
            implementation(libs.jetbrains.compose.ui.tooling.preview)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation(libs.filekit.core)
            implementation(libs.filekit.dialogs.compose)
            implementation(libs.atomicfu)
            implementation(libs.kotlinx.immutableCollections)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.datetime)
            implementation(libs.kotlinx.io.core)
            implementation(libs.kermit)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.cryptography.core)
            implementation(libs.cryptography.provider.optimal)
            implementation(libs.sqldelight.runtime)
            implementation(libs.sqldelight.coroutines.extensions)
            implementation(libs.navigation.compose)
            implementation(libs.koin.core)
            implementation(libs.koin.compose)
            implementation(libs.koin.compose.viewmodel)
            implementation(libs.multiplatform.settings)
            implementation(libs.richeditor.compose)
            // Drag-to-reorder list (Calvin-LL/Reorderable) — declared here as well as
            // in homebase-chat (its actual home) for the SAME Desktop transitive-strip
            // reason documented for the markdown renderer below; the Poll composer's
            // ReorderableColumn would otherwise NoClassDefFoundError on Desktop.
            implementation(libs.reorderable)
            // mikepenz markdown renderer — declared here, not only in homebase-chat
            // (its actual home), for the SAME reason richeditor is duplicated above:
            // desktopApp consumes homebase-chat via a repackaged per-platform JAR
            // (desktopApp/build.gradle.kts `jvmJarMacosArm64` etc.) that carries only
            // homebase-chat's own classes and STRIPS its external transitive deps.
            // So the renderer's core/m3/coil3 artifacts never reach the Desktop
            // runtime through homebase-chat. homebase-core, by contrast, is consumed
            // by desktopApp as a normal JVM project dependency with full metadata, so
            // listing them here puts them on the Desktop classpath and fixes the
            // NoClassDefFoundError com/mikepenz/markdown/annotator/AnnotatorSettingsKt
            // at first markdown render. (Android/iOS/Web were always fine — they
            // consume homebase-chat normally and got these transitively.)
            implementation(libs.markdown.renderer)
            implementation(libs.markdown.renderer.m3)
            implementation(libs.markdown.renderer.code)
            implementation(libs.markdown.renderer.coil3)
            implementation(libs.filekit.dialogs.compose)
        }
        nativeMain.dependencies {
            implementation(libs.ktor.client.darwin)
            implementation(libs.sqldelight.native.driver)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.webkit)
            implementation(libs.koin.android)
            implementation(libs.play.app.update)
        }
        jvmMain.dependencies {
                implementation(libs.conveyor.control)
                // Declared here because desktopApp consumes homebase-chat as a repackaged jar that strips its external deps.
                implementation(libs.webrtc.java)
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
        getByName("androidDeviceTest").dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlin.testJunit)
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.junit)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.kotlinx.datetime)
            implementation(libs.ktor.client.mock)
            implementation(libs.jetbrains.compose.ui.test)
            implementation(libs.okio.fakefilesystem)
        }
        // homebase-api's shared test photos, not a copy of them.
        jvmTest.get().resources.srcDir(rootProject.file("homebase-api/src/testPhotos"))
        jvmTest.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.koin.test)
            implementation(libs.androidx.navigationevent)
            implementation(libs.androidx.navigationevent.compose)
        }
        iosTest.dependencies {
            implementation(libs.sqldelight.native.driver)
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

// The web bundle has no build number: its version names the commit it was built from, and that commit's date.
val generateWebVersion = tasks.register("generateWebVersion") {
    val outputDir = layout.buildDirectory.dir("generated/webVersion")
    val repoDir = rootDir
    val majorMinor = rootProject.file("gradle/version.properties").readLines()
        .first { it.startsWith("version.name=") }.substringAfter("=").split(".").take(2).joinToString(".")
    outputs.dir(outputDir)
    // HEAD isn't a declared input; an unchanged file keeps the compile up to date.
    outputs.upToDateWhen { false }
    doLast {
        fun git(vararg args: String) = runCatching {
            val process = ProcessBuilder("git", *args).directory(repoDir).redirectErrorStream(true).start()
            process.inputStream.bufferedReader().readText().trim().takeIf { process.waitFor() == 0 }
        }.getOrNull()
        val commit = git("rev-parse", "--short=9", "HEAD")
        val date = git("log", "-1", "--format=%cs", "HEAD")
        val name = if (commit != null && date != null) "$majorMinor web $commit, $date" else "$majorMinor web"
        val file = outputDir.get().file("id/homebase/core/di/WebVersion.kt").asFile
        val text = "package id.homebase.core.di\n\ninternal const val WEB_VERSION_NAME = \"$name\"\n"
        if (!file.exists() || file.readText() != text) {
            file.parentFile.mkdirs()
            file.writeText(text)
        }
    }
}

kotlin.sourceSets.named("wasmJsMain") {
    kotlin.srcDir(generateWebVersion)
}

// `withHostTest {}` is enabled above so AGP 9.2 stops warning about commonTest
// with no Android host-test runner. However, most commonTest files here use
// `runComposeUiTest {}` (compose-ui-test), which resolves to a Skiko-backed
// implementation on JVM but hits null-returning Android API stubs when run
// against the mocked Android host-test classpath. Disable the task until
// those tests are migrated to jvmTest/.
tasks.matching { it.name == "testAndroidHostTest" }.configureEach {
    enabled = false
}

// The compose-resources plugin leaves this device-test copy task's outputDirectory unset; the tests use no resources.
tasks.matching { it.name == "copyAndroidDeviceTestComposeResourcesToAndroidAssets" }.configureEach {
    enabled = false
}
