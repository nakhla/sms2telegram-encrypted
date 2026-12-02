package com.tigerworkshop.sms2telegram.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Catch-up scan of the phone's SMS inbox.
 *
 * Why this exists: Android does not deliver SMS_RECEIVED broadcasts to a
 * force-stopped app, and many phone makers aggressively kill background
 * apps. SMS that arrive in that state never reach [SmsReceiver], so they
 * never enter the outbox — reopening the app could not forward them,
 * because as far as the app knew they didn't exist.
 *
 * The scan reads the system SMS inbox (needs READ_SMS) for messages newer
 * than the saved watermark and queues any that are neither already queued
 * nor already delivered (see [PendingMessageOutbox.isKnownMessage]). The
 * first ever scan looks back [FIRST_SCAN_LOOKBACK_MS] so a fresh install
 * doesn't flood Telegram with the phone's whole history; afterwards the
 * watermark only moves forward, with a small overlap window for safety.
 *
 * @return how many missed messages were newly queued.
 */
object SmsInboxScanner {

    private const val FIRST_SCAN_LOOKBACK_MS = 48L * 60 * 60 * 1000
    private const val OVERLAP_MS = 5L * 60 * 1000

    fun hasReadSmsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED

    fun scan(context: Context): Int {
        val appContext = context.applicationContext
        if (!hasReadSmsPermission(appContext)) return 0

        val settings = SettingsRepository(appContext)
        if (!settings.isForwardingEnabled() || settings.loadSettings() == null) return 0

        val outbox = PendingMessageOutbox(appContext)
        val now = System.currentTimeMillis()
        val savedWatermark = settings.loadInboxScanWatermark()
        val from = if (savedWatermark == 0L) {
            now - FIRST_SCAN_LOOKBACK_MS
        } else {
            savedWatermark - OVERLAP_MS
        }

        val timeFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ssZ", Locale.US)
        var added = 0
        var newestSeen = savedWatermark

        val cursor = try {
            appContext.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} > ?",
                arrayOf(from.toString()),
                "${Telephony.Sms.DATE} ASC"
            )
        } catch (_: Exception) {
            null
        } ?: return 0

        cursor.use {
            val addressIdx = it.getColumnIndex(Telephony.Sms.ADDRESS)
            val bodyIdx = it.getColumnIndex(Telephony.Sms.BODY)
            val dateIdx = it.getColumnIndex(Telephony.Sms.DATE)
            if (addressIdx < 0 || bodyIdx < 0 || dateIdx < 0) return 0
            while (it.moveToNext()) {
                val sender = it.getString(addressIdx) ?: "Unknown"
                val body = it.getString(bodyIdx) ?: ""
                val date = it.getLong(dateIdx)
                if (date > newestSeen) newestSeen = date
                if (body.isBlank()) continue
                if (outbox.isKnownMessage(sender, body.trim(), date)) continue

                val formattedMessage = buildString {
                    appendLine("From: $sender")
                    appendLine("Time: ${timeFormatter.format(Date(date))}")
                    appendLine()
                    append(body)
                }
                outbox.enqueue(sender = sender, message = formattedMessage, queuedAtMillis = date)
                added++
            }
        }

        if (newestSeen > savedWatermark) {
            settings.saveInboxScanWatermark(newestSeen)
        }
        if (added > 0) {
            settings.saveLastForwardStatus(
                "${timeFormatter.format(Date())} - Catch-up scan found $added missed SMS. ${outbox.pendingCount()} pending message(s)."
            )
            StatusUpdateBus.notifyUpdated()
            TelegramDeliveryWorker.enqueue(appContext)
        }
        return added
    }
}
