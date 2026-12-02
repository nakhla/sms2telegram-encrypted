package com.tigerworkshop.sms2telegramreader.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class TelegramUpdate(
    val updateId: Long,
    val chatId: Long,
    val text: String,
    val dateSeconds: Long
)

class TelegramClient(
    private val client: OkHttpClient = defaultClient
) {
    /**
     * Fetches recent updates WITHOUT an offset. Telegram keeps unconfirmed
     * updates for ~24h, so this reader and the forwarder's command poller can
     * both read them (deduping locally) instead of consuming them for each other.
     *
     * Important Telegram limitation (see project README): getUpdates only
     * returns messages sent TO the bot. A bot cannot list messages it sent
     * itself, so forwarded SMS that the bot delivered to your chat do not
     * appear here — import those with Share / Paste in this app. Updates that
     * DO appear here include encrypted confirmations and anything posted to
     * the bot chat, which this app decrypts and lists.
     */
    suspend fun fetchUpdates(token: String): Result<List<TelegramUpdate>> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://api.telegram.org/bot${token}/getUpdates?limit=100")
            .get()
            .build()
        return@withContext try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use Result.failure(IOException("Telegram API error ${response.code}"))
                }
                val json = JSONObject(response.body?.string().orEmpty())
                if (!json.optBoolean("ok")) {
                    return@use Result.failure(IOException("Telegram API returned ok=false"))
                }
                val results = json.optJSONArray("result") ?: return@use Result.success(emptyList())
                val updates = mutableListOf<TelegramUpdate>()
                for (i in 0 until results.length()) {
                    val update = results.optJSONObject(i) ?: continue
                    val message = update.optJSONObject("message")
                        ?: update.optJSONObject("channel_post") ?: continue
                    val chat = message.optJSONObject("chat") ?: continue
                    updates.add(
                        TelegramUpdate(
                            updateId = update.optLong("update_id"),
                            chatId = chat.optLong("id"),
                            text = message.optString("text"),
                            dateSeconds = message.optLong("date")
                        )
                    )
                }
                Result.success(updates)
            }
        } catch (ioe: IOException) {
            Result.failure(ioe)
        }
    }

    /** Sends a message as the bot into the configured chat (used for /sendsms commands). */
    suspend fun sendMessage(token: String, chatId: String, message: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val body = FormBody.Builder()
                .add("chat_id", chatId)
                .add("text", message.take(3900))
                .build()
            val request = Request.Builder()
                .url("https://api.telegram.org/bot${token}/sendMessage")
                .post(body)
                .build()
            return@withContext try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        Result.success(Unit)
                    } else {
                        Result.failure(IOException("Telegram API error ${response.code}"))
                    }
                }
            } catch (ioe: IOException) {
                Result.failure(ioe)
            }
        }

    companion object {
        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .callTimeout(30, TimeUnit.SECONDS)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}
