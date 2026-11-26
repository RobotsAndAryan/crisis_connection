# Keep Firebase AI Logic, Firestore, and Compose models intact in release builds
-keep class com.crisisconnection.android.** { *; }
-dontwarn com.google.firebase.ai.**
