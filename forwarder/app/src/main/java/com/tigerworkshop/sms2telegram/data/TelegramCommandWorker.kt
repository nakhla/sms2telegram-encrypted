package com.tigerworkshop.sms2telegram.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.tigerworkshop.sms2telegram.crypto.SmsCrypto
import com.tigerworkshop.sms2telegram.sms.SmsSender
import java.util.concurrent.TimeUnit

/**
 * Polls the bot for remote commands sent from the configured chat only.
 *
 * Supported commands (sent to the bot in Telegram, or from the Reader app):
 *   /sendsms +15551234567 Hello there          (plaintext form)
 *   /sendsms_enc SMSENC1:...                    (encrypted form, recommended)
 *        decrypted payload format:
 *            SENDSMS
 *            +15551234567
 *            Hello there (may be multi-line)
 *
 * Security model:
 *  - Only messages whose chat_id equals the configured Chat ID are honoured.
 *    Anyone else messaging your bot is ignored. Keep your Chat ID private.
 *  - The encrypted form keeps the destination number and message body hidden
 *    from Telegram's servers, exactly like forwarded SMS.
 *  - The worker is off unless "Remote /sendsms commands" is enabled in the app,
 *    and sending also requires the SEND_SMS permission on this phone.
 *
 * Updates are fetched WITHOUT an offset (see TelegramForwarder.fetchAllUpdates)
 * and deduped via SettingsRepository's processed-ID list, so this poller and
 * the Reader app do not consume each other's updates.
 */
class TelegramCommandWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private val settingsRepository = SettingsRepository(appContext)
    private val telegramForwarder = TelegramForwarder()

    override suspend fun doWork(): Result {
        if (!settingsRepository.isRemoteCommandsEnabled()) return Result.success()
        val settings = settingsRepository.loadSettings() ?: return Result.success()

        val updatesResult = telegramForwarder.fetchAllUpdates(settings.apiToken)
        val updates = updatesResult.getOrNull() ?: return Result.retry()
        val processed = settingsRepository.loadProcessedCommandIds()

        for (update in updates.sortedBy { it.updateId }) {
            if (update.updateId in processed) continue
            val text = update.text.trim()
            val isCommand = text.startsWith("/sendsms")
            if (!isCommand) continue
            // Mark first so a crash/retry never sends the same SMS twice.
            settingsRepository.markCommandProcessed(update.updateId)

            if (update.chatId.toString() != settings.chatId) continue // not our owner chat

            val reply = handleCommand(text)
            val outgoing = if (settingsRepository.isEncryptionEnabled()) {
                SmsCrypto.encryptForTelegram(settingsRepository.loadEncryptionPassphrase()!!, reply)
            } else {
                reply
            }
            telegramForwarder.sendMessage(settings.apiToken, settings.chatId, outgoing)
        }
        return Result.success()
    }

    /** Executes one command text, returns a human-readable result for the reply. */
    internal fun handleCommand(rawText: String): String {
        val text = rawText.trim()
        return when {
            text.startsWith("/sendsms_enc") -> handleEncryptedCommand(text)
            text.startsWith("/sendsms") -> {
                // "/sendsms +15551234567 Hello there" (also "/sendsms@BotName ...")
                val withoutCommand = text
                    .removePrefix("/sendsms")
                    .replace(Regex("""^@\S+\s*"""), "")
                    .trim()
                val parts = withoutCommand.split(Regex("""\s+"""), limit = 2)
                if (parts.size < 2) {
                    "❌ Usage: /sendsms [phonenumber] [text]"
                } else {
                    sendSms(parts[0], parts[1])
                }
            }
            else -> "❌ Unknown command"
        }
    }

    private fun handleEncryptedCommand(text: String): String {
        val passphrase = settingsRepository.loadEncryptionPassphrase()
            ?: return "❌ Encryption is not configured on the forwarder phone"
        val decrypted = try {
            SmsCrypto.decrypt(passphrase, text)
        } catch (e: Exception) {
            return "❌ Could not decrypt /sendsms_enc command (wrong key or corrupted)"
        }
        val lines = decrypted.lines()
        if (lines.isEmpty() || lines[0].trim() != "SENDSMS") {
            return "❌ Decrypted payload is not a SENDSMS command"
        }
        val phone = lines.getOrNull(1)?.trim().orEmpty()
        val body = lines.drop(2).joinToString("\n").trim()
        return sendSms(phone, body)
    }

    private fun sendSms(phone: String, body: String): String {
        val error = SmsSender.send(applicationContext, phone, body)
        return if (error == null) {
            "✅ SMS sent to $phone: $body"
        } else {
            "❌ Failed to send SMS to $phone: $error"
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "telegram_command_poll"
        private const val ONE_TIME_WORK_NAME = "telegram_command_poll_once"

        private fun constraints() = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        /** Periodic polling — WorkManager's minimum period is 15 minutes. */
        fun enqueuePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<TelegramCommandWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request
            )
        }

        /** Immediate one-off poll (e.g. when the app is opened / a button is tapped). */
        fun enqueueNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<TelegramCommandWorker>()
                .setConstraints(constraints())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME, ExistingWorkPolicy.REPLACE, request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
            WorkManager.getInstance(context).cancelUniqueWork(ONE_TIME_WORK_NAME)
        }
    }
}
