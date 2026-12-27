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
