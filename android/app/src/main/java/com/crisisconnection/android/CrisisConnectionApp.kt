package com.crisisconnection.android

import android.app.Application
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.firestoreSettings
import com.google.firebase.firestore.persistentCacheSettings

/**
 * Initializes Firebase App Check, Firestore persistent offline cache, and Firebase AI Logic
 * when google-services.json is configured, while failing gracefully into offline sandbox mode otherwise.
 */
class CrisisConnectionApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val app = FirebaseApp.initializeApp(this) ?: FirebaseApp.getApps(this).firstOrNull()
        if (app != null) {
            runCatching {
                val appCheck = FirebaseAppCheck.getInstance()
                appCheck.installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance())
            }
            runCatching {
                val firestore = FirebaseFirestore.getInstance()
                firestore.firestoreSettings = firestoreSettings {
                    setLocalCacheSettings(persistentCacheSettings { })
                }
            }
        }
    }
}
