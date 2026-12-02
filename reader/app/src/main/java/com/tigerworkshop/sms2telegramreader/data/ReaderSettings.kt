package com.tigerworkshop.sms2telegramreader.data

import android.content.Context
import androidx.core.content.edit

class ReaderSettings(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun save(token: String, chatId: String, passphrase: String) {
        prefs.edit {
            putString(KEY_API_TOKEN, token.trim())
            putString(KEY_CHAT_ID, chatId.trim())
            putString(KEY_PASSPHRASE, passphrase.trim())
        }
    }

    fun loadToken(): String? = prefs.getString(KEY_API_TOKEN, null)?.takeIf { it.isNotBlank() }
    fun loadChatId(): String? = prefs.getString(KEY_CHAT_ID, null)?.takeIf { it.isNotBlank() }
    fun loadPassphrase(): String? = prefs.getString(KEY_PASSPHRASE, null)?.takeIf { it.isNotBlank() }
    fun isConfigured(): Boolean = loadToken() != null && loadChatId() != null && loadPassphrase() != null

    companion object {
        private const val PREFS_NAME = "sms_reader_prefs"
        private const val KEY_API_TOKEN = "api_token"
        private const val KEY_CHAT_ID = "chat_id"
        private const val KEY_PASSPHRASE = "encryption_passphrase"
    }
}
