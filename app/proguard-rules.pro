# Room generated DAOs are reached reflectively through the generated _Impl.
-keep class com.ondatv.data.local.** { *; }
# Moshi's JsonReader is used directly (no reflective adapters), so no extra
# rules are needed for it, but keep okhttp's platform shims quiet.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
