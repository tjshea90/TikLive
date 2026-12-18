# JavaScript bridge methods are called by name from bridge.js.
-keepclassmembers class com.tj.tiklive.TikTokBridge$Js {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
