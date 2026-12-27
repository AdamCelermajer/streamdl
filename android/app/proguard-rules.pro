# R8 rules for the release build. Four parts of the app are reached by name from native code or
# by reflection, so R8 must not rename or remove them.

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# JNA: libjnidispatch.so looks up classes, fields and methods of com.sun.jna by name, and JNA
# reflects on the fields of Structure subclasses and the methods of Library/Callback interfaces.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
# JNA's desktop-only helpers refer to AWT, which Android does not have.
-dontwarn java.awt.**

# UniFFI bindings (generated): JNA structures, callback interfaces, the library interface.
-keep class dev.streamdl.app.bridge.** { *; }

# Player. Media3 (ExoPlayer, its UI, the session) ships its own consumer rules. The FFmpeg decoder
# extension's rules keep only its native method names; libmedia3ext.so also calls back into its
# Java classes by name, so the whole package is kept.
-keep class io.github.anilbeesetti.nextlib.media3ext.** { *; }
# libstreamdl_film.so finds its methods by these names.
-keepclasseswithmembernames class dev.streamdl.app.player.Film { native <methods>; }
-keepclasseswithmembernames class dev.streamdl.app.player.FilmBytes { native <methods>; }
