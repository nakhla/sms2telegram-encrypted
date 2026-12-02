package com.tigerworkshop.sms2telegramreader.data

import android.content.Context
import io.github.tdlibandroid.ktx.TdClient
import io.github.tdlibandroid.ktx.TdException
import io.github.tdlibandroid.ktx.authStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/**
 * TDLib client for Reader v2.
 *
 * Why TDLib exists in this app: the Telegram Bot API cannot return a bot's
 * own outgoing messages, so the v1 Reader's Refresh could never list the
 * forwarded SMS the bot delivered to your chat. TDLib logs in as *you*
 * (phone number + the login code Telegram sends you, plus your 2FA
 * password if you have one — exactly like signing into Telegram on a new
 * device), and then [fetchBotHistory] reads the bot chat's full history
 * with GetChatHistory, and live arrivals come in as UpdateNewMessage.
 *
 * The Telegram session is stored by TDLib in the app's private files
 * directory, so you log in once; [logout] ends the session. This client
 * only ever reads the chat with your bot (see [botChatId]); it never
 * opens any other chat.
 *
 * Under the hood this uses the prebuilt TDLib 1.8.64 AAR from Maven
 * Central (io.github.tdlib-android:core/ktx 0.1.1) — Telegram's own
 * TDLib, packaged for Android, so no NDK build is needed. The native
 * binary comes from that third-party packaging, not from Telegram
 * directly; see README.md for the trade-off.
 */
class TdlibClient(context: Context) {

    /** Human-readable login state shown in the UI. */
    enum class AuthState {
        STARTING, WAIT_PHONE, WAIT_CODE, WAIT_PASSWORD, READY, LOGGED_OUT, CLOSED, ERROR
    }

    private val filesDir = context.filesDir.absolutePath + "/tdlib"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var client: TdClient? = null

    /** The private chat with the bot, in TDLib terms, is the bot's user id:
     *  the numeric part before ':' in the bot token. */
    fun botChatId(botToken: String): Long? =
        botToken.substringBefore(":").toLongOrNull()

    /**
     * Starts TDLib and drives the login flow. [onAuthState] is called on
     * every authorization-state change; [onNewMessage] on every new
     * incoming message (the caller filters by chat).
     */
    fun connect(
        apiId: Int,
        apiHash: String,
        onAuthState: (AuthState, String) -> Unit,
        onNewMessage: (TdApi.Message) -> Unit
    ) {
        close()
        try {
            System.loadLibrary("tdjni")
        } catch (_: UnsatisfiedLinkError) {
            // Client.create() also loads it; ignore a duplicate-load failure.
        }
        val td = TdClient(filesDir = filesDir, verbosityLevel = 1, apiId = apiId, apiHash = apiHash)
        client = td
        td.init()
        onAuthState(AuthState.STARTING, "Starting Telegram login…")
        scope.launch {
            launch {
                td.authStateFlow().collect { state ->
                    when (state) {
                        is TdApi.AuthorizationStateWaitTdlibParameters ->
                            onAuthState(AuthState.STARTING, "Starting Telegram login…")
                        is TdApi.AuthorizationStateWaitPhoneNumber ->
                            onAuthState(AuthState.WAIT_PHONE, "Enter your Telegram phone number (with country code).")
                        is TdApi.AuthorizationStateWaitCode ->
                            onAuthState(AuthState.WAIT_CODE, "Enter the login code Telegram just sent you.")
                        is TdApi.AuthorizationStateWaitPassword ->
                            onAuthState(AuthState.WAIT_PASSWORD, "Enter your Telegram 2FA password.")
                        is TdApi.AuthorizationStateReady ->
                            onAuthState(AuthState.READY, "Logged in to Telegram.")
                        is TdApi.AuthorizationStateLoggingOut ->
                            onAuthState(AuthState.LOGGED_OUT, "Logging out…")
                        is TdApi.AuthorizationStateClosed ->
                            onAuthState(AuthState.CLOSED, "Telegram session closed.")
                        else -> onAuthState(AuthState.STARTING, "Telegram: ${state.javaClass.simpleName}")
                    }
                }
            }
            launch {
                td.updates.filterIsInstance<TdApi.UpdateNewMessage>().collect { update ->
                    onNewMessage(update.message)
                }
            }
        }
    }

    suspend fun submitPhone(phone: String): Result<Unit> = runCatching {
        val td = client ?: error("Not connected — tap Connect first.")
        td.send(TdApi.SetAuthenticationPhoneNumber(phone, TdApi.PhoneNumberAuthenticationSettings()))
    }.map { }

    suspend fun submitCode(code: String): Result<Unit> = runCatching {
        val td = client ?: error("Not connected — tap Connect first.")
        td.send(TdApi.CheckAuthenticationCode(code))
    }.map { }

    suspend fun submitPassword(password: String): Result<Unit> = runCatching {
        val td = client ?: error("Not connected — tap Connect first.")
        td.send(TdApi.CheckAuthenticationPassword(password))
    }.map { }

    /** Verifies the bot chat exists and returns its title (e.g. the bot name). */
    suspend fun botChatTitle(botChatId: Long): Result<String> = runCatching {
        val td = client ?: error("Not connected — tap Connect first.")
        val chat = td.send(TdApi.GetChat(botChatId))
        chat.title
    }

    /**
     * Reads the bot chat's history, newest first. [onlyLocal=false] lets
     * TDLib fetch from Telegram's servers, not just its local cache, so
     * messages sent before this app was installed are included too.
     */
    suspend fun fetchBotHistory(botChatId: Long, limit: Int = 100): Result<List<TdApi.Message>> =
        runCatching {
            val td = client ?: error("Not connected — tap Connect first.")
            val history = td.send(TdApi.GetChatHistory(botChatId, 0, 0, limit, false))
            history.messages?.toList().orEmpty()
        }

    suspend fun logout(): Result<Unit> = runCatching {
        client?.send(TdApi.LogOut())
        Unit
    }.also { close() }

    fun close() {
        try { client?.close() } catch (_: Exception) { }
        client = null
    }

    fun destroy() {
        close()
        scope.cancel()
    }

    companion object {
        /** Plain text of a message, or null for non-text messages. */
        fun messageText(message: TdApi.Message): String? =
            (message.content as? TdApi.MessageText)?.text?.text

        fun errorMessage(e: Throwable): String = when (e) {
            is TdException -> "Telegram error ${e.code}: ${e.message}"
            else -> e.localizedMessage ?: e.toString()
        }
    }
}
