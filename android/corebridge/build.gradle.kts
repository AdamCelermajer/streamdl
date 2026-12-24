import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

// Kotlin/Native binding of the Rust bridge: cinterop on UniFFI's C header, a small Kotlin runtime
// (UniffiRuntime.kt: RustBuffer, call status, handle maps, async futures, callbacks) and the
// bindings generated from UniFFI's JVM file by :bridgeapi:splitUniffiBindings
// (stremio_bridge_native.kt). The API types come from :bridgeapi. docs/IOS_DESIGN.md 2.
//
// The Rust static library is built outside Gradle (CI: .github/workflows/ios.yml):
//   cd rust && cargo rustc -p bridge --lib --profile android --target <triple> --crate-type staticlib
// -> rust/target/<triple>/android/libstremio_bridge.a
// Without it the Kotlin still compiles (a check off macOS); linking a test or a framework then
// fails. -PrequireRustLib=<triple>,<triple> makes a missing library of those targets an error at
// configuration time (CI).
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

val rustDir = rootProject.projectDir.resolve("../rust")
val rustProfile = providers.gradleProperty("rustProfile").orNull ?: "android"
val requireRustLib = (providers.gradleProperty("requireRustLib").orNull ?: "").split(",").map { it.trim() }.toSet()

kotlin {
    iosArm64()
    iosSimulatorArm64()
    // Not shipped: lets the binding compile (and, where the Rust library links, run) off macOS.
    linuxX64()

    targets.withType<KotlinNativeTarget>().configureEach {
        val triple = when (konanTarget.name) {
            "ios_arm64" -> "aarch64-apple-ios"
            "ios_simulator_arm64" -> "aarch64-apple-ios-sim"
            "linux_x64" -> "x86_64-unknown-linux-gnu"
            else -> error("no Rust target for ${konanTarget.name}")
        }
        val libDir = rustDir.resolve("target/$triple/$rustProfile")
        val lib = libDir.resolve("libstremio_bridge.a")
        if (triple in requireRustLib && !lib.exists()) error("missing $lib: build the bridge for $triple first")
        compilations.getByName("main").cinterops.create("stremio_bridge") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/stremio_bridge.def"))
            includeDirs(project.file("src/nativeInterop/cinterop"))
            if (lib.exists()) extraOpts("-staticLibrary", lib.name, "-libraryPath", libDir.absolutePath)
        }
    }

    sourceSets {
        all {
            languageSettings.optIn("kotlinx.cinterop.ExperimentalForeignApi")
        }
        commonMain.dependencies {
            api(project(":bridgeapi"))
        }
        nativeMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation("org.jetbrains.kotlinx:atomicfu:0.33.0")
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}

// The simulator the iOS tests run on: -PiosSimulator="iPhone 17" (CI picks an available one).
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    providers.gradleProperty("iosSimulator").orNull?.let { device.set(it) }
}
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    testLogging {
        events("passed", "skipped", "failed", "standardOut", "standardError")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
