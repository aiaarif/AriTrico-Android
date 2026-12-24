# Preserve the JavaScript bridge API exposed to the WebView.
# JavaScript calls these names by their exact method names, so R8 must not rename/remove them.
-keepattributes *Annotation*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.aritrico.app.MainActivity$AndroidBridge { *; }

# Keep source/line metadata useful for diagnostics without retaining ordinary class names.
-keepattributes SourceFile,LineNumberTable

# Do not disable obfuscation globally. MainActivity and OTA implementation remain eligible
# for R8 shrinking/obfuscation where Android/Java references allow it.
