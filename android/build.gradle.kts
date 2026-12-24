// Versions verified together on this machine (JDK 25, Gradle 9.6.0, compileSdk 37.0, NDK 29):
// see docs/BUILD.md before changing any of them.
buildscript {
    dependencies {
        // AGP 9 has Kotlin built in (no `kotlin-android` plugin); this raises the Kotlin version
        // it uses, so libraries built with newer Kotlin (Compose, Media3) can be read.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    // iOS (docs/IOS_DESIGN.md): the KMP modules :corebridge and :shared. Kotlin Multiplatform
    // itself comes from the kotlin-gradle-plugin on the buildscript classpath above.
    id("com.android.kotlin.multiplatform.library") version "9.5.3" apply false
    id("org.jetbrains.compose") version "1.13.0" apply false
}
