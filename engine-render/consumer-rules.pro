# Consumer R8 rules for :engine-render (Filament 1.80.1 / gltfio / utils JNI)
-dontwarn com.google.android.proguard.**
-keepclasseswithmembernames,includedescriptorclasses class com.google.android.filament.** {
    native <methods>;
}
-keep class com.google.android.filament.Filament { *; }
-keep class com.google.android.filament.Engine { *; }
-keep class com.google.android.filament.Engine$** { *; }
-keep class com.google.android.filament.Renderer { *; }
-keep class com.google.android.filament.Renderer$** { *; }
-keep class com.google.android.filament.Scene { *; }
-keep class com.google.android.filament.View { *; }
-keep class com.google.android.filament.View$** { *; }
-keep class com.google.android.filament.Camera { *; }
-keep class com.google.android.filament.Camera$** { *; }
-keep class com.google.android.filament.Texture { *; }
-keep class com.google.android.filament.Texture$** { *; }
-keep class com.google.android.filament.RenderTarget { *; }
-keep class com.google.android.filament.RenderTarget$** { *; }
-keep class com.google.android.filament.EntityManager { *; }
-keep class com.google.android.filament.Fence { *; }
-keep class com.google.android.filament.LightManager { *; }
-keep class com.google.android.filament.LightManager$** { *; }
-keep class com.google.android.filament.IndirectLight { *; }
-keep class com.google.android.filament.IndirectLight$** { *; }
-keep class com.google.android.filament.Skybox { *; }
-keep class com.google.android.filament.Skybox$** { *; }
-keep class com.google.android.filament.SwapChain { *; }
-keep class com.google.android.filament.Viewport { *; }
-keep class com.google.android.filament.Stream { *; }
-keep class com.google.android.filament.Material { *; }
-keep class com.google.android.filament.MaterialInstance { *; }
-keep class com.google.android.filament.Box { *; }
-keep class com.google.android.filament.RenderableManager { *; }
-keep class com.google.android.filament.TransformManager { *; }
-keep class com.google.android.filament.gltfio.** { *; }
-keep class com.google.android.filament.utils.Utils { *; }
-keep class com.google.android.filament.utils.KTX1Loader { *; }
-keep class com.google.android.filament.android.DisplayHelper { *; }
-keep class com.google.android.filament.android.UiHelper { *; }
-keep @com.google.android.filament.proguard.UsedByNative class * { *; }
-keepclassmembers class * {
    @com.google.android.filament.proguard.UsedByNative <fields>;
    @com.google.android.filament.proguard.UsedByNative <methods>;
}
