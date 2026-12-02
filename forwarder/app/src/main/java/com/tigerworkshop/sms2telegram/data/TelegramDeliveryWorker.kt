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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Drains the [PendingMessageOutbox] to Telegram, oldest first.
 *
 * Reliability rules (v1.4):
 *  - A message leaves the queue only after Telegram confirms delivery,
 *    and is then written to the outbox's delivered log so the inbox
 *    catch-up scan never queues it twice.
 *  - A retryable failure (no network, HTTP 429, HTTP 5xx) stops the run
 *    and asks WorkManager to retry with backoff — the network is likely
 *    down for every message, not just this one.
 *  - A permanent failure (HTTP 400/401/403/404…) no longer blocks the
 *    queue: the attempt is counted, the worker moves on to the next
 *    message, and after [MAX_PERMANENT_ATTEMPTS] attempts the message
 *    is dropped with a status note instead of poisoning the queue.
 *  - A periodic run every 15 minutes acts as a safety net in case any
 *    one-time trigger was missed.
 */
class TelegramDeliveryWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private val settingsRepository = SettingsRepository(appContext)
    private val outbox = PendingMessageOutbox(appContext)
    private val telegramForwarder = TelegramForwarder()
    private val timeFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ssZ", Locale.US)

    override suspend fun doWork(): Result {
        if (outbox.pendingCount() == 0) {
            notifyStatusUpdated()
            return Result.success()
        }

        if (!settingsRepository.isForwardingEnabled()) {
            saveStatus("${timestamp()} - Forwarding disabled. ${outbox.pendingCount()} pending message(s) waiting.")
            return Result.success()
        }

        val settings = settingsRepository.loadSettings()
        if (settings == null) {
            saveStatus("${timestamp()} - Telegram not configured. ${outbox.pendingCount()} pending message(s) waiting.")
            return Result.success()
        }

        // Snapshot the queue: one poisoned message must not starve the rest.
        for (pendingMessage in outbox.listAll()) {
            // Encrypt at delivery time: the outbox only ever holds plaintext
            // on this device, Telegram only ever sees the SMSENC1 envelope.
            val outgoingMessage = if (settingsRepository.isEncryptionEnabled()) {
                SmsCrypto.encryptForTelegram(
                    settingsRepository.loadEncryptionPassphrase()!!,
                    pendingMessage.message
                )
            } else {
                pendingMessage.message
            }
            val sendResult = telegramForwarder.sendMessage(
                token = settings.apiToken,
                chatId = settings.chatId,
                message = outgoingMessage
            )

            if (sendResult.isSuccess) {
                outbox.remove(pendingMessage.id)
                outbox.recordDelivered(pendingMessage)
                saveStatus("${timestamp()} - From ${pendingMessage.sender} - Delivered. ${outbox.pendingCount()} pending message(s).")
                continue
            }

            val exception = sendResult.exceptionOrNull()
            val errorMessage = exception?.localizedMessage ?: "Unknown Error"

            if (TelegramForwarder.shouldRetry(exception)) {
                saveStatus("${timestamp()} - From ${pendingMessage.sender} - Delivery deferred: $errorMessage. ${outbox.pendingCount()} pending message(s).")
                return Result.retry()
            }

            // Permanent error: count it, drop after the cap, keep draining.
            val attempts = pendingMessage.attempts + 1
            if (attempts >= MAX_PERMANENT_ATTEMPTS) {
                outbox.remove(pendingMessage.id)
                saveStatus("${timestamp()} - From ${pendingMessage.sender} - Dropped after $attempts failed attempts (permanent error: $errorMessage). ${outbox.pendingCount()} pending message(s).")
            } else {
                outbox.incrementAttempts(pendingMessage.id)
                saveStatus("${timestamp()} - From ${pendingMessage.sender} - Delivery failed (attempt $attempts/$MAX_PERMANENT_ATTEMPTS): $errorMessage. Will retry on the next run; continuing with the rest of the queue.")
            }
        }

        return Result.success()
    }

    private fun saveStatus(status: String) {
        settingsRepository.saveLastForwardStatus(status)
        notifyStatusUpdated()
    }

    private fun notifyStatusUpdated() {
        StatusUpdateBus.notifyUpdated()
    }

    private fun timestamp(): String = timeFormatter.format(Date())

    companion object {
        private const val UNIQUE_WORK_NAME = "telegram_delivery"
        private const val PERIODIC_WORK_NAME = "telegram_delivery_periodic"
        private const val MAX_PERMANENT_ATTEMPTS = 5

        private val networkConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        /**
         * @param force cancel any already-scheduled (e.g. backing-off) run
         * first — used by the manual "Retry pending" button so the tap has
         * an immediate effect instead of being swallowed by the existing
         * schedule. Cancelling a run mid-send can re-send one message.
         */
        fun enqueue(context: Context, force: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<TelegramDeliveryWorker>()
                .setConstraints(networkConstraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .build()

            val workManager = WorkManager.getInstance(context)
            if (force) {
                workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            }
            workManager.enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request
            )
        }

        /** Safety net: drain the queue every 15 minutes even if no new SMS arrived. */
        fun enqueuePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<TelegramDeliveryWorker>(15, TimeUnit.MINUTES)
                .setConstraints(networkConstraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}
