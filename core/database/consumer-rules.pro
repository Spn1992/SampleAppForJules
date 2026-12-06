# Preserve SQLCipher JNI entry points for R8 full mode
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.zetetic.database.** { *; }
