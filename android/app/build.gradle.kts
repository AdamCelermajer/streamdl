import java.util.Properties
import org.gradle.api.tasks.Exec

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf"))
}

// -PskipRust        : do not run cargo at all. The app is built without libstremio_bridge.so and
//                     uses the in-memory FakeCore (BuildConfig.FAKE_CORE = true). For UI work.
// -PrustAbis=x86_64 : build the app only for these ABIs (default: arm64-v8a,x86_64; a release
//                     only arm64-v8a: every phone of the last years, and half the size. The
//                     emulator needs x86_64).
val skipRust = providers.gradleProperty("skipRust").isPresent
// -PtvBuild         : build StreamDL TV, the app for televisions, in place of the one for phones: an
//                     app of its own, with its own id and version and what is in src/tv
//                     (docs/BUILD.md). Without it every task and file keeps its name.
val tvBuild = providers.gradleProperty("tvBuild").isPresent
val releaseBuild = gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
val rustAbis = (
    providers.gradleProperty("rustAbis").orNull ?: when {
        // Many TVs run 32-bit apps only, also on a 64-bit processor: one file for all of them.
        tvBuild -> "armeabi-v7a,arm64-v8a"
        releaseBuild -> "arm64-v8a"
        else -> "arm64-v8a,x86_64"
    }
    )
    .split(",").map { it.trim() }.filter { it.isNotEmpty() }
// -PrustProfile=... : cargo profile of the Rust library (rust/Cargo.toml). Default: `android-release`
//                     (LTO, slow to build) when a requested task name contains "release",
//                     otherwise `android`. Debug and release share src/main/jniLibs: build
//                     them in separate Gradle runs (one run packages one profile into both).
val rustProfile = providers.gradleProperty("rustProfile").orNull
    ?: if (releaseBuild) "android-release" else "android"

// The release key, outside the repository: android/signing.properties (never in git) says where.
val signing = rootProject.file("signing.properties").takeIf { it.isFile }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "dev.streamdl.app"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    ndkVersion = providers.gradleProperty("ndkVersion").orNull ?: "29.0.14206865"

    defaultConfig {
        applicationId = "io.github.adamcelermajer.streamdl"
        minSdk = 26
        targetSdk = 37
        versionCode = 26
        versionName = "0.7.5"
        ndk {
            // What the Rust library is built for: an app without it for the phone's ABI cannot
            // start. Also the FFmpeg decoders' and JNA's libraries.
            abiFilters += rustAbis
        }
        buildConfigField("boolean", "FAKE_CORE", skipRust.toString())
        buildConfigField("boolean", "TV", tvBuild.toString())
    }

    if (tvBuild) {
        flavorDimensions += "device"
        productFlavors {
            create("tv") {
                applicationIdSuffix = ".tv"
                // Its own numbers: it can have a release when the phone's app has none.
                versionCode = 26
                versionName = "0.7.5-tv"
            }
        }
    }

    signingConfigs {
        signing?.let { key ->
            create("release") {
                storeFile = file(key.getProperty("storeFile"))
                storePassword = key.getProperty("storePassword")
                keyAlias = key.getProperty("keyAlias")
                keyPassword = key.getProperty("keyPassword")
                // Lets the key be changed one day (Android 9+). Older versions read v2.
                enableV3Signing = true
            }
        }
    }
    buildTypes {
        release {
            // R8 + resource shrinking; keep rules for JNA, the UniFFI bindings and the player's
            // FFmpeg decoders are in proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The key of signing.properties (docs/BUILD.md). The debug key only when it is asked for:
            // phones never take an update with another key than the first one.
            val debugKey = providers.gradleProperty("debugSigned").isPresent
            if (releaseBuild && signing == null && !debugKey) {
                throw GradleException("No android/signing.properties (docs/BUILD.md). To try a release build: -PdebugSigned")
            }
            signingConfig = signingConfigs.getByName(if (signing != null && !debugKey) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            // The FFmpeg decoder libraries are loaded with System.loadLibrary; JNA finds libjnidispatch.so.
            useLegacyPackaging = false
        }
    }
}

kotlin {
    // No jvmToolchain(): the build runs on the JDK that runs Gradle (Android Studio's JBR 25).
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material3:material3-adaptive-navigation-suite")
    implementation("androidx.compose.material:material-icons-extended")
    // The UI and view models (Compose Multiplatform, shared with iOS) and the bridge API.
    implementation(project(":shared"))
    implementation(project(":bridgeapi"))
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-process:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.datastore:datastore-preferences:1.3.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Images (posters), with memory + disk cache.
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")

    // UniFFI's Kotlin bindings call the Rust library through JNA.
    implementation("net.java.dev.jna:jna:5.19.1@aar")

    // Player: AndroidX Media3 (ExoPlayer) with its own UI (PlayerView and its controller).
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    // OkHttp (already here for the images) as the HTTP stack of streams that come with request
    // headers: it lets the player decide for every redirect whether the headers go along.
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-session:$media3")
    // FFmpeg decoders for what the device has no decoder for (AC-3, E-AC-3, DTS, TrueHD, 10-bit
    // H.264, ...); arm64-v8a and x86_64 .so inside. Built against exactly this Media3 version:
    // change the two together. GPL-3.0.
    implementation("io.github.anilbeesetti:nextlib-media3ext:$media3-0.19.0")

    // Host tests of the player's rules (plain Kotlin, no device): ./gradlew :app:testDebugUnitTest -PskipRust
    testImplementation("junit:junit:4.13.2")
}

// ---------------------------------------------------------------------------------------------
// Rust: cargo-ndk builds rust/bridge into src/main/jniLibs/<abi>/libstremio_bridge.so, then
// uniffi-bindgen (library mode) regenerates the Kotlin bindings into build/generated/uniffi, and
// :bridgeapi:splitUniffiBindings splits them into the committed files of :bridgeapi (types, JNA)
// and :corebridge (Kotlin/Native), so -PskipRust builds need no Rust toolchain.
// ---------------------------------------------------------------------------------------------
val rustDir = rootProject.projectDir.resolve("../rust")
val jniLibsDir = layout.projectDirectory.dir("src/main/jniLibs").asFile
val bindingsOutDir = layout.buildDirectory.dir("generated/uniffi").get().asFile
val cargoExe: String = run {
    val exe = if (System.getProperty("os.name").lowercase().contains("windows")) "cargo.exe" else "cargo"
    val inHome = File(System.getProperty("user.home"), ".cargo/bin/$exe")
    if (inHome.exists()) inHome.absolutePath else "cargo"
}
val abiToTriple = mapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "armeabi-v7a" to "armv7-linux-androideabi",
    "x86_64" to "x86_64-linux-android",
)

val cargoNdkBuild = tasks.register<Exec>("cargoNdkBuild") {
    group = "rust"
    description = "Builds rust/bridge for Android with cargo-ndk into src/main/jniLibs"
    workingDir = rustDir
    val ndkDir = androidComponents.sdkComponents.ndkDirectory
    doFirst { environment("ANDROID_NDK_HOME", ndkDir.get().asFile.absolutePath) }
    // Panic messages name source files: without the folders (and user name) of who built it.
    val home = File(System.getenv("CARGO_HOME") ?: "${System.getProperty("user.home")}/.cargo").absolutePath
    environment("CARGO_ENCODED_RUSTFLAGS", "--remap-path-prefix=$home=cargo\u001f--remap-path-prefix=${rustDir.canonicalPath}=rust")
    // cargo-ndk copies a library only when it is newer than the one in jniLibs, so after a
    // change of profile the old profile's .so would stay. Remove it then.
    val profileMarker = layout.buildDirectory.file("rust-profile.txt").get().asFile
    val libsDir = jniLibsDir
    val profile = rustProfile
    doFirst {
        if (!profileMarker.exists() || profileMarker.readText() != profile) {
            libsDir.listFiles()?.forEach { File(it, "libstremio_bridge.so").delete() }
            profileMarker.parentFile.mkdirs()
            profileMarker.writeText(profile)
        }
    }
    commandLine(
        listOf(cargoExe, "ndk") +
            rustAbis.flatMap { listOf("-t", it) } +
            listOf("--platform", "26", "-o", jniLibsDir.absolutePath, "build", "-p", "bridge", "--profile", rustProfile),
    )
    // cargo decides what is up to date.
    outputs.upToDateWhen { false }
}

val generateUniffiBindings = tasks.register<Exec>("generateUniffiBindings") {
    group = "rust"
    description = "Generates the Kotlin bindings from the built bridge library (uniffi-bindgen, library mode)"
    dependsOn(cargoNdkBuild)
    workingDir = rustDir
    val triple = abiToTriple.getValue(rustAbis.first())
    commandLine(
        cargoExe, "run", "-q", "-p", "uniffi-bindgen", "--",
        "generate", "target/$triple/$rustProfile/libstremio_bridge.so",
        "--language", "kotlin", "--no-format", "--out-dir", bindingsOutDir.absolutePath,
    )
    outputs.upToDateWhen { false }
    finalizedBy(":bridgeapi:splitUniffiBindings")
}

if (!skipRust) {
    tasks.named("preBuild") { dependsOn(generateUniffiBindings, ":bridgeapi:splitUniffiBindings") }
}
