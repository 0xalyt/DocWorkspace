package com.docworkspace.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Device credentials live in Keystore-backed encrypted preferences, never in
 * the database, never in logs, never in plain files.
 */
class SecureStore(context: Context) {

    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "docworkspace_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun deviceId(): String {
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (existing != null) return existing
        val generated = java.util.UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
        return generated
    }

    fun token(hostId: String): String? = prefs.getString("token_$hostId", null)

    fun saveToken(hostId: String, token: String) {
        prefs.edit().putString("token_$hostId", token).apply()
    }

    fun clearToken(hostId: String) {
        prefs.edit().remove("token_$hostId").apply()
    }

    var storageQuotaBytes: Long
        get() = prefs.getLong(KEY_QUOTA, com.docworkspace.app.core.StoragePolicy.DEFAULT_QUOTA_BYTES)
        set(value) {
            prefs.edit().putLong(KEY_QUOTA, value).apply()
        }

    private companion object {
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_QUOTA = "storage_quota"
    }
}
