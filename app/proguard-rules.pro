# Keep class names readable in crash reports from the tablet (costs little in a small app). R8 still shrinks and optimizes.
-dontobfuscate
# GeckoView is reached through JNI and reflection: keep all of it (R8 still shrinks the rest of the app)
-keep class org.mozilla.** { *; }
-dontwarn org.mozilla.**
