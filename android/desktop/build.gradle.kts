import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// StreamDL for Windows and macOS: the shared screens in a window, with mpv as the player.
// Needs two libraries in `natives` (or -Pnatives=<folder>): the Rust bridge and libmpv.
plugins {
    kotlin("multiplatform") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
}

val composeVersion = "1.13.0"
val coilVersion = "3.7.0"
val natives = providers.gradleProperty("natives").orElse(layout.projectDirectory.dir("natives").asFile.path)

kotlin {
    jvm()
    sourceSets {
        all { languageSettings.optIn("kotlin.time.ExperimentalTime") }
        commonMain {
            kotlin.srcDir("../bridgeapi/src/commonMain/kotlin")
            kotlin.srcDir("../shared/src/commonMain/kotlin")
            dependencies {
                implementation("org.jetbrains.compose.runtime:runtime:$composeVersion")
                implementation("org.jetbrains.compose.foundation:foundation:$composeVersion")
                implementation("org.jetbrains.compose.ui:ui:$composeVersion")
                implementation("org.jetbrains.compose.material3:material3:$composeVersion")
                implementation("org.jetbrains.compose.material3:material3-window-size-class:$composeVersion")
                implementation("org.jetbrains.androidx.navigation:navigation-compose:2.10.0")
                implementation("org.jetbrains.androidx.navigationevent:navigationevent-compose:1.1.0")
                implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
                implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
                implementation("io.coil-kt.coil3:coil-compose:$coilVersion")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:atomicfu:0.33.0")
            }
        }
        jvmMain {
            kotlin.srcDir("src/main/kotlin")
            // The files that are the same on Android and here.
            kotlin.srcDir("../bridgeapi/src/androidMain/kotlin")
            kotlin.srcDir("../shared/src/androidMain/kotlin")
            kotlin.exclude("**/PlayerMenus.android.kt", "**/Window.android.kt")
            resources.srcDir("../app/src/main/assets")
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
                implementation("io.coil-kt.coil3:coil-network-okhttp:$coilVersion")
                implementation("net.java.dev.jna:jna:5.19.1")
                implementation("net.java.dev.jna:jna-platform:5.19.1")
            }
        }
        jvmTest {
            kotlin.srcDir("src/test/kotlin")
            dependencies { implementation(kotlin("test")) }
        }
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("../compose-stability.conf"))
}

compose.desktop.application {
    mainClass = "dev.streamdl.app.desktop.MainKt"
    jvmArgs("-Dstreamdl.natives=${natives.get()}", "-Xmx512m", "--enable-native-access=ALL-UNNAMED")
    nativeDistributions {
        targetFormats(TargetFormat.Msi, TargetFormat.Dmg)
        packageName = "StreamDL"
        packageVersion = "1.0.0"
    }
}

// build/app: the program and its libraries as plain jars, to start it without Gradle.
tasks.register<Sync>("appJars") {
    from(tasks.named("jvmJar"), configurations.named("jvmRuntimeClasspath"))
    // Two groups have libraries with the same file name.
    val seen = HashMap<String, Int>()
    eachFile { seen.merge(name, 1, Int::plus)?.let { if (it > 1) name = "$it-$name" } }
    into(layout.buildDirectory.dir("app"))
}
