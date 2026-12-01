# Keep Tink crypto classes
-keep class com.google.crypto.tink.** { *; }

# Porcupine looks its classes up from native code
-keep class ai.picovoice.porcupine.** { *; }
-dontwarn ai.picovoice.android.voiceprocessor.**

# LiteRT-LM (the on-phone model): its native code finds these classes, their fields and methods by name through JNI,
# and the message types are turned to and from JSON by Gson, so renaming or stripping any of them breaks it at run time.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-dontwarn com.google.ai.edge.**
-dontwarn javax.lang.model.**
