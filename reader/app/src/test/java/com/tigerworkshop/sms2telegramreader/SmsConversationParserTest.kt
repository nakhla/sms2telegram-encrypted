package com.tigerworkshop.sms2telegramreader

import com.tigerworkshop.sms2telegramreader.data.MessageStore
import com.tigerworkshop.sms2telegramreader.data.SmsConversationParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsConversationParserTest {

    private fun stored(id: String, text: String, at: Long = 1_000L) =
        MessageStore.StoredMessage(id = id, plaintext = text, receivedAtMillis = at)

    @Test
    fun parsesForwarderFormat() {
        val parsed = SmsConversationParser.parse(
            stored(
                "1",
                """
                From: +15551234567
                SIM: #0 - Orange
                Time: 2026-11-25 19:30:00+0200

                Your OTP is 482913
                """.trimIndent()
            )
        )
        assertEquals("+15551234567", parsed.sender)
        assertEquals("Your OTP is 482913", parsed.body)
        assertTrue(parsed.timeMillis > 1_700_000_000_000L) // parsed from Time:, not the fallback
    }

    @Test
    fun groupsBySenderNewestFirst() {
        val conversations = SmsConversationParser.group(
            listOf(
                stored("1", "From: BANK\nTime: 2026-11-25 10:00:00+0200\n\nCode 111", at = 100),
                stored("2", "From: +123\nTime: 2026-11-25 12:00:00+0200\n\nHi", at = 200),
                stored("3", "From: BANK\nTime: 2026-11-25 11:00:00+0200\n\nCode 222", at = 300)
            )
        )
        assertEquals(2, conversations.size)
        assertEquals("+123", conversations[0].sender) // newest conversation first
        val bank = conversations[1]
        assertEquals(2, bank.count)
        assertEquals("Code 111", bank.messages[0].body) // oldest first inside the thread
        assertEquals("Code 222", bank.preview)
    }

    @Test
    fun unformattedTextGoesToUnknownSender() {
        val parsed = SmsConversationParser.parse(stored("9", "just some text"))
        assertEquals(SmsConversationParser.UNKNOWN_SENDER, parsed.sender)
        assertEquals("just some text", parsed.body)
    }

    @Test
    fun unreadCountCountsOnlyUnreadMessages() {
        val conversations = SmsConversationParser.group(
            listOf(
                stored("1", "From: BANK\n\nCode 111").copy(read = false),
                stored("2", "From: BANK\n\nCode 222"),
                stored("3", "From: +123\n\nHi").copy(read = false)
            )
        )
        val bank = conversations.first { it.sender == "BANK" }
        assertEquals(1, bank.unreadCount)
        val other = conversations.first { it.sender == "+123" }
        assertEquals(1, other.unreadCount)
    }

    @Test
    fun sentConfirmationGroupsUnderRecipient() {
        val parsed = SmsConversationParser.parse(stored("5", "✅ SMS sent to +15559998877: hello there"))
        assertEquals("+15559998877", parsed.sender)
        assertTrue(parsed.body.contains("hello there"))
    }
}
