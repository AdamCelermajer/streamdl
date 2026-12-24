import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

// The iOS framework the Xcode app embeds (docs/IOS_DESIGN.md): :shared (Compose UI, view models)
// wired to :corebridge (the Rust bridge over cinterop). Kept apart from :shared so that :shared
// has no cinterop in its graph and still compiles for iOS on Windows and Linux.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    iosArm64()
    iosSimulatorArm64()

    targets.withType<KotlinNativeTarget>().configureEach {
        binaries.framework {
            // Imported in Swift as `import StreamDLShared`. Dynamic: Kotlin, Compose and the Rust
            // library (through :corebridge's cinterop) are linked into it; the app embeds it.
            baseName = "StreamDLShared"
            isStatic = false
            // Swift implements :shared's platform interfaces (the VLCKit player) and calls its
            // entry points, so they are in the framework's header.
            export(project(":shared"))
            export(project(":bridgeapi"))
        }
    }

    sourceSets {
        iosMain.dependencies {
            api(project(":shared"))
            api(project(":bridgeapi"))
            implementation(project(":corebridge"))
            implementation("org.jetbrains.compose.ui:ui:1.13.0")
        }
    }
}
