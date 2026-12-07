package com.tgmx.app

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

object ZxergramFirebase {
    private const val APP_NAME = "zxergram"
    private const val PREFS = "zxergram_push"

    fun app(context: Context): FirebaseApp? {
        if (BuildConfig.FIREBASE_API_KEY.isBlank() ||
            BuildConfig.FIREBASE_APP_ID.isBlank() ||
            BuildConfig.FIREBASE_PROJECT_ID.isBlank() ||
            BuildConfig.FIREBASE_SENDER_ID.isBlank()) return null
        return runCatching { FirebaseApp.getInstance(APP_NAME) }.getOrElse {
            runCatching {
                FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
                    .setApiKey(BuildConfig.FIREBASE_API_KEY)
                    .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                    .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
                    .build(), APP_NAME)
            }.getOrNull()
        }
    }

    fun saveToken(context: Context, token: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("fcm_token", token).apply()
    }

    fun installationId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = prefs.getString("installation_id", null)
        if (!current.isNullOrBlank()) return current
        val created = UUID.randomUUID().toString()
        prefs.edit().putString("installation_id", created).apply()
        return created
    }
}

class ZxergramMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        ZxergramFirebase.saveToken(this, token)
        val accessToken = SecureSessionStore(this).read() ?: return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                TgmApi(BuildConfig.ZXERGRAM_API_BASE_URL).registerPushDevice(
                    accessToken, ZxergramFirebase.installationId(this@ZxergramMessagingService),
                    "fcm", token, "Android"
                )
            }
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        // Notification payloads are displayed by Android when the app is backgrounded.
        // Foreground in-app notification rendering is handled by the app notification inbox.
    }
}
