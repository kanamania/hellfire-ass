# whisper.cpp JNI exports use this class name.
-keep class com.hellfire.ass.media.WhisperNative { *; }
# JavaMail loads protocol and MIME providers by class name.
-keep class com.sun.mail.** { *; }
-keep class javax.mail.** { *; }
-keep class javax.activation.** { *; }
-keep class com.sun.activation.** { *; }
# jsch loads its ciphers, key exchanges and signatures by class name; its optional integrations are absent.
-keep class com.jcraft.jsch.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn org.slf4j.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.kerberos.**
-dontwarn com.sun.jna.**
-dontwarn java.lang.management.**
-dontwarn javax.naming.**
-dontwarn com.sun.security.**
-dontwarn org.newsclub.net.unix.**
