package com.iris.app

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/** Firebase App Check attests the app to the AI gateway; it contains no AI provider secret. */
object AppCheckRuntime {
    private const val APP_NAME = "iris-ai"

    fun initialize(context: Context) {
        if (BuildConfig.FIREBASE_APP_ID.isBlank() || BuildConfig.FIREBASE_API_KEY.isBlank() ||
            BuildConfig.FIREBASE_PROJECT_ID.isBlank()) return
        try {
            val app = FirebaseApp.getApps(context).firstOrNull { it.name == APP_NAME }
                ?: FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                    .setApiKey(BuildConfig.FIREBASE_API_KEY)
                    .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                    .build(), APP_NAME)
                ?: return
            val provider = if (BuildConfig.DEBUG) DebugAppCheckProviderFactory.getInstance()
                else PlayIntegrityAppCheckProviderFactory.getInstance()
            FirebaseAppCheck.getInstance(app).installAppCheckProviderFactory(provider)
        } catch (_: Exception) {
            // Local AR, detection, cards, and the built-in assistant stay usable without setup.
        }
    }

    fun token(context: Context): String? {
        return try {
            val app = FirebaseApp.getApps(context).firstOrNull { it.name == APP_NAME } ?: return null
            Tasks.await(FirebaseAppCheck.getInstance(app).getAppCheckToken(false), 12, TimeUnit.SECONDS).token
        } catch (_: Exception) { null }
    }
}
