# Module consumer ProGuard/R8 rules
# Keep Tink proto & JNI reflective entrypoints under R8 full mode
-keep class com.google.crypto.tink.** { *; }
-keep class com.lambdapioneer.argon2kt.** { *; }
-dontwarn android.crypto.hpke.Hpke
-dontwarn android.crypto.hpke.Message
