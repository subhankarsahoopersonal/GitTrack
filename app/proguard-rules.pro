# --- Crash Stack Traces (keep line numbers, hide local file paths) ---
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# --- Annotations, Generics & Reflection Metadata ---
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# --- GitTrack Data Models ---
-keep class com.subha.gittrack.ContributionDay { *; }
-keep class com.subha.gittrack.GitHubUserStats { *; }
-keep class com.subha.gittrack.FriendFeedEvent { *; }
-keep class com.subha.gittrack.TrackedDeveloper { *; }
-keep class com.subha.gittrack.ApiQuotaInfo { *; }
-keep class com.subha.gittrack.ReleaseUpdateInfo { *; }

# --- AndroidX Navigation & Fragments ---
-keepnames class * extends androidx.fragment.app.Fragment
-keepclassmembers class * extends androidx.fragment.app.Fragment {
    public <init>();
}

# --- Firebase & Google Play Services ---
-keepclassmembers class * {
    @androidx.annotation.Keep <fields>;
    @androidx.annotation.Keep <methods>;
}
-keep class * extends com.google.firebase.messaging.FirebaseMessagingService {
    public <init>();
}
-dontwarn com.google.firebase.**
-dontwarn com.google.android.gms.**

# --- OkHttp & Kotlin Coroutines ---
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# --- Coil Image Loader ---
-keep class coil.util.** { *; }
-dontwarn coil.**

# --- EncryptedSharedPreferences / Tink (safe if dependency stays in Gradle) ---
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# --- Strip verbose/debug logs in release builds ---
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}

# --- Home Screen Widget & WorkManager ---
-keep class com.subha.gittrack.GitTrackWidgetProvider { *; }
-keep class com.subha.gittrack.GitTrackWidgetSyncWorker { *; }