# Musa AI proguard rules.
# NOTE (Gemini gap-closure f10/block 23): no existing proguard-rules.pro was
# found in any staged base under ~/workspace/ci-upload/, so this file is NEW.
# app/build.gradle.kts already references "proguard-rules.pro" in the release
# build type (isMinifyEnabled = false today), so adding it is safe now and
# the keeps below take effect if/when minification is enabled.
# Shizuku UserService is instantiated reflectively by class name in the
# Shizuku process, and the AIDL Stub must keep its transaction codes.

# Gemini f10 verbatim keeps:
-keep class com.musa.ai.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
