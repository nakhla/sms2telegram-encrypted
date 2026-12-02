package com.tigerworkshop.sms2telegram.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tigerworkshop.sms2telegram.R
import com.tigerworkshop.sms2telegram.data.PendingMessageOutbox
import com.tigerworkshop.sms2telegram.data.SettingsRepository
import com.tigerworkshop.sms2telegram.data.SmsInboxScanner
import com.tigerworkshop.sms2telegram.data.TelegramCommandWorker
import com.tigerworkshop.sms2telegram.data.TelegramDeliveryWorker
import com.tigerworkshop.sms2telegram.ui.MainActivity

/**
 * Optional persistent foreground service ("Keep forwarder running").
 *
 * Android can still stop any app eventually, but a foreground service is
 * the strongest signal an ordinary app can give the OS not to kill it:
 * the process stays alive, SMS broadcasts arrive promptly, and
 * WorkManager jobs run on time. The service itself does no sending —
 * it re-arms the workers, runs the inbox catch-up scan, and shows the
 * persistent notification Android requires. START_STICKY asks the OS to
 * recreate the service if it is killed anyway.
 */
class ForwarderService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val settings = SettingsRepository(applicationContext)
        if (!settings.isForegroundServiceEnabled()) {
            stopSelf()
            return START_NOT_STICKY
        }

        SmsInboxScanner.scan(applicationContext)
        TelegramDeliveryWorker.enqueue(applicationContext)
        TelegramDeliveryWorker.enqueuePeriodic(applicationContext)
        if (settings.isRemoteCommandsEnabled()) {
            TelegramCommandWorker.enqueuePeriodic(applicationContext)
        }
        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.service_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply { description = getString(R.string.service_channel_description) }
            )
        }
    }

    private fun buildNotification(): Notification {
        val pending = PendingMessageOutbox(applicationContext).pendingCount()
        val text = if (pending > 0) {
            getString(R.string.service_notification_pending, pending)
        } else {
            getString(R.string.service_notification_idle)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "forwarder_service"
        private const val NOTIFICATION_ID = 42

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context.applicationContext,
                Intent(context.applicationContext, ForwarderService::class.java)
            )
        }

        fun stop(context: Context) {
            context.applicationContext.stopService(
                Intent(context.applicationContext, ForwarderService::class.java)
            )
        }
    }
}
