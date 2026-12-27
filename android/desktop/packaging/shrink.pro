# What is called by its name alone, and would be taken for unused (build.gradle.kts).

# JNA: its own library calls these, and it reads fields and constructors by reflection. (Not jna-platform: only what is used.)
-keep class com.sun.jna.* { *; }
-keep class com.sun.jna.ptr.** { *; }
-keep class com.sun.jna.win32.** { *; }
-keep class com.sun.jna.internal.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure { *; }
-keepclassmembers class * extends com.sun.jna.PointerType { <init>(...); }
-keepclassmembers class * implements com.sun.jna.Callback { *; }
-keepclassmembers interface * extends com.sun.jna.Library { *; }

# The Rust bridge.
-keep class dev.streamdl.app.bridge.** { *; }

# Coil finds what fetches pictures by the name in META-INF/services.
-keep class * implements coil3.util.FetcherServiceLoaderTarget { <init>(); }
-keep class * implements coil3.util.DecoderServiceLoaderTarget { <init>(); }

# What is not in the app, and only asked for where it is: other TLS libraries and Android (OkHttp), and Material 2 (Compose).
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.openjsse.**
-dontwarn android.**
-dontwarn androidx.compose.material.**
