# Keep Wear OS entry points invoked by the system / WorkManager
-keep class com.pinvoice.wear.MainActivity { *; }
-keep class com.pinvoice.wear.PinVoiceTileService { *; }
-keep class com.pinvoice.wear.WatchPurgeReceiverService { *; }
-keep class com.pinvoice.wear.WearUploadWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep Wear Data Layer callbacks
-keep class com.google.android.gms.wearable.** { *; }
-dontwarn com.google.android.gms.wearable.**

# Preserve kotlinx.serialization metadata if referenced by :shared
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
