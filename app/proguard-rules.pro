# NovaVPN ProGuard rules
-keepattributes *Annotation*

# Keep Xray / Go mobile bindings (libv2ray.aar)
-keep class libv2ray.** { *; }
-keep class go.** { *; }
-dontwarn libv2ray.**
-dontwarn go.**
