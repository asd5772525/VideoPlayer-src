# ---- kotlinx.serialization ----
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.vplayer.app.**$$serializer { *; }
-keepclassmembers class com.vplayer.app.** { *** Companion; }
-keepclasseswithmembers class com.vplayer.app.** { kotlinx.serialization.KSerializer serializer(...); }

# ---- 数据模型 / Room ----
-keep class com.vplayer.app.data.model.** { *; }
-keep class com.vplayer.app.data.db.** { *; }

# ---- OkHttp ----
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ---- Media3 ----
-dontwarn androidx.media3.**

# ---- WebView JS 接口（嗅探） ----
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ---- IJK 内核（native 代码按名字回调 Java，不能混淆 / 删除） ----
-keep class tv.danmaku.ijk.media.player.** { *; }
-dontwarn tv.danmaku.ijk.media.player.**

# ---- v1.5.2 FFmpeg 软解（DefaultRenderersFactory 按类名反射创建；.so 回调 Java） ----
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { <init>(...); }
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary { *; }
-dontwarn androidx.media3.decoder.ffmpeg.**

# ---- v1.6 书源 JS（Rhino 通过反射调用 java.* 辅助对象的公开方法；Rhino 自身也大量用反射） ----
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn javax.lang.model.**
-keep class com.vplayer.app.book.rule.JsHelper { public *; }
-keep class com.vplayer.app.book.rule.JsSource { public *; }
-keep class com.vplayer.app.book.rule.JsBook { public *; }
# jsoup 可选依赖（re2j）
-dontwarn com.google.re2j.**
-dontwarn org.jspecify.**
