// The UI and view models of the app, Compose Multiplatform for Android and iOS
// (docs/IOS_DESIGN.md 1). :app (Android) and :iosframework (iOS) supply the platform through
// dev.streamdl.app.platform.AppPlatform and create the core (dev.streamdl.app.core.CoreProvider).
// No cinterop in this module's graph: it compiles for iOS on Windows and Linux too.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf"))
}

val composeVersion = "1.13.0"
val coilVersion = "3.7.0"

kotlin {
    android {
        namespace = "dev.streamdl.shared"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 26
        // Host tests of the common logic (players' rules, formatting): :shared:testAndroidHostTest.
        withHostTest {}
    }

    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        all {
            languageSettings.optIn("kotlin.time.ExperimentalTime")
        }
        commonMain.dependencies {
            api(project(":bridgeapi"))
            implementation("org.jetbrains.compose.runtime:runtime:$composeVersion")
            implementation("org.jetbrains.compose.foundation:foundation:$composeVersion")
            implementation("org.jetbrains.compose.ui:ui:$composeVersion")
            implementation("org.jetbrains.compose.material3:material3:$composeVersion")
            implementation("org.jetbrains.compose.material3:material3-window-size-class:$composeVersion")
            // The KMP Navigation and Lifecycle: on Android these are the AndroidX artifacts.
            implementation("org.jetbrains.androidx.navigation:navigation-compose:2.10.0")
            implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
            implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
            implementation("io.coil-kt.coil3:coil-compose:$coilVersion")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation("org.jetbrains.kotlinx:atomicfu:0.33.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        androidMain.dependencies {
            implementation("io.coil-kt.coil3:coil-network-okhttp:$coilVersion")
            implementation("androidx.activity:activity-compose:1.13.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
        }
        iosMain {
            // The files that are the same on iOS and the desktop.
            kotlin.srcDir("src/skikoMain/kotlin")
            dependencies {
                // Posters over Ktor with the Darwin (NSURLSession) engine.
                implementation("io.coil-kt.coil3:coil-network-ktor3:$coilVersion")
                implementation("io.ktor:ktor-client-darwin:3.1.0")
            }
        }
    }
}

// The simulator the iOS logic tests run on: -PiosSimulator="iPhone 17" (CI picks an available one).
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    providers.gradleProperty("iosSimulator").orNull?.let { device.set(it) }
}
