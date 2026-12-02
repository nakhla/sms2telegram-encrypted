package com.tigerworkshop.sms2telegramreader.data

import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Turns decrypted plaintext messages into SMS-style conversations,
 * grouped by sender — the way Google Messages shows an SMS inbox.
 *
 * The forwarder's plaintext format is:
 *   From: +15551234567
 *   SIM: #0 - Carrier      (optional)
 *   Time: 2026-11-25 19:30:00+0200
 *
 *   <the SMS body>
 */
data class ParsedSms(
    val sender: String,
    val body: String,
    val timeMillis: Long,
    val original: MessageStore.StoredMessage
)

data class Conversation(
    val sender: String,
    /** Oldest first, like a chat thread. */
    val messages: List<ParsedSms>
) {
    val lastMessage: ParsedSms get() = messages.last()
    val lastTimeMillis: Long get() = lastMessage.timeMillis
    val count: Int get() = messages.size
    val unreadCount: Int get() = messages.count { !it.original.read }
    /** One-line preview of the latest message, whitespace collapsed. */
    val preview: String get() = lastMessage.body.replace(Regex("\\s+"), " ").trim()
}

object SmsConversationParser {
    const val UNKNOWN_SENDER = "Unknown sender"

    private val timeFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ssZ", Locale.US)
    private val sentConfirmationRegex = Regex("""^✅ SMS sent to (\S+):\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)

    fun parse(message: MessageStore.StoredMessage): ParsedSms {
        val text = message.plaintext.trim()

        // Forwarder confirmations for /sendsms: "✅ SMS sent to +123: body"
        sentConfirmationRegex.find(text)?.let { match ->
            return ParsedSms(
                sender = match.groupValues[1],
                body = "✅ Sent: ${match.groupValues[2].trim()}",
                timeMillis = message.receivedAtMillis,
                original = message
            )
        }

        var sender = UNKNOWN_SENDER
        var parsedTime: Long? = null
        val bodyLines = mutableListOf<String>()
        var inHeader = true

        for (line in text.lines()) {
            when {
                inHeader && line.startsWith("From: ") ->
                    sender = line.removePrefix("From: ").trim().ifBlank { UNKNOWN_SENDER }
                inHeader && line.startsWith("SIM: ") -> Unit // header metadata, not body
                inHeader && line.startsWith("Time: ") -> {
                    parsedTime = try {
                        timeFormatter.parse(line.removePrefix("Time: ").trim())?.time
                    } catch (_: Exception) {
                        null
                    }
                }
                inHeader && line.isBlank() -> inHeader = false // blank line ends the header
                else -> {
                    inHeader = false
                    bodyLines.add(line)
                }
            }
        }

        val body = bodyLines.joinToString("\n").trim()
            .ifBlank { text } // no recognisable header: show everything
        return ParsedSms(
            sender = sender,
            body = body,
            timeMillis = parsedTime ?: message.receivedAtMillis,
            original = message
        )
    }

    /** Groups messages into conversations, newest conversation first. */
    fun group(messages: List<MessageStore.StoredMessage>): List<Conversation> =
        messages.map { parse(it) }
            .groupBy { it.sender }
            .map { (sender, parsed) ->
                Conversation(sender, parsed.sortedBy { it.timeMillis })
            }
            .sortedByDescending { it.lastTimeMillis }

    /** Stable colour index for a sender's avatar, from a Material palette. */
    fun avatarColorIndex(sender: String, paletteSize: Int): Int =
        (sender.hashCode() % paletteSize + paletteSize) % paletteSize

    fun avatarInitial(sender: String): String =
        sender.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?"

    /** True when the sender looks like a phone number we can reply to via /sendsms. */
    fun isPhoneNumber(sender: String): Boolean =
        sender.matches(Regex("""^\+?[0-9]{3,15}$"""))
}
