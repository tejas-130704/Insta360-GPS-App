package com.survey.s2p.survey360.core

import android.content.Context
import androidx.core.content.edit
import com.survey.s2p.InstaApp

object SessionManager {
    private const val PREF_NAME = "survey360_session"
    private const val KEY_USER_ID = "user_id"
    private const val KEY_NAME = "name"
    private const val KEY_EMAIL = "email"
    private const val KEY_TOKEN = "token"
    private const val KEY_LAST_ONLINE_EPOCH_MS = "last_online_epoch_ms"

    private val prefs by lazy {
        InstaApp.instance.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun saveSession(userId: Long, name: String, email: String, token: String) {
        prefs.edit {
            putLong(KEY_USER_ID, userId)
            putString(KEY_NAME, name)
            putString(KEY_EMAIL, email)
            putString(KEY_TOKEN, token)
            putLong(KEY_LAST_ONLINE_EPOCH_MS, System.currentTimeMillis())
        }
    }

    fun clearSession() {
        prefs.edit { clear() }
    }

    fun isLoggedIn(): Boolean = prefs.getString(KEY_TOKEN, null).isNullOrBlank().not()

    fun userId(): Long = prefs.getLong(KEY_USER_ID, -1L)
    fun userName(): String = prefs.getString(KEY_NAME, "") ?: ""
    fun email(): String = prefs.getString(KEY_EMAIL, "") ?: ""
    fun token(): String = prefs.getString(KEY_TOKEN, "") ?: ""

    fun markOnlineNow() {
        if (!isLoggedIn()) return
        prefs.edit { putLong(KEY_LAST_ONLINE_EPOCH_MS, System.currentTimeMillis()) }
    }

    fun shouldAutoLogoutDueToOffline(offlineHours: Int = 48): Boolean {
        if (!isLoggedIn()) return false
        val lastOnline = prefs.getLong(KEY_LAST_ONLINE_EPOCH_MS, 0L)
        if (lastOnline <= 0L) return true
        val offlineMs = System.currentTimeMillis() - lastOnline
        val thresholdMs = offlineHours.toLong() * 60L * 60L * 1000L
        return offlineMs > thresholdMs
    }
}
