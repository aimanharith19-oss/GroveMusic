
# jaudiotagger (tag editing) uses reflection and desktop-only classes we never call
-keep class org.jaudiotagger.** { *; }
-dontwarn org.jaudiotagger.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.swing.**

# VLC
-keep class org.videolan.libvlc.** { *; }
-dontwarn org.videolan.**

# audio fingerprint (JNI)
-keepclasseswithmembernames class com.grove.music.Fingerprint { native <methods>; }
