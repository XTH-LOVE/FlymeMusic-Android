# gomobile AAR 自带 consumer rules 已 keep go.** 与 com.xthlove.flymemusic.**
# （Go JNI 桥按类名回调，App 类名被 keep 保证不闪退；库代码仍会被裁剪）
# Manifest 组件（MainActivity/PlaybackService/DownloadService/MusicWidgetProvider）
# 由 R8 依据 Manifest 自动 keep。
-keepattributes Signature, InnerClasses, EnclosingMethod
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
