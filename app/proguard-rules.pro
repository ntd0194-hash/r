# Cầu nối JavaScript (VideoBridge.found) phải giữ nguyên tên hàm, nếu không bản release sẽ không nhận được báo cáo video từ trang.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
