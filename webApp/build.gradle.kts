import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Properties
import org.apache.tools.ant.filters.ReplaceTokens
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.targets.js.webpack.KotlinWebpack
import org.jetbrains.kotlin.gradle.targets.js.webpack.KotlinWebpackConfig

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

// wasm-opt with Kotlin's default pass list (--type-ssa, -O3 four times over, --type-merging, -Oz)
// peaked at 10.3 GB RSS on this app (measured 2026-08-31). Next to the 8 GB Gradle and Kotlin
// daemons, that OOM-killed every CI image build on GitHub's 16 GB runners - surfacing as
// "The operation was canceled" mid compileProductionExecutableKotlinWasmJsOptimize. The lighter
// pass list below measured 4.4 GB peak and ran 3x faster on the same input, costing ~9% output
// size (22.2 MB -> 24.2 MB). Feature and safety flags are identical to Kotlin's defaults; only
// the optimization passes changed. Revisit if binaryen or the runners change shape.
tasks.withType<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenExec>().configureEach {
    binaryenArgs = mutableListOf(
        "--enable-gc",
        "--enable-reference-types",
        "--enable-exception-handling",
        "--enable-bulk-memory",
        "--enable-nontrapping-float-to-int",
        "--closed-world",
        "--no-inline=kotlin.wasm.internal.throwValue",
        "--no-inline=kotlin.wasm.internal.getKotlinException",
        "--no-inline=kotlin.wasm.internal.jsToKotlinStringAdapter",
        "--inline-functions-with-loops",
        "--traps-never-happen",
        "--fast-math",
        "-O2",
        "--gufa",
        "-Oz",
    )
    if (name == productionOptimizeTask) keepWasmCrashSymbols()
}

// A production .wasm has no function names, so a trap reports only `wasm-function[N]:0xOFF`. The
// optimizer run that makes the shipped binary also writes names (-g) and a source map, and the
// names are then cut from the shipped copy, which changes no function index or code offset. They
// must come from that same run: two wasm-opt runs on one input are not byte-identical. Adds
// ~0.5 GB to wasm-opt's peak (5.4 GB measured 2026-10-08). See WASM_CRASH_SYMBOLS.md.
val productionOptimizeTask: String get() = "compileProductionExecutableKotlinWasmJsOptimize"
val wasmSymbolsWorkDir: File get() = layout.buildDirectory.dir("wasm-symbols").get().asFile

fun org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenExec.keepWasmCrashSymbols() {
    // Kotlin 2.4 sets inputFiles and leaves the deprecated inputFileProperty empty. A closed-world
    // build links one .wasm, which is what these symbols assume; singleFile fails loudly otherwise.
    val linkedWasm = inputFiles
    val workDir = wasmSymbolsWorkDir
    val binaryenInputMap = File(workDir, "binaryen-input.wasm.map")
    val namedWasm = File(workDir, "chat-kmp-webApp.wasm")
    val namedMap = File(workDir, "chat-kmp-webApp.wasm.map")
    val optimizedDir = outputDirectory

    binaryenArgs = (binaryenArgs + listOf(
        "-g",
        "--input-source-map", binaryenInputMap.path,
        "--output-source-map", namedMap.path,
    )).toMutableList()
    outputs.dir(workDir)

    doFirst {
        // binaryen asserts on the null sourcesContent entries Kotlin writes. parseText, not parse(File):
        // over 2 MB, parse(File) switches to a reader parser that overruns its 10,000-char buffer.
        workDir.mkdirs()
        val kotlinMap = File(linkedWasm.singleFile.path + ".map")
        @Suppress("UNCHECKED_CAST")
        val map = groovy.json.JsonSlurper().parseText(kotlinMap.readText()) as MutableMap<String, Any?>
        map.keys.retainAll(listOf("version", "sources", "names", "mappings"))
        binaryenInputMap.writeText(groovy.json.JsonOutput.toJson(map))
    }
    doLast {
        fun leb(bytes: ByteArray, start: Int): Pair<Int, Int> {
            var value = 0
            var shift = 0
            var at = start
            while (true) {
                val b = bytes[at++].toInt() and 0xff
                value = value or ((b and 0x7f) shl shift)
                if (b < 0x80) return value to at
                shift += 7
            }
        }

        val shippedWasm = optimizedDir.file(linkedWasm.singleFile.name).get().asFile
        val bytes = shippedWasm.readBytes()
        shippedWasm.copyTo(namedWasm, overwrite = true)
        val out = ByteArrayOutputStream(bytes.size)
        out.write(bytes, 0, 8)
        var at = 8
        while (at < bytes.size) {
            val (size, payload) = leb(bytes, at + 1)
            val end = payload + size
            val isNameSection = bytes[at].toInt() == 0 && leb(bytes, payload).let { (len, nameAt) ->
                String(bytes, nameAt, len, Charsets.UTF_8) == "name"
            }
            if (!isNameSection) out.write(bytes, at, end - at)
            at = end
        }
        shippedWasm.writeBytes(out.toByteArray())
    }
}

// Files the symbols under the content-hashed name webpack gave the shipped .wasm, which is the name
// a production stack trace shows. dist/wasmJs/symbols is a sibling of the deployed directory.
val collectWasmCrashSymbols = tasks.register("collectWasmCrashSymbols") {
    val workDir = wasmSymbolsWorkDir
    // The optimizer's output directory, not a file in it: the file's name comes from the linked
    // .wasm, which only exists once the link task has run.
    val optimizedDir = tasks.named<org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenExec>(
        productionOptimizeTask
    ).flatMap { it.outputDirectory }
    val distDir = layout.buildDirectory.dir("dist/wasmJs/productionExecutable").get().asFile
    val symbolsDir = layout.buildDirectory.dir("dist/wasmJs/symbols").get().asFile
    dependsOn("wasmJsBrowserDistribution")
    inputs.dir(optimizedDir)
    inputs.dir(workDir)
    outputs.dir(symbolsDir)

    doLast {
        val shipped = optimizedDir.get().asFile.listFiles().orEmpty()
            .single { it.extension == "wasm" }.readBytes()
        val deployed = distDir.listFiles().orEmpty().filter {
            it.extension == "wasm" && it.length() == shipped.size.toLong() &&
                it.readBytes().contentEquals(shipped)
        }
        val hash = deployed.singleOrNull()?.nameWithoutExtension
            ?: error("Expected exactly one copy of the optimized .wasm in $distDir, found ${deployed.size}")
        symbolsDir.deleteRecursively()
        symbolsDir.mkdirs()
        File(workDir, "chat-kmp-webApp.wasm").copyTo(File(symbolsDir, "$hash.wasm"))
        File(workDir, "chat-kmp-webApp.wasm.map").copyTo(File(symbolsDir, "$hash.wasm.map"))
    }
}

tasks.matching { it.name == "wasmJsBrowserDistribution" }.configureEach {
    finalizedBy(collectWasmCrashSymbols)
}

// Sub-path mount support. Pass -PpublicPath=/apps/chat/ to host the bundle under a sub-path
// (odin-core's CI does this); defaults to "/" for standalone runs. The normalized value flows to:
//   - webpack `output.publicPath` (via the generated webpack.config.d/00-publicPath.js)
//   - the <base href> injected into index.html (via processResources token substitution)
//   - the dev-server historyApiFallback rewrite (devserver.js reads globalThis.WEBAPP_PUBLIC_PATH)
//   - the YouAuth redirect URI at runtime (RedirectConfig.web.kt reads document.baseURI)
val publicPath: String = (providers.gradleProperty("publicPath").orNull ?: "/").let { raw ->
    val withLeading = if (raw.startsWith("/")) raw else "/$raw"
    if (withLeading.endsWith("/")) withLeading else "$withLeading/"
}

val generateWebpackPublicPathConfig = tasks.register("generateWebpackPublicPathConfig") {
    val outFile = layout.projectDirectory.file("webpack.config.d/00-publicPath.js").asFile
    inputs.property("publicPath", publicPath)
    outputs.file(outFile)
    doLast {
        outFile.parentFile.mkdirs()
        outFile.writeText(
            """
            // AUTO-GENERATED by webApp/build.gradle.kts from -PpublicPath. Do not edit.
            // The alphabetic 00- prefix ensures this file is loaded before sibling config.d files.
            globalThis.WEBAPP_PUBLIC_PATH = '$publicPath';
            config.output = Object.assign({}, config.output, { publicPath: '$publicPath' });
            """.trimIndent() + "\n"
        )
    }
}

// HtmlWebpackPlugin owns index.html so it can substitute the content-hashed bundle filename into
// the bootstrap script. We pull index.html OUT of the resource pipeline (so it's not also copied
// into processedResources -> dist) and instead pre-substitute @PUBLIC_PATH@ into a template under
// build/generated, which HtmlWebpackPlugin reads as its template input.
val htmlTemplateDir = layout.buildDirectory.dir("generated/html-template")
val generateHtmlTemplate = tasks.register<Copy>("generateHtmlTemplate") {
    from(layout.projectDirectory.file("src/wasmJsMain/resources/index.html"))
    into(htmlTemplateDir)
    inputs.property("publicPath", publicPath)
    filter<ReplaceTokens>("tokens" to mapOf("PUBLIC_PATH" to publicPath))
}

// The .wasm is content-hashed but composeResources/*.cvr are not, and each string accessor compiled
// into the .wasm is a byte offset into its .cvr. A browser that serves a cached .cvr from the
// previous deploy reads misaligned records, and the string load fails. This key goes on every
// resource URL (main.wasm.kt), so a resource change is a new URL.
val webResourcesVersionDir = layout.buildDirectory.dir("generated/webResourcesVersion/kotlin")
val generateWebResourcesVersion = tasks.register("generateWebResourcesVersion") {
    val resources = files(
        rootProject.subprojects.map { it.layout.projectDirectory.dir("src") }
    ).asFileTree.matching { include("*/composeResources/**") }
    val composeVersion = libs.versions.composeMultiplatform.get()
    val outFile = webResourcesVersionDir.map { it.file("id/homebase/app/WebResourcesVersion.kt") }
    val root = rootDir
    inputs.files(resources).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("composeVersion", composeVersion)
    outputs.file(outFile)
    doLast {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(composeVersion.toByteArray())
        resources.files.sortedBy { it.relativeTo(root).invariantSeparatorsPath }.forEach { file ->
            digest.update(file.relativeTo(root).invariantSeparatorsPath.toByteArray())
            digest.update(file.readBytes())
        }
        val version = digest.digest().take(8).joinToString("") { "%02x".format(it) }
        val packageByModule = HashMap<File, String>()
        val tables = resources.files.mapNotNull { file ->
            val rel = file.relativeTo(root).invariantSeparatorsPath.split("/")
            val srcAt = rel.indexOf("src")
            val valuesDir = rel.getOrNull(srcAt + 3)
            if (file.extension != "xml" || rel.getOrNull(srcAt + 2) != "composeResources" ||
                valuesDir == null || !valuesDir.startsWith("values")) return@mapNotNull null
            val module = File(root, rel.take(srcAt).joinToString("/"))
            val pkg = packageByModule.getOrPut(module) {
                Regex("""packageOfResClass\s*=\s*"([^"]+)"""")
                    .find(File(module, "build.gradle.kts").readText())?.groupValues?.get(1)
                    ?: error("No packageOfResClass in ${module.name}/build.gradle.kts")
            }
            "composeResources/$pkg/$valuesDir/${file.nameWithoutExtension}.${rel[srcAt + 1]}.cvr"
        }.sorted()
        val tableLiterals = tables.joinToString(",\n") { "    \"$it\"" }
        outFile.get().asFile.apply {
            parentFile.mkdirs()
            writeText(
                "package id.homebase.app\n\ninternal const val WEB_RESOURCES_VERSION = \"$version\"\n\n" +
                    "internal val WEB_RESOURCE_TABLES = listOf(\n$tableLiterals,\n)\n"
            )
        }
    }
}

// The web bundle has no build number, so its version names the commit it was built from.
val webVersionDir = layout.buildDirectory.dir("generated/webVersion/kotlin")
val generateWebVersion = tasks.register("generateWebVersion") {
    val majorMinor = Properties().apply { rootProject.file("gradle/version.properties").reader().use(::load) }
        .getProperty("version.name").split(".").take(2).joinToString(".")
    val commit = providers.exec {
        commandLine("git", "log", "-1", "--abbrev=9", "--format=%h, %cs")
        isIgnoreExitValue = true
    }.standardOutput.asText.map { it.trim() }
    val outFile = webVersionDir.map { it.file("id/homebase/app/WebVersion.kt") }
    inputs.property("majorMinor", majorMinor)
    inputs.property("commit", commit)
    outputs.file(outFile)
    doLast {
        val name = commit.get().takeIf { it.isNotEmpty() }?.let { "$majorMinor web $it" } ?: "$majorMinor web"
        outFile.get().asFile.apply {
            parentFile.mkdirs()
            writeText("package id.homebase.app\n\ninternal const val WEB_VERSION_NAME = \"$name\"\n")
        }
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        binaries.executable()
        browser {
            commonWebpackConfig {
                outputFileName = "homebase-app.js"
                devServer = (devServer ?: KotlinWebpackConfig.DevServer()).apply {
                    static(project.projectDir.path)
                }
            }
        }
    }

    applyDefaultHierarchyTemplate()

    sourceSets.matching { it.name.startsWith("wasmJs") }.configureEach {
        languageSettings.optIn("kotlin.js.ExperimentalWasmJsInterop")
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":homebase-common"))
            implementation(project(":homebase-chat"))
            implementation(project(":homebase-core"))

            implementation(libs.jetbrains.compose.runtime)
            implementation(libs.jetbrains.compose.foundation)
            implementation(libs.jetbrains.compose.resources)
            implementation(libs.jetbrains.compose.material3)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.navigation.compose)
            implementation(libs.koin.core)

        }
        wasmJsMain {
            kotlin.srcDir(generateWebResourcesVersion.map { webResourcesVersionDir.get() })
            kotlin.srcDir(generateWebVersion.map { webVersionDir.get() })
        }
        wasmJsMain.dependencies {
            // Used by webpack.config.d/html-plugin.js to inject the (content-hashed) bundle
            // filename into index.html. Webpack-only — never reaches the wasm output.
            implementation(devNpm("html-webpack-plugin", "5.6.0"))
        }
    }
}

tasks.named<Copy>("wasmJsProcessResources") {
    // index.html is owned by HtmlWebpackPlugin (see generateHtmlTemplate). Excluding it here
    // prevents a second copy from landing in dist/ alongside the HtmlWebpackPlugin output.
    exclude("index.html")
}

tasks.withType<KotlinWebpack>().configureEach {
    dependsOn(generateWebpackPublicPathConfig, generateHtmlTemplate)
}

