# Add project specific ProGuard rules here.
# TDLib's JNI entry points are accessed reflectively; keep them (the core
# AAR also ships consumer rules, this is belt-and-braces for release builds).
-keep class org.drinkless.tdlib.** { *; }
-keep class io.github.tdlibandroid.** { *; }
