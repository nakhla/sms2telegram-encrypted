package com.tigerworkshop.sms2telegramreader.data

import android.content.Context
import androidx.core.content.edit

/**
 * TDLib login settings, stored only on this device.
 *
 * apiId / apiHash are the *application* credentials for a Telegram API
 * client, obtained free at https://my.telegram.org → API development
 * tools. They identify this app to Telegram; they are NOT the bot token
 * and NOT the user's password. They are entered in the app only — never
 * send them to anyone (including Muse) in chat.
 */
class TdlibSettings(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(apiId: Int, apiHash: String, phone: String) {
        prefs.edit {
            putInt(KEY_API_ID, apiId)
            putString(KEY_API_HASH, apiHash.trim())
            putString(KEY_PHONE, phone.trim())
        }
    }

    fun loadApiId(): Int = prefs.getInt(KEY_API_ID, 0).takeIf { it != 0 } ?: 0
    fun loadApiHash(): String? = prefs.getString(KEY_API_HASH, null)?.takeIf { it.isNotBlank() }
    fun loadPhone(): String? = prefs.getString(KEY_PHONE, null)?.takeIf { it.isNotBlank() }
    fun isConfigured(): Boolean = loadApiId() != 0 && loadApiHash() != null

    fun clear() {
        prefs.edit { clear() }
    }

    companion object {
        private const val PREFS_NAME = "sms_reader_tdlib_prefs"
        private const val KEY_API_ID = "tdlib_api_id"
        private const val KEY_API_HASH = "tdlib_api_hash"
        private const val KEY_PHONE = "tdlib_phone"
    }
}
