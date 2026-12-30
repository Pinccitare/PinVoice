# Keep Wear OS entry points invoked by the system / WorkManager
-keep class com.pinvoice.wear.MainActivity { *; }
-keep class com.pinvoice.wear.PinVoiceTileService { *; }
-keep class com.pinvoice.wear.WatchPurgeReceiverService { *; }
-keep class com.pinvoice.wear.WearUploadWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# CRITICAL FIX (AGP 9 / R8): room-runtime 2.6.1 only has `-keep class * extends androidx.room.RoomDatabase`
# without `<init>()`, causing R8 to strip WorkDatabase_Impl.<init>() and crashing WorkManagerInitializer on launch.
-keep class * extends androidx.room.RoomDatabase {
    public <init>();
    public *;
}
-keep class androidx.work.impl.WorkDatabase_Impl { *; }

# Keep WorkManager / Startup initializers instantiated via reflection
-keep class * extends androidx.startup.Initializer {
    public <init>();
}
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep Wear Data Layer callbacks
-keep class com.google.android.gms.wearable.** { *; }
-dontwarn com.google.android.gms.wearable.**

# Preserve kotlinx.serialization metadata if referenced by :shared
-keepattributes *Annotation*, InnerClasses, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
