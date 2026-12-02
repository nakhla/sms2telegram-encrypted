package com.tigerworkshop.sms2telegram.data

import android.content.Context
import androidx.core.content.edit

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveSettings(token: String, chatId: String) {
        prefs.edit {
            putString(KEY_API_TOKEN, token.trim())
            putString(KEY_CHAT_ID, chatId.trim())
        }
    }

    fun loadSettings(): TelegramSettings? {
        val token = prefs.getString(KEY_API_TOKEN, null)?.takeIf { it.isNotBlank() }
        val chatId = prefs.getString(KEY_CHAT_ID, null)?.takeIf { it.isNotBlank() }
        return if (token != null && chatId != null) {
            TelegramSettings(token, chatId)
        } else {
            null
        }
    }

    fun isFirstLaunch(): Boolean = prefs.getBoolean(KEY_FIRST_LAUNCH, true)

    fun setFirstLaunch(isFirstLaunch: Boolean) {
        prefs.edit {
            putBoolean(KEY_FIRST_LAUNCH, isFirstLaunch)
        }
    }

    fun saveLastForwardStatus(status: String) {
        prefs.edit {
            putString(KEY_LAST_STATUS, status)
        }
    }

    fun loadLastForwardStatus(): String? = prefs.getString(KEY_LAST_STATUS, null)

    fun isForwardingEnabled(): Boolean = prefs.getBoolean(KEY_FORWARDING_ENABLED, true)

    fun setForwardingEnabled(enabled: Boolean) {
        prefs.edit {
            putBoolean(KEY_FORWARDING_ENABLED, enabled)
        }
    }

    // --- Encryption (SMSENC1) ---
    fun saveEncryption(passphrase: String, enabled: Boolean) {
        prefs.edit {
            putString(KEY_ENCRYPTION_PASSPHRASE, passphrase.trim())
            putBoolean(KEY_ENCRYPTION_ENABLED, enabled)
        }
    }

    fun loadEncryptionPassphrase(): String? =
        prefs.getString(KEY_ENCRYPTION_PASSPHRASE, null)?.takeIf { it.isNotBlank() }

    fun isEncryptionEnabled(): Boolean =
        prefs.getBoolean(KEY_ENCRYPTION_ENABLED, false) && loadEncryptionPassphrase() != null

    fun setEncryptionEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_ENCRYPTION_ENABLED, enabled) }
    }

    // --- Remote /sendsms commands ---
    fun isRemoteCommandsEnabled(): Boolean = prefs.getBoolean(KEY_REMOTE_COMMANDS_ENABLED, false)

    fun setRemoteCommandsEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_REMOTE_COMMANDS_ENABLED, enabled) }
    }

    /** IDs of Telegram updates already handled as commands (dedupe, last 200 kept). */
    fun loadProcessedCommandIds(): Set<Long> =
        prefs.getString(KEY_PROCESSED_COMMAND_IDS, null)
            ?.split(",")?.mapNotNull { it.trim().toLongOrNull() }?.toSet() ?: emptySet()

    fun markCommandProcessed(updateId: Long) {
        val updated = (loadProcessedCommandIds() + updateId).toList().takeLast(200)
        prefs.edit { putString(KEY_PROCESSED_COMMAND_IDS, updated.joinToString(",")) }
    }

    // --- Reliability: boot start, foreground service, inbox catch-up scan ---
    /** Start the forwarder automatically when the phone boots (default on). */
    fun isBootStartEnabled(): Boolean = prefs.getBoolean(KEY_BOOT_START_ENABLED, true)

    fun setBootStartEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_BOOT_START_ENABLED, enabled) }
    }

    /** Keep a persistent foreground service running so the OS doesn't kill the app. */
    fun isForegroundServiceEnabled(): Boolean = prefs.getBoolean(KEY_FOREGROUND_SERVICE_ENABLED, false)

    fun setForegroundServiceEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_FOREGROUND_SERVICE_ENABLED, enabled) }
    }

    /** Newest SMS inbox timestamp already examined by the catch-up scan (0 = never). */
    fun loadInboxScanWatermark(): Long = prefs.getLong(KEY_INBOX_SCAN_WATERMARK, 0L)

    fun saveInboxScanWatermark(millis: Long) {
        prefs.edit { putLong(KEY_INBOX_SCAN_WATERMARK, millis) }
    }

    fun isShowSimNameEnabled(): Boolean = prefs.getBoolean(KEY_SHOW_SIM_NAME, false)

    fun setShowSimNameEnabled(enabled: Boolean) {
        prefs.edit {
            putBoolean(KEY_SHOW_SIM_NAME, enabled)
        }
    }

    data class TelegramSettings(
        val apiToken: String,
        val chatId: String
    )

    companion object {
        private const val PREFS_NAME = "sms_forwarder_prefs"
        private const val KEY_API_TOKEN = "api_token"
        private const val KEY_CHAT_ID = "chat_id"
        private const val KEY_LAST_STATUS = "last_forward_status"
        private const val KEY_FORWARDING_ENABLED = "forwarding_enabled"
        private const val KEY_FIRST_LAUNCH = "first_launch"
        private const val KEY_SHOW_SIM_NAME = "show_sim_name"
        private const val KEY_ENCRYPTION_PASSPHRASE = "encryption_passphrase"
        private const val KEY_ENCRYPTION_ENABLED = "encryption_enabled"
        private const val KEY_REMOTE_COMMANDS_ENABLED = "remote_commands_enabled"
        private const val KEY_PROCESSED_COMMAND_IDS = "processed_command_ids"
        private const val KEY_BOOT_START_ENABLED = "boot_start_enabled"
        private const val KEY_FOREGROUND_SERVICE_ENABLED = "foreground_service_enabled"
        private const val KEY_INBOX_SCAN_WATERMARK = "inbox_scan_watermark"
    }
}
