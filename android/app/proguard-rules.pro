# whisper.cpp JNI exports use this class name.
-keep class com.hellfire.ass.media.WhisperNative { *; }
# JavaMail loads protocol and MIME providers by class name.
-keep class com.sun.mail.** { *; }
-keep class javax.mail.** { *; }
-keep class javax.activation.** { *; }
-keep class com.sun.activation.** { *; }
# jsch loads its ciphers, key exchanges and signatures by class name; its optional integrations are absent.
-keep class com.jcraft.jsch.** { *; }
-dontwarn org.apache.logging.log4j.**
-dontwarn com.sun.jna.**
-dontwarn org.ietf.jgss.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**
# Bouncy Castle is reached only from jsch's com.jcraft.jsch.bc classes (kept above); no JCA provider is registered.
-dontwarn org.bouncycastle.**
