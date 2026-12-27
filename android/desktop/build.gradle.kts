// StreamDL for Windows and macOS: the shared screens in a window, with mpv as the player.
// Needs two libraries in natives/<system> (windows-x64, macos-arm64, macos-x64): the Rust bridge, and libmpv from
// packaging/natives.sh. -Pnatives=<folder>: another folder, for `run`.
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

plugins {
    kotlin("multiplatform") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
}

val composeVersion = "1.13.0"
val coilVersion = "3.7.0"
val natives = providers.gradleProperty("natives")
// Android's version.
val appVersion = Regex("versionName = \"(.+)\"").find(file("../app/build.gradle.kts").readText())!!.groupValues[1]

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
            // And on iOS and here.
            kotlin.srcDir("../shared/src/skikoMain/kotlin")
            kotlin.exclude("**/PlayerMenus.android.kt", "**/Window.android.kt")
            resources.srcDir("../app/src/main/assets")
            resources.srcDir("src/main/resources")
            dependencies {
                implementation(compose.desktop.currentOs) { exclude("org.jetbrains.compose.material", "material") }
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
                implementation("io.coil-kt.coil3:coil-network-okhttp:$coilVersion")
                implementation("net.java.dev.jna:jna:5.19.1")
                implementation("net.java.dev.jna:jna-platform:5.19.1")
            }
        }
        jvmTest {
            kotlin.srcDir("src/test/kotlin")
            resources.srcDir("src/test/resources")
            dependencies { implementation(kotlin("test")) }
        }
    }
}

// Never "passed before" from the build cache: they also try the system they run on.
tasks.withType<Test>().configureEach {
    outputs.cacheIf { false }
    natives.orNull?.let { systemProperty("streamdl.natives", it) }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("../compose-stability.conf"))
}

// Java's own classes, which ProGuard has to know: a JDK no longer has them as files.
val javaClasses = tasks.register("javaClasses") {
    val rules = layout.buildDirectory.file("java-classes/java.pro")
    inputs.property("java", System.getProperty("java.version"))
    outputs.file(rules)
    doLast {
        val jar = rules.get().asFile.resolveSibling("java.jar")
        val modules = FileSystems.getFileSystem(URI("jrt:/")).getPath("/modules")
        ZipOutputStream(jar.outputStream().buffered()).use { out ->
            for (module in listOf("java.base", "java.datatransfer", "java.desktop", "java.logging", "java.management", "java.xml", "jdk.unsupported")) {
                val top = modules.resolve(module)
                Files.walk(top).filter { it.toString().endsWith(".class") && it.fileName.toString() != "module-info.class" }.forEach {
                    out.putNextEntry(ZipEntry(top.relativize(it).toString()))
                    Files.copy(it, out)
                }
            }
        }
        rules.get().asFile.writeText("-libraryjars '${jar.invariantSeparatorsPath}'\n")
    }
}

compose.desktop.application {
    mainClass = "dev.streamdl.app.desktop.MainKt"
    // The screens need about 20 MB of Java's memory: the simple collector is as quick with that, and takes about 30 MB less for itself.
    // (Without -Xms Java takes a 64th of the computer's memory at once; without MetaspaceSize it stops twice to clean up while the
    // first pages are opened.)
    jvmArgs("-Xms32m", "-Xmx512m", "-XX:+UseSerialGC", "-XX:MetaspaceSize=64m", "--enable-native-access=ALL-UNNAMED")
    // Only Java's quick compiler: the slow, thorough one never earns back its work here (a start takes half the processor time).
    jvmArgs("-XX:TieredStopAtLevel=1")
    // Java looks after its locks and tables every ten seconds, not five times a second: an app nobody uses sleeps.
    jvmArgs("-XX:+UnlockDiagnosticVMOptions", "-XX:AsyncDeflationInterval=10000", "-XX:ServiceThreadCleanupInterval=10000")
    // JNA's own library lies there in the finished app (packaging/pack.py).
    jvmArgs("-Djna.boot.library.path=\$APPDIR/resources")
    natives.orNull?.let { jvmArgs("-Dstreamdl.natives=$it") }
    // The finished app: only what is used of all libraries. Names and code stay as they are: a crash can be read, and
    // ProGuard is done in a minute.
    buildTypes.release.proguard {
        version = "7.10.0"
        optimize = false
        obfuscate = false
        configurationFiles.from("packaging/shrink.pro", javaClasses)
    }
    nativeDistributions {
        packageName = "StreamDL"
        packageVersion = appVersion
        copyright = "GPL-3.0"
        // (jdk.accessibility: where a screen reader is set up, Java on Windows does not start without it.)
        // (java.management: what is measured with -Dstreamdl.times=true.)
        modules("jdk.unsupported", "jdk.accessibility", "java.management")
        appResourcesRootDir = layout.projectDirectory.dir("natives")
        windows {
            iconFile = file("packaging/StreamDL.ico")
        }
        macOS {
            iconFile = file("packaging/StreamDL.icns")
            bundleID = "io.github.adamcelermajer.streamdl"
            minimumSystemVersion = "12.0"
            appCategory = "public.app-category.entertainment"
            infoPlist {
                extraKeysRawXml = """
                    <key>CFBundleURLTypes</key>
                    <array><dict>
                        <key>CFBundleURLName</key><string>Addon links</string>
                        <key>CFBundleURLSchemes</key><array><string>stremio</string></array>
                    </dict></array>
                """
            }
            // A version of macOS apps may not begin with 0 when jpackage makes them.
            packageVersion = if (appVersion.startsWith("0.")) "1.0.0" else appVersion
        }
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
