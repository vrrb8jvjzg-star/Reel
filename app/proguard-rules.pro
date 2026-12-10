# DebridReel: optimise, but keep names and anything used by reflection or native code.
-dontobfuscate

# YouTube trailer extraction (NewPipe) and its JavaScript engine / HTML parser use reflection.
-keep class org.schabi.newpipe.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-keep class org.jsoup.** { *; }
-keep class com.grack.nanojson.** { *; }
-keep class org.ocpsoft.prettytime.** { *; }

# FFmpeg decoder (native, found by reflection by Media3).
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class org.jellyfin.** { *; }

# Our own app classes (JSON models, services, activities).
-keep class com.reel.tv.** { *; }

# Optional/desktop-only classes referenced by these libraries that don't exist on Android.
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn javax.lang.model.**
-dontwarn jdk.dynalink.**
-dontwarn org.mozilla.javascript.**
-dontwarn org.jsoup.**
-dontwarn com.google.re2j.**
-dontwarn org.slf4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn edu.umd.cs.findbugs.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.jetbrains.annotations.**

# Keep file names and line numbers in stack traces (for the smoothness meter and crash reports).
-keepattributes SourceFile,LineNumberTable
