pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "StreamDL"

// -PiosOnly: the iOS build on CI: leaves out the Android app, which it does not need
// (docs/IOS_DESIGN.md).
val iosOnly = providers.gradleProperty("iosOnly").isPresent
if (!iosOnly) include(":app")
// The bridge API (generated types for every platform, and the JNA code for Android) ...
include(":bridgeapi")
// ... its Kotlin/Native binding for iOS (cinterop on UniFFI's C header) ...
include(":corebridge")
// ... the UI and view models, Compose Multiplatform for Android and iOS ...
include(":shared")
// ... and the iOS framework the Xcode app embeds (:shared + :corebridge).
include(":iosframework")
