# PixelEdge ProGuard / R8 Release Rules
# Keeps Room entities/DAOs/databases, DataStore, Compose/Lifecycle/SavedStateHandle,
# non-destructive EditGraph / .pxe / StudioLookPack models, GPU/GLES, EXIF, and Coil intact.

# Preserve stack traces, Kotlin metadata, annotations, and generics signatures
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*
-keep class kotlin.Metadata { *; }

# Keep Room database, DAOs, Entities, and Query projection rows
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keepclassmembers class * {
    @androidx.room.* <methods>;
}
-keep class com.example.data.local.** { *; }

# Keep Jetpack DataStore Preferences
-keep class androidx.datastore.** { *; }
-dontwarn androidx.datastore.**

# Keep Lifecycle, SavedStateHandle, ViewModels, and Factories
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-keepclassmembers class * implements androidx.lifecycle.ViewModelProvider$Factory {
    <methods>;
}
-keep class com.example.ui.**$Companion { *; }
-keep class androidx.lifecycle.SavedStateHandle { *; }

# Keep PixelEdge Domain, EditGraph, Imaging, .pxe Recipe & LookPack models
-keep class com.example.domain.model.** { *; }
-keep class com.example.core.graph.** { *; }
-keep class com.example.core.imaging.** { *; }
-keep class com.example.core.gpu.** { *; }
-keep class com.example.core.ml.** { *; }
-keep class com.example.core.ai.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.ai.edge.litert.**
-dontwarn kotlinx.serialization.**
-keepclassmembers class android.os.PowerManager {
    public int getCurrentThermalStatus();
    public boolean isPowerSaveMode();
}

# Keep AndroidX ExifInterface & Coil image pipeline
-keep class androidx.exifinterface.media.ExifInterface { *; }
-keep class coil.** { *; }
-dontwarn coil.**

# Keep OpenGL ES / EGL surface factories & renderer callbacks
-keepclassmembers class * implements android.opengl.GLSurfaceView$Renderer {
    *;
}
-keepclassmembers class * implements android.opengl.GLSurfaceView$EGLWindowSurfaceFactory {
    *;
}

# Keep Kotlin Coroutines & Java NIO / JNI helpers used cleanly by Android runtime
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**

# Strip verbose and debug logs in minified release builds while retaining warnings/errors
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}
