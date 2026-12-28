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
//                     emulator needs x86_64). A release for more than one makes an APK for each.
val skipRust = providers.gradleProperty("skipRust").isPresent
// -PtvBuild         : build StreamDL TV, the app for televisions, in place of the one for phones: an
//                     app of its own, with its own id and version and what is in src/tv
//                     (docs/BUILD.md). Without it every task and file keeps its name.
val tvBuild = providers.gradleProperty("tvBuild").isPresent
val releaseBuild = gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
val rustIsBuilt = providers.gradleProperty("rustIsBuilt").isPresent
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
// -PrustIsBuilt     : the libraries and their Kotlin bindings of an earlier build of the same Rust
//                     code are there (CI's cache): cargo does not run. The bindings are compared all the same.
// -Punsigned        : a release APK without a signature, to be signed elsewhere (docs/BUILD.md).
val apkPerAbi = releaseBuild && rustAbis.size > 1 && !tvBuild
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
        versionCode = 29
        versionName = "0.7.8"
        ndk {
            // What the Rust library is built for: an app without it for the phone's ABI cannot
            // start. Also the FFmpeg decoders' and JNA's libraries.
            if (!apkPerAbi) abiFilters += rustAbis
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
                versionCode = 29
                versionName = "0.7.8-tv"
            }
        }
    }

    splits {
        abi {
            isEnable = apkPerAbi
            reset()
            include(*rustAbis.toTypedArray())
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
            val unsigned = providers.gradleProperty("unsigned").isPresent
            if (releaseBuild && signing == null && !debugKey && !unsigned) {
                throw GradleException("No android/signing.properties (docs/BUILD.md). To try a release build: -PdebugSigned")
            }
            signingConfig = if (unsigned) null else signingConfigs.getByName(if (signing != null && !debugKey) "release" else "debug")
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
            // The app's own FFmpeg (ffmpeg/build.sh, below) has the names of nextlib's: what the app itself brings is found first.
            pickFirsts += listOf("avcodec", "avformat", "avutil", "swresample", "swscale").map { "lib/*/lib$it.so" }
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
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    // The UI and view models (Compose Multiplatform, shared with iOS) and the bridge API.
    implementation(project(":shared"))
    implementation(project(":bridgeapi"))

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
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
    // change the two together. GPL-3.0. Its FFmpeg is replaced by the app's own build when that is there (ffmpegDir below).
    implementation("io.github.anilbeesetti:nextlib-media3ext:$media3-0.19.0")

    // Host tests of the player's rules (plain Kotlin, no device): ./gradlew :app:testDebugUnitTest -PskipRust
    testImplementation("junit:junit:4.13.2")
}

// ---------------------------------------------------------------------------------------------
// Rust: cargo builds rust/bridge for all ABIs side by side; `copyRust` puts the
// libraries into src/main/jniLibs/<abi>/libstremio_bridge.so.
//
// The Kotlin bindings (committed files of :bridgeapi and :corebridge) come from that library:
// uniffi-bindgen writes them to build/generated/uniffi, :bridgeapi:splitUniffiBindings splits them.
// A debug build renews the committed files, so it waits for Rust. A release build compiles the
// committed files while Rust is built, and fails if they are not those of the finished library.
// ---------------------------------------------------------------------------------------------
val rustDir = rootProject.projectDir.resolve("../rust")
val bindingsOutDir = layout.buildDirectory.dir("generated/uniffi").get().asFile
val onWindows = System.getProperty("os.name").lowercase().contains("windows")
val cargoExe: String = run {
    val exe = if (onWindows) "cargo.exe" else "cargo"
    val inHome = File(System.getProperty("user.home"), ".cargo/bin/$exe")
    if (inHome.exists()) inHome.absolutePath else "cargo"
}
/** What Rust and what the NDK's clang call an ABI. */
val abiToTriple = mapOf(
    "arm64-v8a" to ("aarch64-linux-android" to "aarch64-linux-android"),
    // Many TVs and TV boxes run 32-bit apps only, also on a 64-bit processor.
    "armeabi-v7a" to ("armv7-linux-androideabi" to "armv7a-linux-androideabi"),
    "x86_64" to ("x86_64-linux-android" to "x86_64-linux-android"),
)
fun rustLibrary(abi: String) = rustDir.resolve("target/$abi/${abiToTriple.getValue(abi).first}/$rustProfile/libstremio_bridge.so")

val buildRust = rustAbis.map { abi ->
    tasks.register<Exec>("buildRust-$abi") {
        group = "rust"
        description = "Builds rust/bridge for $abi"
        workingDir = rustDir
        val ndk = androidComponents.sdkComponents.ndkDirectory.get().asFile
        val tools = ndk.resolve("toolchains/llvm/prebuilt").listFiles().orEmpty().single { it.isDirectory }.resolve("bin")
        fun tool(name: String) = tools.resolve(if (onWindows) "$name.exe" else name).path
        val (rust, clang) = abiToTriple.getValue(abi)
        val target = "--target=$clang${android.defaultConfig.minSdk}"
        environment("CC_$rust", tool("clang"))
        environment("CFLAGS_$rust", target)
        environment("AR_$rust", tool("llvm-ar"))
        environment("RANLIB_$rust", tool("llvm-ranlib"))
        environment("CARGO_TARGET_${rust.uppercase().replace('-', '_')}_LINKER", tool("clang"))
        // Panic messages name source files: without the folders (and user name) of who built it.
        val home = File(System.getenv("CARGO_HOME") ?: "${System.getProperty("user.home")}/.cargo").absolutePath
        val flags = listOf("--remap-path-prefix=$home=cargo", "--remap-path-prefix=${rustDir.canonicalPath}=rust", "-Clink-arg=$target")
        environment("CARGO_ENCODED_RUSTFLAGS", flags.joinToString("\u001f"))
        // A folder for each ABI: cargo runs wait for each other in the same one.
        // Only the library Android loads: with a second crate type cargo leaves the link-time optimization out.
        commandLine(
            cargoExe, "rustc", "-p", "bridge", "--lib", "--crate-type", "cdylib", "--profile", rustProfile,
            "--target", rust, "--target-dir", "target/$abi",
        )
        // cargo decides what is up to date.
        outputs.upToDateWhen { false }
        enabled = !rustIsBuilt
    }
}

// The decoder for what no video chip takes (src/main/cpp): one file, against FFmpeg's headers. Its libraries come with nextlib or ffmpegDir,
// and are looked up when it is loaded.
val filmDir = layout.buildDirectory.dir("film").get().asFile
val buildFilm = rustAbis.map { abi ->
    tasks.register<Exec>("buildFilm-$abi") {
        group = "rust"
        description = "Builds src/main/cpp for $abi"
        val source = layout.projectDirectory.dir("src/main/cpp").asFile
        val out = filmDir.resolve("$abi/libstreamdl_film.so")
        val ndk = androidComponents.sdkComponents.ndkDirectory.get().asFile
        val tools = ndk.resolve("toolchains/llvm/prebuilt").listFiles().orEmpty().single { it.isDirectory }.resolve("bin")
        inputs.dir(source)
        inputs.property("ndk", ndk.name)
        outputs.file(out)
        workingDir = source
        doFirst { out.parentFile.mkdirs() }
        commandLine(
            tools.resolve(if (onWindows) "clang++.exe" else "clang++").path, "--target=${abiToTriple.getValue(abi).second}${android.defaultConfig.minSdk}",
            "-std=c++17", "-O2", "-Wall", "-Wextra", "-fno-exceptions", "-fno-rtti", "-fvisibility=hidden", "-ffunction-sections", "-fPIC", "-shared", "-static-libstdc++",
            "-Wl,--gc-sections,-z,max-page-size=16384,-s,--no-undefined", "-isystem", "ffmpeg", "film.cpp", "-o", out.path,
            "-landroid", "-lEGL", "-lGLESv2", "-llog", "-ldl",
        )
    }
}

// FFmpeg with faster decoding of 10-bit films on ARM, made by android/ffmpeg/build.sh: it takes the place of nextlib's libraries.
// Without it (and on x86_64) the app has nextlib's.
val ffmpegDir = rootProject.layout.projectDirectory.dir("ffmpeg/out").asFile

val copyRust = tasks.register<Sync>("copyRust") {
    group = "rust"
    description = "Puts the built libraries into src/main/jniLibs"
    dependsOn(buildRust, buildFilm)
    val libraries = rustAbis.map(::rustLibrary)
    doFirst { libraries.forEach { check(it.isFile) { "$it is not built" } } }
    for (abi in rustAbis) {
        from(listOf(rustLibrary(abi), filmDir.resolve("$abi/libstreamdl_film.so"))) { into(abi) }
        from(ffmpegDir.resolve(abi)) { into(abi) }
    }
    into(layout.projectDirectory.dir("src/main/jniLibs"))
}

// (Built while the library is: it is needed right after it.)
val buildBindgen = tasks.register<Exec>("buildBindgen") {
    workingDir = rustDir
    commandLine(cargoExe, "build", "-q", "-p", "uniffi-bindgen")
    outputs.upToDateWhen { false }
    enabled = !rustIsBuilt
}

val generateUniffiBindings = tasks.register<Exec>("generateUniffiBindings") {
    group = "rust"
    description = "Generates the Kotlin bindings from the built bridge library (uniffi-bindgen, library mode)"
    dependsOn(buildRust.first(), buildBindgen)
    workingDir = rustDir
    commandLine(
        cargoExe, "run", "-q", "-p", "uniffi-bindgen", "--",
        "generate", rustLibrary(rustAbis.first()).path,
        "--language", "kotlin", "--no-format", "--out-dir", bindingsOutDir.absolutePath,
    )
    outputs.upToDateWhen { false }
    enabled = !rustIsBuilt
    finalizedBy(":bridgeapi:splitUniffiBindings")
}

if (!skipRust) {
    tasks.named("preBuild") { if (!releaseBuild) dependsOn(generateUniffiBindings, ":bridgeapi:splitUniffiBindings") }
    tasks.named { it.matches(Regex("merge.*JniLibFolders")) }.configureEach { dependsOn(copyRust) }
    tasks.named { it == "packageRelease" }.configureEach { dependsOn(generateUniffiBindings, ":bridgeapi:splitUniffiBindings") }
}
