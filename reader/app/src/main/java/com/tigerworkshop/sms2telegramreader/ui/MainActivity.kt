package com.tigerworkshop.sms2telegramreader.ui

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.tigerworkshop.sms2telegramreader.R
import com.tigerworkshop.sms2telegramreader.crypto.SmsCrypto
import com.tigerworkshop.sms2telegramreader.data.Conversation
import com.tigerworkshop.sms2telegramreader.data.MessageStore
import com.tigerworkshop.sms2telegramreader.data.SmsCommander
import com.tigerworkshop.sms2telegramreader.data.SmsConversationParser
import com.tigerworkshop.sms2telegramreader.data.ReaderSettings
import com.tigerworkshop.sms2telegramreader.data.TdlibClient
import com.tigerworkshop.sms2telegramreader.data.TdlibSettings
import com.tigerworkshop.sms2telegramreader.data.TelegramClient
import org.drinkless.tdlib.TdApi
import com.tigerworkshop.sms2telegramreader.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * SMS2Telegram Reader
 *
 * Inbox sources:
 *  1. Refresh — polls the bot's getUpdates (no offset) and decrypts every
 *     SMSENC1 envelope posted to the bot chat, incl. encrypted confirmations
 *     the forwarder sends after a /sendsms command.
 *  2. Paste — paste any encrypted message copied from the Telegram app.
 *  3. Share — in Telegram, Share a bot message to this app (ACTION_SEND).
 *
 * Why 2 & 3 exist: the Telegram Bot API cannot list a bot's own outgoing
 * messages, so a forwarded SMS the bot delivered to your chat cannot be
 * fetched back through the API. Paste/Share bridge that gap with one tap.
 *
 * Sending SMS: builds "/sendsms_enc <envelope>" whose decrypted payload is
 *   SENDSMS\n<phone>\n<text>
 * and posts it as the bot into the configured chat. The forwarder phone
 * polls for it, decrypts it, and sends the real SMS. If no passphrase is
 * configured it falls back to the plaintext "/sendsms <phone> <text>" form.
 *
 * v2 addition — TDLib login: the Bot API cannot list messages the bot
 * sent itself, so Refresh (above) can never list forwarded SMS. The
 * TDLib section logs in as your Telegram account and reads the bot
 * chat's history with GetChatHistory (see TdlibClient). It needs your
 * api_id / api_hash from my.telegram.org and the login code Telegram
 * sends your phone. The session stays on this device; Log out ends it.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var settings: ReaderSettings
    private lateinit var store: MessageStore
    private val telegram = TelegramClient()
    private lateinit var tdlibSettings: TdlibSettings
    private lateinit var tdlibClient: TdlibClient
    private var tdlibAuthState: TdlibClient.AuthState = TdlibClient.AuthState.STARTING
    private var tdlibBotChatId: Long? = null
    private var showingSettings: Boolean = false
    private val timeFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private companion object {
        val AVATAR_COLORS = intArrayOf(
            0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFFB8C00.toInt(), 0xFF8E24AA.toInt(),
            0xFF00ACC1.toInt(), 0xFFE53935.toInt(), 0xFF3949AB.toInt(), 0xFF00897B.toInt(),
            0xFF7CB342.toInt(), 0xFFD81B60.toInt()
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)

        settings = ReaderSettings(this)
        store = MessageStore(this)
        tdlibSettings = TdlibSettings(this)
        tdlibClient = TdlibClient(this)

        binding.inputToken.setText(settings.loadToken().orEmpty())
        // Chat ID / passphrase are only pre-filled if present
        settings.loadChatId()?.let { binding.inputChatId.setText(it) }
        settings.loadPassphrase()?.let { binding.inputPassphrase.setText(it) }
        if (tdlibSettings.loadApiId() != 0) {
            binding.inputTdlibApiId.setText(tdlibSettings.loadApiId().toString())
        }
        tdlibSettings.loadApiHash()?.let { binding.inputTdlibApiHash.setText(it) }
        tdlibSettings.loadPhone()?.let { binding.inputTdlibPhone.setText(it) }

        bindListeners()
        bindTdlibListeners()
        bindConversationUi()
        renderConversations()
        handleShareIntent(intent)
        if (settings.isConfigured()) refresh()
        // Resume a saved Telegram session, if the user has logged in before.
        if (tdlibSettings.isConfigured()) connectTdlib()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    override fun onDestroy() {
        tdlibClient.destroy()
        super.onDestroy()
    }

    // ---- Conversations (Google Messages style) ---------------------------

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_settings_toggle -> {
                showSettings(!showingSettings)
                true
            }
            R.id.action_refresh -> {
                refresh()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun bindConversationUi() {
        binding.inputSearch.doAfterTextChanged { renderConversations() }
        binding.fabSendSms.setOnClickListener { showComposeDialog() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (showingSettings) showSettings(false) else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun showSettings(show: Boolean) {
        showingSettings = show
        binding.containerSettings.visibility = if (show) View.VISIBLE else View.GONE
        binding.containerConversations.visibility = if (show) View.GONE else View.VISIBLE
        binding.fabSendSms.visibility = if (show) View.GONE else View.VISIBLE
        supportActionBar?.title = if (show) {
            getString(R.string.menu_settings)
        } else {
            getString(R.string.app_name)
        }
        if (!show) renderConversations()
    }

    private fun showComposeDialog() {
        val phoneInput = EditText(this).apply {
            hint = getString(R.string.hint_phone)
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            maxLines = 1
        }
        val textInput = EditText(this).apply {
            hint = getString(R.string.hint_sms_text)
            maxLines = 4
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(phoneInput)
            addView(textInput)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.compose_title)
            .setView(container)
            .setPositiveButton(R.string.button_send_sms_short) { _, _ ->
                val phone = phoneInput.text?.toString()?.trim().orEmpty()
                val text = textInput.text?.toString()?.trim().orEmpty()
                sendSmsCommand(phone, text)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderConversations() {
        if (!::store.isInitialized) return
        val query = if (::binding.isInitialized) {
            binding.inputSearch.text?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        var conversations = SmsConversationParser.group(store.list())
        if (query.isNotBlank()) {
            conversations = conversations.filter { conversation ->
                conversation.sender.contains(query, ignoreCase = true) ||
                    conversation.messages.any { it.body.contains(query, ignoreCase = true) }
            }
        }
        val container = binding.containerConversationList
        container.removeAllViews()
        if (conversations.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(
                    if (query.isBlank()) R.string.conversations_empty else R.string.conversations_no_match
                )
                setPadding(dp(20), dp(24), dp(20), dp(24))
                textSize = 14f
            }
            container.addView(empty)
            return
        }
        for (conversation in conversations) {
            container.addView(conversationRow(conversation))
        }
    }

    private fun conversationRow(conversation: Conversation): View {
        val unread = conversation.unreadCount > 0
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            val out = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
            setBackgroundResource(out.resourceId)
            setOnClickListener { ThreadActivity.start(this@MainActivity, conversation.sender) }
        }

        val avatar = TextView(this).apply {
            text = SmsConversationParser.avatarInitial(conversation.sender)
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val color = AVATAR_COLORS[
                SmsConversationParser.avatarColorIndex(conversation.sender, AVATAR_COLORS.size)
            ]
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        }
        row.addView(avatar)

        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(14) }
        }
        val senderView = TextView(this).apply {
            text = conversation.sender
            textSize = 16f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            if (unread) typeface = Typeface.DEFAULT_BOLD
        }
        val previewView = TextView(this).apply {
            text = conversation.preview
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            if (unread) {
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xFF202124.toInt())
            } else {
                setTextColor(0xFF5F6368.toInt())
            }
        }
        middle.addView(senderView)
        middle.addView(previewView)
        row.addView(middle)

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        val timeView = TextView(this).apply {
            text = formatListTime(conversation.lastTimeMillis)
            textSize = 12f
            maxLines = 1
            gravity = Gravity.END
            if (unread) {
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xFF1E88E5.toInt())
            } else {
                setTextColor(0xFF5F6368.toInt())
            }
        }
        right.addView(timeView)
        if (unread) {
            val badge = TextView(this).apply {
                text = conversation.unreadCount.toString()
                textSize = 11f
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.badge_bg)
                setPadding(dp(7), dp(1), dp(7), dp(1))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            }
            right.addView(badge)
        }
        row.addView(right)

        if (!unread) {
            // The row must span the full list width: with the default
            // wrap-content width a row could measure wider than the screen
            // and push the time off the right edge.
            row.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            return row
        }

        // Unread conversations can be swiped left to mark them as read.
        // The row slides over a coloured background with the action label;
        // releasing past the threshold marks the conversation read.
        val wrapper = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(0xFF1E88E5.toInt())
        }
        val behind = TextView(this).apply {
            text = getString(R.string.mark_as_read)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFFFFF.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = dp(20)
            }
        }
        wrapper.addView(behind)
        row.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        // The row needs an opaque background while sliding, otherwise the
        // "Mark as read" label shows through it.
        row.setBackgroundColor(0xFFFFFFFF.toInt())
        wrapper.addView(row)
        attachSwipeLeft(row) { markConversationRead(conversation) }
        return wrapper
    }

    /** Left-swipe gesture on a conversation row: drag follows the finger,
     *  releasing past ~96dp completes the action, otherwise it snaps back. */
    private fun attachSwipeLeft(row: View, onSwipe: () -> Unit) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var swiping = false
        row.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    swiping = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!swiping && dx < -touchSlop && abs(dx) > abs(dy)) {
                        swiping = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (swiping) {
                        view.translationX = dx.coerceIn(-view.width.toFloat(), 0f)
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (swiping) {
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        if (view.translationX <= -dp(96)) {
                            view.animate().translationX(-view.width.toFloat())
                                .setDuration(150)
                                .withEndAction { onSwipe() }
                                .start()
                        } else {
                            view.animate().translationX(0f).setDuration(150).start()
                        }
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
    }

    private fun markConversationRead(conversation: Conversation) {
        store.markRead(conversation.messages.map { it.original.id }.toSet())
        renderConversations()
        Toast.makeText(this, getString(R.string.marked_as_read), Toast.LENGTH_SHORT).show()
    }

    // ---- Loading progress ---------------------------------------------------

    private fun showLoading(done: Int, total: Int) {
        binding.layoutLoading.visibility = View.VISIBLE
        binding.progressLoading.max = total.coerceAtLeast(1)
        binding.progressLoading.progress = done
        binding.textLoading.text = getString(R.string.loading_decrypting, done, total)
    }

    private fun hideLoading() {
        binding.layoutLoading.visibility = View.GONE
    }

    /**
     * Decrypts (id, envelope, receivedAtMillis) candidates off the main
     * thread — PBKDF2 decryption on the UI thread is what used to freeze
     * the app while loading — reporting progress after each message.
     * @return the decrypted messages and how many failed to decrypt.
     */
    private suspend fun decryptBatch(
        passphrase: String,
        candidates: List<Triple<String, String, Long>>
    ): Pair<List<MessageStore.StoredMessage>, Int> {
        if (candidates.isEmpty()) return emptyList<MessageStore.StoredMessage>() to 0
        showLoading(0, candidates.size)
        val decrypted = mutableListOf<MessageStore.StoredMessage>()
        var failed = 0
        withContext(Dispatchers.Default) {
            candidates.forEachIndexed { index, (id, envelope, receivedAt) ->
                try {
                    decrypted += MessageStore.StoredMessage(
                        id = id,
                        plaintext = SmsCrypto.decrypt(passphrase, envelope),
                        receivedAtMillis = receivedAt,
                        read = false
                    )
                } catch (_: Exception) {
                    failed++
                }
                val done = index + 1
                withContext(Dispatchers.Main) { showLoading(done, candidates.size) }
            }
        }
        return decrypted to failed
    }

    /** Google Messages style: time today, "Yesterday", weekday this week, else date. */
    private fun formatListTime(millis: Long): String {
        val then = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        val now = java.util.Calendar.getInstance()
        val sameDay = then.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
            then.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
        val yesterday = java.util.Calendar.getInstance().apply {
            add(java.util.Calendar.DAY_OF_YEAR, -1)
        }
        val isYesterday = then.get(java.util.Calendar.YEAR) == yesterday.get(java.util.Calendar.YEAR) &&
            then.get(java.util.Calendar.DAY_OF_YEAR) == yesterday.get(java.util.Calendar.DAY_OF_YEAR)
        return when {
            sameDay -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
            isYesterday -> "Yesterday"
            now.timeInMillis - millis < 7L * 24 * 3600 * 1000 ->
                SimpleDateFormat("EEE", Locale.getDefault()).format(Date(millis))
            then.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) ->
                SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(millis))
            else -> SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(millis))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ---- TDLib login + bot-chat history -----------------------------------

    private fun bindTdlibListeners() {
        binding.buttonTdlibConnect.setOnClickListener {
            val apiId = binding.inputTdlibApiId.text?.toString()?.trim()?.toIntOrNull()
            val apiHash = binding.inputTdlibApiHash.text?.toString()?.trim().orEmpty()
            val phone = binding.inputTdlibPhone.text?.toString()?.trim().orEmpty()
            if (apiId == null || apiHash.isBlank()) {
                Toast.makeText(this, "Enter your api_id and api_hash from my.telegram.org first.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            tdlibSettings.save(apiId, apiHash, phone)
            connectTdlib()
        }

        binding.buttonTdlibSendCode.setOnClickListener {
            val code = binding.inputTdlibCode.text?.toString()?.trim().orEmpty()
            if (code.isBlank()) return@setOnClickListener
            lifecycleScope.launch {
                val result = tdlibClient.submitCode(code)
                if (result.isFailure) {
                    Toast.makeText(this@MainActivity, "Code rejected: ${TdlibClient.errorMessage(result.exceptionOrNull()!!)}", Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.buttonTdlibSendPassword.setOnClickListener {
            val password = binding.inputTdlibPassword.text?.toString().orEmpty()
            if (password.isBlank()) return@setOnClickListener
            lifecycleScope.launch {
                val result = tdlibClient.submitPassword(password)
                if (result.isFailure) {
                    Toast.makeText(this@MainActivity, "Password rejected: ${TdlibClient.errorMessage(result.exceptionOrNull()!!)}", Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.buttonTdlibFetch.setOnClickListener { fetchBotHistory() }

        binding.buttonTdlibLogout.setOnClickListener {
            lifecycleScope.launch {
                tdlibClient.logout()
                tdlibSettings.clear()
                binding.inputTdlibApiId.setText("")
                binding.inputTdlibApiHash.setText("")
                binding.inputTdlibPhone.setText("")
                onTdlibAuthState(TdlibClient.AuthState.LOGGED_OUT, "Logged out of Telegram.")
            }
        }
    }

    private fun connectTdlib() {
        val apiId = tdlibSettings.loadApiId()
        val apiHash = tdlibSettings.loadApiHash() ?: return
        // The phone number is submitted only once TDLib asks for it
        // (WAIT_PHONE state); until then the field is just stored.
        tdlibClient.connect(apiId, apiHash,
            onAuthState = { state, message ->
                runOnUiThread { onTdlibAuthState(state, message) }
            },
            onNewMessage = { message ->
                lifecycleScope.launch { importTdlibMessage(message) }
            }
        )
    }

    private fun onTdlibAuthState(state: TdlibClient.AuthState, message: String) {
        tdlibAuthState = state
        binding.textTdlibStatus.text = message
        // Phone is sent automatically once TDLib asks for it.
        if (state == TdlibClient.AuthState.WAIT_PHONE) {
            val phone = tdlibSettings.loadPhone()
                ?: binding.inputTdlibPhone.text?.toString()?.trim().orEmpty()
            if (phone.isNotBlank()) {
                lifecycleScope.launch {
                    val result = tdlibClient.submitPhone(phone)
                    if (result.isFailure) {
                        Toast.makeText(this@MainActivity, "Phone rejected: ${TdlibClient.errorMessage(result.exceptionOrNull()!!)}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        binding.layoutTdlibCode.visibility =
            if (state == TdlibClient.AuthState.WAIT_CODE) View.VISIBLE else View.GONE
        binding.buttonTdlibSendCode.visibility =
            if (state == TdlibClient.AuthState.WAIT_CODE) View.VISIBLE else View.GONE
        binding.layoutTdlibPassword.visibility =
            if (state == TdlibClient.AuthState.WAIT_PASSWORD) View.VISIBLE else View.GONE
        binding.buttonTdlibSendPassword.visibility =
            if (state == TdlibClient.AuthState.WAIT_PASSWORD) View.VISIBLE else View.GONE
        val ready = state == TdlibClient.AuthState.READY
        binding.buttonTdlibFetch.visibility = if (ready) View.VISIBLE else View.GONE
        binding.buttonTdlibLogout.visibility =
            if (ready || state == TdlibClient.AuthState.WAIT_CODE || state == TdlibClient.AuthState.WAIT_PASSWORD) View.VISIBLE else View.GONE
        if (ready) fetchBotHistory()
    }

    /** The bot chat, in TDLib, is the chat with the bot user — its id is
     *  the numeric part of the bot token. */
    private fun resolveBotChatId(): Long? {
        tdlibBotChatId?.let { return it }
        val token = settings.loadToken() ?: binding.inputToken.text?.toString()?.trim()
        val id = token?.let { tdlibClient.botChatId(it) }
        tdlibBotChatId = id
        return id
    }

    private fun fetchBotHistory() {
        val botChatId = resolveBotChatId()
        val passphrase = currentPassphrase()
        if (botChatId == null || passphrase == null) {
            Toast.makeText(this, "Save your Bot Token and passphrase first — the bot chat is derived from the token.", Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            binding.buttonTdlibFetch.isEnabled = false
            try {
                val result = tdlibClient.fetchBotHistory(botChatId)
                if (result.isFailure) {
                    Toast.makeText(this@MainActivity, "History fetch failed: ${TdlibClient.errorMessage(result.exceptionOrNull()!!)}", Toast.LENGTH_LONG).show()
                    return@launch
                }
                val candidates = result.getOrNull().orEmpty().mapNotNull { message ->
                    val text = TdlibClient.messageText(message) ?: return@mapNotNull null
                    val envelope = SmsCrypto.extractEnvelope(text) ?: return@mapNotNull null
                    Triple(
                        "tdlib-${message.id}",
                        envelope,
                        if (message.date > 0) message.date.toLong() * 1000 else System.currentTimeMillis()
                    )
                }
                val (decrypted, _) = decryptBatch(passphrase, candidates)
                val added = store.addAll(decrypted)
                renderConversations()
                binding.textInboxStatus.text = when {
                    added > 0 -> "$added message(s) from the bot chat decrypted via Telegram login"
                    else -> "Bot chat history read — no new encrypted messages"
                }
            } finally {
                hideLoading()
                binding.buttonTdlibFetch.isEnabled = true
            }
        }
    }

    /** Decrypts one live TDLib message from the bot chat into the inbox
     *  (decryption runs off the main thread). */
    private suspend fun importTdlibMessage(message: TdApi.Message) {
        val botChatId = resolveBotChatId() ?: return
        if (message.chatId != botChatId) return
        // Quiet lookup: live updates must not toast on every message when
        // the passphrase simply isn't entered yet.
        val passphrase = binding.inputPassphrase.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: settings.loadPassphrase() ?: return
        val text = TdlibClient.messageText(message) ?: return
        val envelope = SmsCrypto.extractEnvelope(text) ?: return
        val plaintext = try {
            withContext(Dispatchers.Default) { SmsCrypto.decrypt(passphrase, envelope) }
        } catch (_: Exception) {
            return
        }
        val added = store.add(
            MessageStore.StoredMessage(
                id = "tdlib-${message.id}",
                plaintext = plaintext,
                receivedAtMillis = if (message.date > 0) message.date.toLong() * 1000 else System.currentTimeMillis(),
                read = false
            )
        )
        if (added) renderConversations()
    }

    private fun bindListeners() {
        binding.buttonSave.setOnClickListener {
            settings.save(
                token = binding.inputToken.text?.toString().orEmpty(),
                chatId = binding.inputChatId.text?.toString().orEmpty(),
                passphrase = binding.inputPassphrase.text?.toString().orEmpty()
            )
            Toast.makeText(this, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show()
        }

        binding.buttonRefresh.setOnClickListener { refresh() }

        binding.buttonClearInbox.setOnClickListener {
            store.clear()
            renderConversations()
        }

        binding.buttonDecryptPaste.setOnClickListener {
            val pasted = binding.inputPaste.text?.toString().orEmpty()
            if (pasted.isBlank()) return@setOnClickListener
            importEncryptedText(pasted, sourceId = "paste-" + sha256(pasted).take(16))
            binding.inputPaste.setText("")
        }

        binding.buttonSendSms.setOnClickListener {
            sendSmsCommand(
                phone = binding.inputPhone.text?.toString()?.trim().orEmpty(),
                text = binding.inputSmsText.text?.toString()?.trim().orEmpty(),
                onSent = { binding.inputSmsText.setText("") }
            )
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (shared.isNotBlank()) {
                importEncryptedText(shared, sourceId = "share-" + sha256(shared).take(16))
            }
        }
    }

    /** Decrypts an SMSENC1 text and adds it to the inbox. Returns success. */
    private fun importEncryptedText(text: String, sourceId: String): Boolean {
        val passphrase = currentPassphrase() ?: return false
        val envelope = SmsCrypto.extractEnvelope(text) ?: run {
            Toast.makeText(this, "No SMSENC1 envelope found in that text", Toast.LENGTH_LONG).show()
            return false
        }
        return try {
            val plaintext = SmsCrypto.decrypt(passphrase, envelope)
            val added = store.add(
                MessageStore.StoredMessage(
                    id = sourceId,
                    plaintext = plaintext,
                    receivedAtMillis = System.currentTimeMillis(),
                    read = false
                )
            )
            renderConversations()
            if (added) Toast.makeText(this, "Message decrypted and added", Toast.LENGTH_SHORT).show()
            true
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Decryption failed: wrong passphrase or corrupted message",
                Toast.LENGTH_LONG
            ).show()
            false
        }
    }

    private fun refresh() {
        val token = settings.loadToken()
        val passphrase = currentPassphrase()
        if (token == null || passphrase == null) {
            Toast.makeText(this, getString(R.string.settings_missing), Toast.LENGTH_LONG).show()
            return
        }
        val myChatId = settings.loadChatId()

        lifecycleScope.launch {
            binding.buttonRefresh.isEnabled = false
            try {
                val result = telegram.fetchUpdates(token)
                if (result.isFailure) {
                    Toast.makeText(
                        this@MainActivity,
                        "Fetch failed: ${result.exceptionOrNull()?.localizedMessage}",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
                val candidates = result.getOrNull().orEmpty().mapNotNull { update ->
                    if (myChatId != null && update.chatId.toString() != myChatId) {
                        return@mapNotNull null
                    }
                    val envelope = SmsCrypto.extractEnvelope(update.text) ?: return@mapNotNull null
                    Triple(
                        "update-${update.updateId}",
                        envelope,
                        if (update.dateSeconds > 0) update.dateSeconds * 1000 else System.currentTimeMillis()
                    )
                }
                val (decrypted, undecryptable) = decryptBatch(passphrase, candidates)
                val added = store.addAll(decrypted)
                renderConversations()
                binding.textInboxStatus.text = when {
                    added > 0 -> "$added new message(s) decrypted"
                    undecryptable > 0 -> "Found encrypted message(s) that this passphrase could not decrypt"
                    else -> "No new encrypted messages in the bot chat"
                }
            } finally {
                hideLoading()
                binding.buttonRefresh.isEnabled = true
            }
        }
    }

    private fun sendSmsCommand(phone: String, text: String, onSent: () -> Unit = {}) {
        val token = settings.loadToken()
        val chatId = settings.loadChatId()
        if (token == null || chatId == null) {
            Toast.makeText(this, getString(R.string.settings_missing), Toast.LENGTH_LONG).show()
            return
        }
        if (!phone.matches(Regex("""^\+?[0-9]{3,15}$"""))) {
            Toast.makeText(this, "Enter a valid phone number", Toast.LENGTH_LONG).show()
            return
        }
        if (text.isBlank()) {
            Toast.makeText(this, "Enter the message text", Toast.LENGTH_LONG).show()
            return
        }

        lifecycleScope.launch {
            val result = SmsCommander.send(settings, telegram, phone, text)
            if (result.isSuccess) {
                Toast.makeText(
                    this@MainActivity,
                    "Command sent. The forwarder phone polls every ~15 min (or tap 'Check for commands now' there).",
                    Toast.LENGTH_LONG
                ).show()
                onSent()
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "Failed: ${result.exceptionOrNull()?.localizedMessage}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun currentPassphrase(): String? {
        val typed = binding.inputPassphrase.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
        return typed ?: settings.loadPassphrase() ?: run {
            Toast.makeText(this, getString(R.string.settings_missing), Toast.LENGTH_LONG).show()
            null
        }
    }


    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
