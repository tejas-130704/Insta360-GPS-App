# ============================================================
# Survey360 ProGuard / R8 Rules
# ============================================================

# ─── Insta360 / Arashi Vision SDK ──────────────────────────
# Uses JNI — native code calls back into Java/Kotlin.
# Every public class/method must be kept or native bridge crashes.
-keep class com.arashivision.** { *; }
-keep interface com.arashivision.** { *; }
-keep enum com.arashivision.** { *; }
-dontwarn com.arashivision.**

# ─── Qualcomm SNPE (Neural Processing Engine) ──────────────
-keep class com.qualcomm.** { *; }
-dontwarn com.qualcomm.**
-dontwarn com.google.vrtoolkit.**

# ─── Glide ─────────────────────────────────────────────────
-keep public class * implements com.bumptech.glide.module.GlideModule
-keep class * extends com.bumptech.glide.module.AppGlideModule { <init>(...); }
-keep public enum com.bumptech.glide.load.ImageHeaderParser$** {
    **[] $VALUES;
    public *;
}
-dontwarn com.bumptech.glide.**
-keep class com.survey.s2p.glide.** { *; }

# ─── Retrofit + OkHttp ─────────────────────────────────────
-keep class retrofit2.** { *; }
-keepattributes Signature
-keepattributes InnerClasses,EnclosingMethod
-keepattributes Exceptions
-keepattributes *Annotation*
-dontwarn retrofit2.**
-keep class okhttp3.** { *; }
-keep interface okhttp3.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**

# ─── Gson / Data models ────────────────────────────────────
-keep class com.google.gson.** { *; }
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer
-keep class com.survey.s2p.survey360.data.** { *; }
-keep class com.survey.s2p.survey360.network.** { *; }

# ─── Room Database ─────────────────────────────────────────
-keep class androidx.room.** { *; }
-keep @androidx.room.Database class * { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-dontwarn androidx.room.**

# ─── Kotlin ────────────────────────────────────────────────
-keep class kotlin.** { *; }
-keep class kotlin.Metadata { *; }
-dontwarn kotlin.**
-keepclassmembers class **$WhenMappings { <fields>; }
-keep class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**

# ─── AndroidX / Lifecycle ──────────────────────────────────
-keep class androidx.lifecycle.** { *; }
-dontwarn androidx.lifecycle.**

# ─── App entry points ──────────────────────────────────────
-keep class com.survey.s2p.BuildConfig { *; }
-keep class com.survey.s2p.InstaApp { *; }
-keep class com.survey.s2p.** { *; }
-keepclassmembers class com.survey.s2p.** { *; }

# ─── Third-party UI libraries ──────────────────────────────
-keep class com.airbnb.lottie.** { *; }
-dontwarn com.airbnb.lottie.**
-keep class com.geyifeng.immersionbar.** { *; }
-dontwarn com.geyifeng.immersionbar.**
-keep class com.hjq.permissions.** { *; }
-dontwarn com.hjq.permissions.**
-keep class com.hyman.flowlayout.** { *; }
-dontwarn com.hyman.flowlayout.**
-keep class com.elvishew.xlog.** { *; }
-dontwarn com.elvishew.xlog.**
-keep class arte.programar.materialfile.** { *; }
-dontwarn arte.programar.materialfile.**

# ─── Standard Android rules ────────────────────────────────
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}
-keepclasseswithmembernames class * { native <methods>; }
-keepclasseswithmembers class * {
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# ─── Stack trace readability ───────────────────────────────
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile