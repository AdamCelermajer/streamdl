import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType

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
            // Nothing is exported: what the entry points use (StreamDLApp.kt) is in the header anyway, and the rest
            // can be left out of the app. Exported, all of :shared, Compose and Skia was kept for Swift.
            if (buildType == NativeBuildType.RELEASE) {
                // No line tables: they are not in the app, only in a .dSYM file that nobody keeps.
                freeCompilerArgs += "-Xadd-light-debug=disable"
            }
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
