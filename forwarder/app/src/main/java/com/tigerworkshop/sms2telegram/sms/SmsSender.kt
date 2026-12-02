package com.tigerworkshop.sms2telegram.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.app.ActivityCompat

/** Sends an outgoing SMS from this device (used by remote /sendsms commands). */
object SmsSender {
    fun hasPermission(context: Context): Boolean =
        ActivityCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) ==
            PackageManager.PERMISSION_GRANTED

    fun isValidPhoneNumber(number: String): Boolean =
        number.matches(Regex("""^\+?[0-9]{3,15}$"""))

    /** @return null on success, or an error message. */
    fun send(context: Context, phoneNumber: String, text: String): String? {
        if (!hasPermission(context)) return "SEND_SMS permission not granted on the forwarder phone"
        if (!isValidPhoneNumber(phoneNumber)) return "Invalid phone number: $phoneNumber"
        if (text.isBlank()) return "Message text is empty"
        return try {
            val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION") SmsManager.getDefault()
            } ?: return "SmsManager unavailable"
            val parts = smsManager.divideMessage(text)
            if (parts.size <= 1) {
                smsManager.sendTextMessage(phoneNumber, null, text, null, null)
            } else {
                smsManager.sendMultipartTextMessage(phoneNumber, null, parts, null, null)
            }
            null
        } catch (e: Exception) {
            e.localizedMessage ?: "Failed to send SMS"
        }
    }
}
