package com.tigerworkshop.sms2telegram.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class PendingMessageOutbox(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun enqueue(sender: String, message: String, queuedAtMillis: Long = System.currentTimeMillis()): PendingMessage {
        val pendingMessage = PendingMessage(
            id = UUID.randomUUID().toString(),
            sender = sender,
            message = message,
            queuedAtMillis = queuedAtMillis
        )

        synchronized(lock) {
            val queue = loadQueueLocked()
            queue.put(pendingMessage.toJson())
            saveQueueLocked(queue)
        }

        return pendingMessage
    }

    fun peekOldest(): PendingMessage? = synchronized(lock) {
        val queue = loadQueueLocked()
        for (index in 0 until queue.length()) {
            val item = queue.optJSONObject(index) ?: continue
            return@synchronized item.toPendingMessage()
        }
        null
    }

    fun remove(messageId: String): Boolean = synchronized(lock) {
        val queue = loadQueueLocked()
        val updatedQueue = JSONArray()
        var removed = false

        for (index in 0 until queue.length()) {
            val item = queue.optJSONObject(index) ?: continue
            if (!removed && item.optString(KEY_ID) == messageId) {
                removed = true
                continue
            }
            updatedQueue.put(item)
        }

        if (removed) {
            saveQueueLocked(updatedQueue)
        }
        removed
    }

    /** Records one more permanent-failure attempt against a queued message. */
    fun incrementAttempts(messageId: String) {
        synchronized(lock) {
            val queue = loadQueueLocked()
            val updated = JSONArray()
            for (index in 0 until queue.length()) {
                val item = queue.optJSONObject(index) ?: continue
                if (item.optString(KEY_ID) == messageId) {
                    item.put(KEY_ATTEMPTS, item.optInt(KEY_ATTEMPTS, 0) + 1)
                }
                updated.put(item)
            }
            saveQueueLocked(updated)
        }
    }

    /**
     * Remembers a delivered message so the inbox catch-up scan does not
     * queue it again. Only a fingerprint (sender, raw body, time) is kept.
     */
    fun recordDelivered(message: PendingMessage) {
        synchronized(lock) {
            val raw = prefs.getString(KEY_DELIVERED, null).orEmpty()
            val log = try {
                if (raw.isBlank()) JSONArray() else JSONArray(raw)
            } catch (_: Exception) {
                JSONArray()
            }
            log.put(
                JSONObject()
                    .put(KEY_SENDER, message.sender)
                    .put(KEY_MESSAGE, extractRawBody(message.message))
                    .put(KEY_QUEUED_AT, message.queuedAtMillis)
            )
            val trimmed = JSONArray()
            val start = maxOf(0, log.length() - MAX_DELIVERED_LOG)
            for (i in start until log.length()) {
                log.optJSONObject(i)?.let { trimmed.put(it) }
            }
            prefs.edit(commit = true) { putString(KEY_DELIVERED, trimmed.toString()) }
        }
    }

    /**
     * True when an SMS (sender + raw body + approximate time) is already in
     * the pending queue or was already delivered. Used by the inbox catch-up
     * scan so it only queues messages the broadcast receiver never saw
     * (e.g. SMS that arrived while the app was force-stopped).
     */
    fun isKnownMessage(sender: String, rawBody: String, smsTimeMillis: Long): Boolean =
        synchronized(lock) {
            fun matches(storedSender: String, storedRawBody: String, storedTime: Long): Boolean =
                storedSender == sender && storedRawBody == rawBody &&
                    kotlin.math.abs(storedTime - smsTimeMillis) <= MATCH_WINDOW_MS

            val queue = loadQueueLocked()
            for (index in 0 until queue.length()) {
                val item = queue.optJSONObject(index) ?: continue
                if (matches(
                        item.optString(KEY_SENDER),
                        extractRawBody(item.optString(KEY_MESSAGE)),
                        item.optLong(KEY_QUEUED_AT)
                    )
                ) return@synchronized true
            }
            val raw = prefs.getString(KEY_DELIVERED, null).orEmpty()
            val log = try {
                if (raw.isBlank()) JSONArray() else JSONArray(raw)
            } catch (_: Exception) {
                JSONArray()
            }
            for (index in 0 until log.length()) {
                val item = log.optJSONObject(index) ?: continue
                if (matches(
                        item.optString(KEY_SENDER),
                        item.optString(KEY_MESSAGE),
                        item.optLong(KEY_QUEUED_AT)
                    )
                ) return@synchronized true
            }
            false
        }

    fun pendingCount(): Int = synchronized(lock) {
        loadQueueLocked().length()
    }

    fun listAll(): List<PendingMessage> = synchronized(lock) {
        val queue = loadQueueLocked()
        buildList {
            for (index in 0 until queue.length()) {
                val item = queue.optJSONObject(index) ?: continue
                add(item.toPendingMessage())
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            saveQueueLocked(JSONArray())
        }
    }

    private fun loadQueueLocked(): JSONArray {
        val raw = prefs.getString(KEY_PENDING_MESSAGES, null).orEmpty()
        if (raw.isBlank()) {
            return JSONArray()
        }

        return try {
            JSONArray(raw)
        } catch (_: Exception) {
            JSONArray()
        }
    }

    private fun saveQueueLocked(queue: JSONArray) {
        prefs.edit(commit = true) {
            putString(KEY_PENDING_MESSAGES, queue.toString())
        }
    }

    private fun PendingMessage.toJson(): JSONObject {
        return JSONObject()
            .put(KEY_ID, id)
            .put(KEY_SENDER, sender)
            .put(KEY_MESSAGE, message)
            .put(KEY_QUEUED_AT, queuedAtMillis)
            .put(KEY_ATTEMPTS, attempts)
    }

    private fun JSONObject.toPendingMessage(): PendingMessage {
        return PendingMessage(
            id = optString(KEY_ID),
            sender = optString(KEY_SENDER, "Unknown"),
            message = optString(KEY_MESSAGE),
            queuedAtMillis = optLong(KEY_QUEUED_AT),
            attempts = optInt(KEY_ATTEMPTS, 0)
        )
    }

    companion object {
        private const val PREFS_NAME = "sms_forwarder_outbox"
        private const val KEY_PENDING_MESSAGES = "pending_messages"
        private const val KEY_ID = "id"
        private const val KEY_SENDER = "sender"
        private const val KEY_MESSAGE = "message"
        private const val KEY_QUEUED_AT = "queued_at"
        private const val KEY_ATTEMPTS = "attempts"
        private const val KEY_DELIVERED = "delivered_log"
        private const val MAX_DELIVERED_LOG = 300
        /** How close an inbox SMS must be in time to count as the same message. */
        private const val MATCH_WINDOW_MS = 15 * 60 * 1000L

        private val lock = Any()

        /** The SMS body inside a formatted forwarder message (after the blank line). */
        fun extractRawBody(formattedMessage: String): String =
            formattedMessage.substringAfter("\n\n", formattedMessage).trim()
    }
}

data class PendingMessage(
    val id: String,
    val sender: String,
    val message: String,
    val queuedAtMillis: Long,
    /** Permanent (non-retryable) delivery failures so far. */
    val attempts: Int = 0
)
