# Release builds shrink the code (R8). These libraries find Java classes and methods by name
# from native code or by reflection, so their names must survive.

# Vosk (local commands) talks to its native library through JNA.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-dontwarn java.awt.**

# ONNX Runtime (wake word) calls back into its Java classes from native code.
-keep class ai.onnxruntime.** { *; }

# Our SpeexDSP echo canceller: the JNI functions are named after this class and its methods.
-keep class app.shilex.android.audio.EchoCanceller { *; }

# Modern JSch SSH client (com.github.mwiede:jsch) loads JCE ciphers/KEX dynamically.
-keep class com.jcraft.jsch.** { *; }
-keep class com.jcraft.jsch.jce.** { *; }
-keep class com.jcraft.jsch.jcraft.** { *; }
-keep public class * implements com.jcraft.jsch.UserInfo { *; }
-keep public class * implements com.jcraft.jsch.UIKeyboardInteractive { *; }
-dontwarn org.ietf.jgss.**
-dontwarn java.lang.management.**
-dontwarn com.sun.jna.platform.win32.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**

# Google Filament 3D renderer & gltfio call Java classes directly from native JNI.
-keep class com.google.android.filament.** { *; }
