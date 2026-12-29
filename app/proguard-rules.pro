# NovaVPN ProGuard / R8 rules
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep Xray / Go mobile bindings (libv2ray.aar)
-keep class libv2ray.** { *; }
-keep class go.** { *; }
-dontwarn libv2ray.**
-dontwarn go.**

# Keep Start.io Ads SDK
-keep class com.startapp.** { *; }
-keep class com.truenet.** { *; }
-dontwarn com.startapp.**
-dontwarn com.truenet.**
-dontwarn com.google.android.gms.**

# Keep Android WebView JavaScript interfaces used by ads
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep NovaVPN models
-keep class com.novavpn.app.data.** { *; }
-keep class com.novavpn.app.vpn.VpnState { *; }
-keep class com.novavpn.app.vpn.VpnStatus { *; }
