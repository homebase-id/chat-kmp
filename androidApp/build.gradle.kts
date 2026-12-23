import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.googleServices)
    alias(libs.plugins.playPublisherPlugin)
    alias(libs.plugins.firebaseCrashlytics)
}

val versionProps = Properties()
versionProps.load(rootProject.file("gradle/version.properties").inputStream())

play {
    track.set("internal")
    serviceAccountCredentials.set(file("../google-play-key.json"))
}

android {
    namespace = "id.homebase.feed"
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) { minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt() }
    }

    defaultConfig {
        applicationId = "id.homebase.feed"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = (project.findProperty("VERSION_CODE") as String?)?.toInt()
            ?: versionProps.getProperty("version.code.base").toInt()
        versionName = project.findProperty("VERSION_NAME") as String?
            ?: versionProps.getProperty("version.name")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Our GlobalCoroutineExceptionHandler is registered via a ServiceLoader
            // file at this path, which collides with the one kotlinx-coroutines-android
            // ships (AndroidExceptionPreHandler). Concatenate them so BOTH handlers
            // survive packaging instead of one silently winning the merge.
            merges += "META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler"
        }
    }

    signingConfigs {
        getByName("debug") {
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            storeFile = file("../buildsystem/debug.keystore")
            storePassword = "android"
        }
        create("release") {
            val keystorePath = System.getenv("SIGNING_KEYSTORE_FILE_PATH")

            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            } else {
                storeFile = file("../buildsystem/debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        create("dev") {
            storeFile = file("../buildsystem/keystore-dev")
            storePassword = System.getenv("SIGNING_STORE_PASSWORD")
            keyAlias = "homebase-dev"
            keyPassword = System.getenv("SIGNING_KEY_PASSWORD")

        }
    }

    buildTypes {
        release {
            // Enables code shrinking and optimization. Identifier obfuscation is
            // turned off via -dontobfuscate in proguard-rules.pro.
            isMinifyEnabled = true

            // Enables resource shrinking, which is performed by the
            // Android Gradle plugin.
            isShrinkResources = true

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )

            signingConfig = signingConfigs.getByName("release")
        }

        create("dev") {
            applicationIdSuffix = ".dev"
            // homebase-imageresize is a plain Android library with only debug/release variants.
            matchingFallbacks += listOf("release")

            // Enables code shrinking and optimization. Identifier obfuscation is
            // turned off via -dontobfuscate in proguard-rules.pro.
            isMinifyEnabled = true

            // Enables resource shrinking, which is performed by the
            // Android Gradle plugin.
            isShrinkResources = true

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )

            signingConfig = signingConfigs.getByName("dev")
        }

        // Release code on the debug app's id and key, so it installs over a signed-in debug app (see OPTIMIZE.md).
        create("benchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            matchingFallbacks += listOf("release")
            // Recording a baseline profile needs source names, so no R8.
            val recordProfile = project.hasProperty("recordProfile")
            isMinifyEnabled = !recordProfile
            isShrinkResources = !recordProfile
            signingConfig = signingConfigs.getByName("debug")
            configure<com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension> { mappingFileUploadEnabled = false }
        }

        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")

        }
    }
    // The debug app's name and icon, so the benchmark build can't pass for the store app.
    sourceSets.getByName("benchmark").res.srcDir("src/debug/res")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(project(":homebase-common"))
    implementation(project(":homebase-core"))
    implementation(project(":homebase-chat"))
    implementation(project(":homebase-photobase"))

    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.core.telecom)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.ui)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.jetbrains.compose.material3)
    implementation(libs.jetbrains.compose.material.icons.extended)
    implementation(libs.android.material)

    implementation(libs.koin.core)
    implementation(libs.koin.android)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.sqldelight.android.driver)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.filekit.dialogs.compose)
    implementation(libs.richeditor.compose)
    implementation(libs.jetbrains.compose.resources)
    implementation(libs.kermit)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.sharetarget)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.crashlytics)
    // Native (NDK) crash capture: installs Google's async-signal-safe signal handler so
    // native crashes (e.g. a SQLCipher SIGSEGV/SIGABRT) — which the JVM uncaught handler
    // in GlobalCrashHandler can never see — are recorded and reflected by
    // didCrashOnPreviousExecution(). Prebuilt artifact; no NDK/CMake build on our side.
    implementation(libs.firebase.crashlytics.ndk)

    debugImplementation(libs.androidx.ui.tooling)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
