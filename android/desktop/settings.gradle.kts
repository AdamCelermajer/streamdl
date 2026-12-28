// The desktop app builds by itself, without the Android SDK: gradlew -p desktop run
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "StreamDL-desktop"
