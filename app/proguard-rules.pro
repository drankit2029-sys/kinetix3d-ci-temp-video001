# Kinetix3D Studio release keep rules (TASK-011A — R8 Full Mode Hardened).
# Module-specific rules live in:
#   - core-model/src/main/resources/META-INF/proguard/core-model.pro
#   - engine-media/consumer-rules.pro
#   - engine-render/consumer-rules.pro

# ---- Kotlin / Serialization Metadata ----
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod, RuntimeVisibleAnnotations
-dontnote kotlinx.serialization.**

# ---- kotlinx.serialization (ProtoBuf ONLY — no JSON dependency) ----
-keepclassmembers class kotlinx.serialization.protobuf.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.protobuf.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.kinetix3d.**$$serializer { *; }
-keepclassmembers class com.kinetix3d.** {
    *** Companion;
}
-keepclasseswithmembers class com.kinetix3d.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# App/UI enum valueOf/values lookups (core-model serializers, VideoMime, and @KinetixPlugin
# are owned solely by core-model/src/main/resources/META-INF/proguard/core-model.pro)
-keepclassmembers enum com.kinetix3d.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep enum com.kinetix3d.ui.ExportFormat { *; }
-keep enum com.kinetix3d.ui.RateControlMode { *; }

# ---- App OS Entry Points & FileProvider ----
-keep class com.kinetix3d.studio.MainActivity { *; }
-keep class com.kinetix3d.studio.ExportForegroundService { *; }
-keep class com.kinetix3d.studio.KinetixApplication { *; }
-keep class com.kinetix3d.studio.ProxyPreemptionController { *; }
-keep class androidx.core.content.FileProvider { *; }
# ---- Media3 Extractor (1.11.1) R8 Hygiene ----
-dontwarn androidx.media3.**
-keep class androidx.media3.extractor.Extractor { *; }

# ---- Release Log Hygiene (TASK-047) ----
# Strip verbose/debug logs (raw media URIs/paths and per-recomposition KinetixRecomp
# SideEffect spam) in R8 release builds while preserving Log.i/w/e for diagnostics.
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}
-assumevalues class android.util.Log {
    public static boolean isLoggable(java.lang.String, int) return false;
    // The return value of v/d is sometimes boxed and stored by the Kotlin
    // coroutine state machine, which alone prevents assumenosideeffects from
    // removing the call. Pinning the value to 0 makes the call dead.
    public static int v(java.lang.String, java.lang.String) return 0;
    public static int d(java.lang.String, java.lang.String) return 0;
}
