# Arch — R8 full mode. Keep only what the manifest/reflection needs; R8 keeps
# manifest-declared components automatically, so there is very little here.

# Silence known-safe warnings.
-dontwarn kotlinx.coroutines.**
-dontwarn org.jetbrains.annotations.**

# If/when a JavaScript bridge is added, keep its @JavascriptInterface members:
# -keepclassmembers class com.arch.browser.engine.ArchJsBridge {
#     @android.webkit.JavascriptInterface <methods>;
# }

# Keep line numbers for readable release crash traces (strip the source file name).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
