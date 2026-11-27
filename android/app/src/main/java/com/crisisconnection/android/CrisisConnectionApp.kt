package com.crisisconnection.android

import android.app.Application
import android.content.pm.ApplicationInfo
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.firestoreSettings
import com.google.firebase.firestore.persistentCacheSettings

/**
 * Initializes primary [DEFAULT] FirebaseApp for fast Auth + Firestore cross-device sync,
 * and a dedicated "crisis-ai" FirebaseApp carrying App Check for Firebase AI Logic.
 */
class CrisisConnectionApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val app = FirebaseApp.initializeApp(this) ?: FirebaseApp.getApps(this).firstOrNull()
        if (app != null) {
            runCatching {
                val firestore = FirebaseFirestore.getInstance(app)
                firestore.firestoreSettings = firestoreSettings {
                    setLocalCacheSettings(persistentCacheSettings { })
                }
            }
            runCatching {
                val aiApp = FirebaseApp.getApps(this).firstOrNull { it.name == "crisis-ai" }
                    ?: FirebaseApp.initializeApp(this, app.options, "crisis-ai")
                val appCheck = FirebaseAppCheck.getInstance(aiApp)
                val isDebug = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
                val providerFactory = if (isDebug) {
                    DebugAppCheckProviderFactory.getInstance()
                } else {
                    PlayIntegrityAppCheckProviderFactory.getInstance()
                }
                appCheck.installAppCheckProviderFactory(providerFactory)
            }
        }
    }
}
