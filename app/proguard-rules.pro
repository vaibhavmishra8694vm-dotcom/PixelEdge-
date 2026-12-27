# PixelEdge ProGuard / R8 Release Rules
# Targeted keeps for Room entities/DAOs/projections, LiteRT reflection, enums
# serialized by name in .pxe / look-pack / DataStore / SavedStateHandle, and GL/Lifecycle callbacks.

# Preserve stack traces, Kotlin metadata, annotations, and generic signatures
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*

# Room database, entities, DAOs, annotated query methods, and non-entity projection rows
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keepclassmembers class * {
    @androidx.room.* <methods>;
}
-keep class com.example.data.local.SnapshotCountRow { *; }

# Keep Lifecycle ViewModel constructors / factories referenced by framework reflection
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-keepclassmembers class * implements androidx.lifecycle.ViewModelProvider$Factory {
    <methods>;
}

# LiteRT native-backed runtime classes (compile-time backend in AndroidAiModelLoader.kt)
-keep class com.google.ai.edge.litert.CompiledModel { *; }
-keep class com.google.ai.edge.litert.CompiledModel$Options { *; }
-keep class com.google.ai.edge.litert.TensorBuffer { *; }
-keep enum com.google.ai.edge.litert.Accelerator { *; }
-dontwarn com.google.ai.edge.litert.**

# Defensive keep for API 29+ thermal / battery-saver queries in AndroidThermalStatusProvider
-keepclassmembers class android.os.PowerManager {
    public int getCurrentThermalStatus();
    public boolean isPowerSaveMode();
}

# Enums serialized by .name and restored via valueOf() / fromStoredName()
# (.pxe recipes, studio look/pack codecs, Room export history, DataStore prefs, SavedStateHandle)
-keep enum com.example.core.graph.EditNodeKind { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.graph.BlendMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.graph.PresetImportConflictStrategy { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.MaskCombineMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.SubjectMaskTarget { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.LookPackCategory { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.ExportFormat { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.ExportScaleMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.ExportColorProfileOption { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.ExportMetadataMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.BatchExportRecipeMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.BatchExportItemStatus { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.ExportHistoryFilter { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.CropAspectRatio { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.CurveChannel { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.ColorWheelZone { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.HslBand { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.MaskToolMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.ui.editor.EditorActiveSheet { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.ui.editor.EditorInteractionMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.ui.gallery.GalleryViewMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.MaskShapeKind { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.ui.editor.StudioToolId { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.ai.AiChannelOrder { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.ai.AiTensorDtype { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.ai.AiTensorLayout { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.BokehApertureShape { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.LensBlurMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.MotionBlurMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.ExportFitMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.WatermarkAnchor { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.FrameAspectRatio { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.FrameStyle { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.HealMode { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.StudioFontFamily { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.TextHorizontalAlign { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.ExportNamingTemplate { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }
-keep enum com.example.core.imaging.ExportPresetProfile { <fields>; public static **[] values(); public static ** valueOf(java.lang.String); }

# OpenGL ES / EGL surface factories & renderer callbacks
-keepclassmembers class * implements android.opengl.GLSurfaceView$Renderer {
    *;
}
-keepclassmembers class * implements android.opengl.GLSurfaceView$EGLWindowSurfaceFactory {
    *;
}

# Kotlin Coroutines service-loader factories
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**

# Strip verbose and debug logs in minified release builds while retaining warnings/errors
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}

# LibRaw 0.22.3 thin JNI bridge transfer objects and progress callback
-keep class com.example.core.imaging.raw.JniLibRawBridge { *; }
-keep class com.example.core.imaging.raw.RawNativeProbeData { *; }
-keep class com.example.core.imaging.raw.RawNativeBayerResult { *; }
-keep class com.example.core.imaging.raw.RawNativeLinearRgbResult { *; }
-keep interface com.example.core.imaging.raw.RawNativeProgressCallback { *; }
-keepclassmembers class * implements com.example.core.imaging.raw.RawNativeProgressCallback {
    public void onProgress(int, java.lang.String);
    public boolean isCancelled();
}
