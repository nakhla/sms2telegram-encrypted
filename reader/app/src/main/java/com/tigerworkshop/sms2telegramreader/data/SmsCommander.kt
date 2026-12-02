package com.tigerworkshop.sms2telegramreader.data

import com.tigerworkshop.sms2telegramreader.crypto.SmsCrypto

/** Builds and posts /sendsms commands (encrypted when a passphrase is set). */
object SmsCommander {

    fun buildCommand(passphrase: String?, phone: String, text: String): String =
        if (passphrase != null) {
            "/sendsms_enc " + SmsCrypto.encrypt(passphrase, "SENDSMS\n$phone\n$text")
        } else {
            "/sendsms $phone $text"
        }

    suspend fun send(
        settings: ReaderSettings,
        telegram: TelegramClient,
        phone: String,
        text: String
    ): Result<Unit> {
        val token = settings.loadToken() ?: return Result.failure(
            IllegalStateException("Bot token not configured")
        )
        val chatId = settings.loadChatId() ?: return Result.failure(
            IllegalStateException("Chat ID not configured")
        )
        return telegram.sendMessage(token, chatId, buildCommand(settings.loadPassphrase(), phone, text))
    }
}
