# http://developer.android.com/guide/developing/tools/proguard.html

-dontwarn **

# Notification reading: manifest-declared listener/receiver keep names.
-keep class com.dustan.skipread.speak.SpeakService { *; }
-keep class com.dustan.skipread.speak.ToggleMasterReceiver { *; }
-keep class com.dustan.skipread.speak.BootReceiver { *; }

# WorkManager builds its Room database reflectively at startup
# (InitializationProvider -> WorkManagerInitializer -> WorkDatabase_Impl).
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class androidx.work.impl.WorkManagerInitializer { *; }
-keep class * extends androidx.room.RoomDatabase { <init>(); }
