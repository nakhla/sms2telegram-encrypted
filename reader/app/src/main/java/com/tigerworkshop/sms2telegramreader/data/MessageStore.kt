package com.tigerworkshop.sms2telegramreader.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Local store of decrypted messages shown in the reader's inbox. */
class MessageStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class StoredMessage(
        /** Stable dedupe key: Telegram update_id, or a hash of the envelope for imported text. */
        val id: String,
        val plaintext: String,
        val receivedAtMillis: Long,
        /** Messages stored before read-tracking existed have no flag and count as read. */
        val read: Boolean = true
    )

    fun list(): List<StoredMessage> {
        val raw = prefs.getString(KEY_MESSAGES, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        val array = try { JSONArray(raw) } catch (_: Exception) { return emptyList() }
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                add(
                    StoredMessage(
                        id = item.optString("id"),
                        plaintext = item.optString("plaintext"),
                        receivedAtMillis = item.optLong("received_at"),
                        read = item.optBoolean("read", true)
                    )
                )
            }
        }.sortedByDescending { it.receivedAtMillis }
    }

    /** @return true if the message was new. */
    fun add(message: StoredMessage): Boolean {
        val current = list()
        if (current.any { it.id == message.id }) return false
        write(current + message)
        return true
    }

    /**
     * Adds many messages with a single store write. Adding one by one
     * re-reads and re-writes the whole inbox per message, which made
     * bulk decrypts (bot history fetch) crawl.
     * @return how many of the messages were new.
     */
    fun addAll(messages: List<StoredMessage>): Int {
        if (messages.isEmpty()) return 0
        val current = list()
        val known = current.mapTo(HashSet()) { it.id }
        val fresh = messages.filter { known.add(it.id) }
        if (fresh.isEmpty()) return 0
        write(current + fresh)
        return fresh.size
    }

    /** Flags the given messages as read (single store write). */
    fun markRead(ids: Set<String>) {
        if (ids.isEmpty()) return
        val current = list()
        if (current.none { it.id in ids && !it.read }) return
        write(current.map { if (it.id in ids) it.copy(read = true) else it })
    }

    fun clear() {
        prefs.edit { remove(KEY_MESSAGES) }
    }

    private fun write(messages: List<StoredMessage>) {
        val array = JSONArray()
        for (item in messages) {
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("plaintext", item.plaintext)
                    .put("received_at", item.receivedAtMillis)
                    .put("read", item.read)
            )
        }
        prefs.edit { putString(KEY_MESSAGES, array.toString()) }
    }

    companion object {
        private const val PREFS_NAME = "sms_reader_messages"
        private const val KEY_MESSAGES = "messages"
    }
}
