import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val nexusVersionName = providers.environmentVariable("NEXUS_VERSION_NAME").orElse("0.8.18").get()
val nexusVersionCode = providers.environmentVariable("NEXUS_VERSION_CODE").orNull?.toIntOrNull() ?: 26
val nexusSigningStoreFile = providers.environmentVariable("NEXUS_SIGNING_STORE_FILE").orNull
val nexusSigningStorePassword = providers.environmentVariable("NEXUS_SIGNING_STORE_PASSWORD").orNull
val nexusSigningKeyAlias = providers.environmentVariable("NEXUS_SIGNING_KEY_ALIAS").orNull
val nexusSigningKeyPassword = providers.environmentVariable("NEXUS_SIGNING_KEY_PASSWORD").orNull
val nexusSigningConfigured = listOf(
    nexusSigningStoreFile, nexusSigningStorePassword, nexusSigningKeyAlias, nexusSigningKeyPassword
).all { !it.isNullOrBlank() }

// CI memory-safety job only (`-Pnexus.asan=true`): an x86_64 engine built with
// AddressSanitizer, the sanitizer runtime from the same NDK and the wrap.sh that
// preloads it. Android runs wrap.sh for debuggable apps only; phone APKs never set this.
val nexusAsan = providers.gradleProperty("nexus.asan").orNull == "true"

val voiceLibrary = layout.buildDirectory.file("nexus-voice/sherpa-onnx.aar")
val voiceAssets = layout.buildDirectory.dir("generated/nexusVoiceAssets")
val speechAssets = layout.buildDirectory.dir("generated/nexusSpeechAssets")
val speechModelDir = "nexus-speech"
val whisperSource = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc"
val speechSources = mapOf(
    "base-encoder.int8.onnx" to ("$whisperSource/base-encoder.int8.onnx" to "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11"),
    "base-decoder.int8.onnx" to ("$whisperSource/base-decoder.int8.onnx" to "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d"),
    "base-tokens.txt" to ("$whisperSource/base-tokens.txt" to "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
    "silero_vad.onnx" to ("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx" to "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"),
    "WHISPER-LICENSE" to ("https://raw.githubusercontent.com/openai/whisper/86098128c0b4f24f0e2aa2994de830614b474227/LICENSE" to "b5d65a59060e68c4ff940e1eddfa6f94b2d68fdf58ed7f4dd57721c997e35e9d"),
    "SILERO-LICENSE" to ("https://raw.githubusercontent.com/snakers4/silero-vad/446da2ad95fc90d67a3b12e12ea3f5410b9b3ec4/LICENSE" to "2e63e9a38b6e8fc0c7bc37ce174caca1862870856c6daf5697cfb785e925520b")
)

fun downloadVerified(url: String, checksum: String, destination: File) {
    fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        file.inputStream().use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    if (destination.isFile && hash(destination) == checksum) return
    destination.parentFile.mkdirs()
    val temporary = File(destination.parentFile, destination.name + ".download")
    val connection = URI.create(url).toURL().openConnection().apply {
        connectTimeout = 30_000
        readTimeout = 60_000
    }
    try {
        connection.getInputStream().use { source -> temporary.outputStream().use { source.copyTo(it) } }
        check(hash(temporary) == checksum) { "Unexpected SHA-256 for ${destination.name}" }
        Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } finally {
        temporary.delete()
    }
}

val prepareOfflineSpeech by tasks.registering {
    inputs.property("speechSources", speechSources.flatMap { listOf(it.key, it.value.first, it.value.second) })
    outputs.dir(speechAssets)
    doLast {
        val folder = speechAssets.get().dir(speechModelDir).asFile
        speechSources.forEach { (name, source) ->
            downloadVerified(source.first, source.second, File(folder, name))
        }
    }
}

val prepareOfflineVoice by tasks.registering {
    // This release supports Russian Supertonic 3 and still phonemizes Piper voices.
    val engineUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-static-link-onnxruntime-1.13.8.aar"
    val engineSha = "b22c3fc1b6a45666d28892bb2f7694beeb77a8362d7ebd77c1a5431ec9435471"
    val dmitriUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-ru_RU-dmitri-medium.tar.bz2"
    val dmitriSha = "c86d0803737de13d441923ff3b3f309482fab8d7af3ec85949942809eb9a3660"
    val alinaUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2"
    val alinaSha = "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427"
    val licenseUrl = "https://huggingface.co/Supertone/supertonic-3/resolve/724fb5a/LICENSE"
    val licenseSha = "0d944a9110fed9a9602d60e0423a272903e7bd21ab060490774efc77c2275e9f"
    inputs.property("voiceSources", listOf(engineUrl, engineSha, dmitriUrl, dmitriSha, alinaUrl, alinaSha, licenseUrl, licenseSha))
    outputs.file(voiceLibrary)
    outputs.dir(voiceAssets)

    doLast {
        val library = voiceLibrary.get().asFile
        downloadVerified(engineUrl, engineSha, library)
        val assetsDir = voiceAssets.get().asFile
        assetsDir.mkdirs()
        fun extractVoice(name: String, url: String, checksum: String) {
            val archive = File(library.parentFile, "$name.tar.bz2")
            downloadVerified(url, checksum, archive)
            val extract = ProcessBuilder("tar", "-xf", archive.absolutePath, "-C", assetsDir.absolutePath)
                .inheritIO().start()
            check(extract.waitFor() == 0) { "Could not extract offline voice: $name" }
        }
        extractVoice("dmitri", dmitriUrl, dmitriSha)
        extractVoice("alina", alinaUrl, alinaSha)
        downloadVerified(licenseUrl, licenseSha, File(assetsDir, "sherpa-onnx-supertonic-3-tts-int8-2026-05-11/MODEL-LICENSE"))
    }
}

android {
    namespace = "ai.hybrid.commandcenter"
    compileSdk = 36
    sourceSets.getByName("main").assets.srcDir(voiceAssets)
    sourceSets.getByName("main").assets.srcDir(speechAssets)

    defaultConfig {
        applicationId = "ai.hybrid.commandcenter"
        minSdk = 26
        targetSdk = 35
        versionCode = nexusVersionCode
        versionName = nexusVersionName
        val githubId = providers.environmentVariable("NEXUS_GITHUB_CLIENT_ID").orElse("").get()
        require(githubId.matches(Regex("[A-Za-z0-9_]*")))
        buildConfigField("String", "GITHUB_CLIENT_ID", "\"$githubId\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            if (nexusAsan) {
                abiFilters += "x86_64"
            } else {
                // Phones: arm64 only. 32-bit armeabi-v7a is not built on purpose — the
                // smallest useful models need more address space and NEON dot products.
                abiFilters += "arm64-v8a"
                // CI emulator only: an x86_64 copy of the native engine so the on-device
                // model path runs natively on the x86_64 emulator. Phone APKs stay arm64.
                if (providers.gradleProperty("nexus.emulatorAbi").orNull == "true") abiFilters += "x86_64"
            }
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                // The engine is always optimised: testers install debug APKs, and an -O0
                // llama.cpp answers many times slower (CI saw minutes per sentence).
                arguments += "-DCMAKE_BUILD_TYPE=Release"
                // 16 KB page devices (Android 15+) refuse 4 KB-aligned libraries.
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                if (nexusAsan) arguments += "-DNEXUS_ASAN=ON"
            }
        }
    }

    signingConfigs {
        create("nexusRelease") {
            if (nexusSigningConfigured) {
                storeFile = file(requireNotNull(nexusSigningStoreFile))
                storePassword = nexusSigningStorePassword
                keyAlias = nexusSigningKeyAlias
                keyPassword = nexusSigningKeyPassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            if (nexusSigningConfigured) signingConfig = signingConfigs.getByName("nexusRelease")
            isMinifyEnabled = false
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        // The CPU-specific llama.cpp backends are found by scanning nativeLibraryDir,
        // so the libraries must be extracted there on install.
        jniLibs { useLegacyPackaging = true }
    }

    if (nexusAsan) {
        sourceSets.getByName("debug") {
            jniLibs.srcDir(layout.buildDirectory.dir("asan/jniLibs").get().asFile)
            resources.srcDir("src/asan/resources")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // Robolectric's Conscrypt reads InetAddress internals when it serves TLS
                // (NEXUS Mesh tests run real mutual-TLS sockets on the JVM).
                test.jvmArgs("--add-opens=java.base/java.net=ALL-UNNAMED")
                // The Mesh host-peer E2E reads its target from the CI environment.
                listOf("MESH_LINK", "MESH_TARGET", "MESH_OUT").forEach { key ->
                    System.getenv(key)?.let { test.environment(key, it) }
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

tasks.named("preBuild") { dependsOn(prepareOfflineVoice, prepareOfflineSpeech) }

if (nexusAsan) {
    // The sanitizer runtime must come from the NDK that compiled the engine.
    val copyAsanRuntime by tasks.registering(Copy::class) {
        from(androidComponents.sdkComponents.ndkDirectory.map { ndk ->
            ndk.asFileTree.matching {
                include("toolchains/llvm/prebuilt/*/lib/clang/*/lib/linux/libclang_rt.asan-x86_64-android.so")
            }
        })
        into(layout.buildDirectory.dir("asan/jniLibs/x86_64"))
        eachFile { path = name }
        includeEmptyDirs = false
    }
    tasks.named("preBuild") { dependsOn(copyAsanRuntime) }
}

// Robolectric offline: the android-all jar arrives as a normal Gradle
// dependency (proxy-friendly, deterministic in CI) instead of Robolectric's
// own runtime fetcher.
val robolectricAndroidAll: Configuration by configurations.creating

tasks.withType<Test>().configureEach {
    val jars = robolectricAndroidAll
    val targetDir = layout.buildDirectory.dir("robolectric-android-all")
    doFirst {
        val dir = targetDir.get().asFile
        dir.mkdirs()
        jars.files.forEach { jar ->
            val copy = File(dir, jar.name)
            if (!copy.exists()) jar.copyTo(copy, overwrite = false)
        }
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", dir.absolutePath)
    }
    // `gradle :app:testDebugUnitTest -Pnexus.screenshots=true` renders the gallery;
    // CI runs without it, so screenshots never gate or slow down the build.
    if (project.findProperty("nexus.screenshots") == "true") {
        systemProperty("roborazzi.test.record", "true")
    }
}

dependencies {
    implementation(files(voiceLibrary).builtBy(prepareOfflineVoice))
    robolectricAndroidAll("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
    implementation(platform("androidx.compose:compose-bom:2025.05.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core:1.16.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    // 1.11.0 is required at runtime: LiteRT-LM 0.16.1 calls the static SendChannel.close$default
    // that 1.10.x lacks, which crashed the app when a Gemma answer finished (seen on the CI emulator).
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // On-device OCR (Apache 2.0, Google ML Kit): Latin script only — the
    // Cyrillic model is not published, which the UI states honestly.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // NEXUS Mesh pairing: QR codes are drawn with ZXing core (Apache-2.0) and scanned
    // with the Google code scanner (no camera permission; UI provided by Play services).
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Shizuku (Apache 2.0): ADB-level privileges over Binder, no root required.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // PDF text layer (Apache 2.0): real parser for Archive materials.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Kotlin metadata 2.3.0; compatible with this project's Kotlin 2.2.20 toolchain.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.16.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    testImplementation("junit:junit:4.13.2")
    // JVM screen render smoke tests: every screen must compose without crashing.
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // JVM screenshots of real screens (Apache 2.0). No-op unless recording is requested.
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.43.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.43.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // Real JVM JSON implementation; Android's unit-test stubs throw "Method not mocked".
    testImplementation("org.json:json:20260814")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Real-device smoke test on an emulator in CI (see .github/workflows/nexus-android-emulator.yml).
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.05.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.test:rules:1.6.1")
}
