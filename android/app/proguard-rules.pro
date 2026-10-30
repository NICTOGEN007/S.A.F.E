# Keep Tink crypto classes
-keep class com.google.crypto.tink.** { *; }

# Porcupine looks its classes up from native code
-keep class ai.picovoice.porcupine.** { *; }
-dontwarn ai.picovoice.android.voiceprocessor.**
