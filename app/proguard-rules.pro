# Keep WebView JS/interface annotations if ever added
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
