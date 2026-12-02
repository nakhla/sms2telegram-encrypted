package com.tigerworkshop.sms2telegram.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tigerworkshop.sms2telegram.data.SettingsRepository
import com.tigerworkshop.sms2telegram.data.SmsInboxScanner
import com.tigerworkshop.sms2telegram.data.TelegramCommandWorker
import com.tigerworkshop.sms2telegram.data.TelegramDeliveryWorker
import com.tigerworkshop.sms2telegram.service.ForwarderService

/**
 * Brings the forwarder back after a reboot (or after the app is updated):
 * runs the inbox catch-up scan, re-arms the periodic delivery safety net
 * and the /sendsms command poller, and starts the foreground service if
 * the user enabled it. Controlled by the "Start on boot" option.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        val appContext = context.applicationContext
        val settings = SettingsRepository(appContext)
        if (!settings.isBootStartEnabled()) return
        if (!settings.isForwardingEnabled() || settings.loadSettings() == null) return

        // SMS that arrived while the phone was off are in the inbox now.
        SmsInboxScanner.scan(appContext)
        TelegramDeliveryWorker.enqueue(appContext)
        TelegramDeliveryWorker.enqueuePeriodic(appContext)
        if (settings.isRemoteCommandsEnabled()) {
            TelegramCommandWorker.enqueuePeriodic(appContext)
        }
        if (settings.isForegroundServiceEnabled()) {
            ForwarderService.start(appContext)
        }
    }
}
