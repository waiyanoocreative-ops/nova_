# NovaVPN ProGuard rules
-keepattributes *Annotation*

# Keep OpenVPN (ics-openvpn / vpnLib) classes & AIDL interfaces
-keep class de.blinkt.openvpn.** { *; }
-dontwarn de.blinkt.openvpn.**
