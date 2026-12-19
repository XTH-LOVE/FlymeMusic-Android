# gomobile AAR 自带 consumer rules 已 keep go.** 与 com.xthlove.flymemusic.**
# （Go JNI 桥按类名回调，App 类名被 keep 保证不闪退；库代码仍会被裁剪）
# Manifest 组件（MainActivity/PlaybackService/DownloadService/MusicWidgetProvider）
# 由 R8 依据 Manifest 自动 keep。
-keepattributes Signature, InnerClasses, EnclosingMethod
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# LX 自定义音源沙箱桥：@JavascriptInterface 方法按名回调，必须 keep
-keepclassmembers class com.xthlove.flymemusic.plugin.** {
    @android.webkit.JavascriptInterface <methods>;
}
# sherpa-onnx 离线语音：JNI 按类名/字段名/方法名回调配置类，
# AAR 自带 consumer rules 为空，必须整包 keep，否则 release
# 真机 ClassNotFound（OnlineTransducerModelConfig 等被裁剪改名）
-keep class com.k2fsa.sherpa.onnx.** { *; }
