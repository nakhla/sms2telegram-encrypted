package com.tigerworkshop.sms2telegramreader.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.tigerworkshop.sms2telegramreader.R
import com.tigerworkshop.sms2telegramreader.data.MessageStore
import com.tigerworkshop.sms2telegramreader.data.ParsedSms
import com.tigerworkshop.sms2telegramreader.data.ReaderSettings
import com.tigerworkshop.sms2telegramreader.data.SmsCommander
import com.tigerworkshop.sms2telegramreader.data.SmsConversationParser
import com.tigerworkshop.sms2telegramreader.data.TelegramClient
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** One conversation thread: bubbles for a single sender, Google Messages style. */
class ThreadActivity : AppCompatActivity() {

    private lateinit var sender: String
    private lateinit var store: MessageStore
    private val telegram = TelegramClient()
    private val bubbleTimeFormatter = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
    private val bubbleTimeYearFormatter = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_thread)
        sender = intent.getStringExtra(EXTRA_SENDER).orEmpty()
        store = MessageStore(this)

        val toolbar = findViewById<MaterialToolbar>(R.id.thread_toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = sender

        markConversationRead()
        renderThread()

        val canReply = SmsConversationParser.isPhoneNumber(sender)
        findViewById<View>(R.id.layout_compose).visibility = if (canReply) View.VISIBLE else View.GONE
        findViewById<View>(R.id.text_cannot_reply).visibility = if (canReply) View.GONE else View.VISIBLE

        findViewById<MaterialButton>(R.id.button_send_reply).setOnClickListener {
            val input = findViewById<EditText>(R.id.input_reply)
            val text = input.text?.toString()?.trim().orEmpty()
            if (text.isBlank()) return@setOnClickListener
            sendReply(text) { input.setText("") }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::store.isInitialized) {
            markConversationRead()
            renderThread()
        }
    }

    /** Opening a thread marks its messages read, like Google Messages. */
    private fun markConversationRead() {
        val conversation = SmsConversationParser.group(store.list())
            .firstOrNull { it.sender == sender } ?: return
        store.markRead(conversation.messages.map { it.original.id }.toSet())
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun sendReply(text: String, onSent: () -> Unit) {
        val button = findViewById<MaterialButton>(R.id.button_send_reply)
        lifecycleScope.launch {
            button.isEnabled = false
            try {
                val result = SmsCommander.send(ReaderSettings(this@ThreadActivity), telegram, sender, text)
                if (result.isSuccess) {
                    Toast.makeText(
                        this@ThreadActivity,
                        "Command sent. The forwarder phone polls every ~15 min (or tap 'Check for commands now' there).",
                        Toast.LENGTH_LONG
                    ).show()
                    onSent()
                } else {
                    Toast.makeText(
                        this@ThreadActivity,
                        "Failed: ${result.exceptionOrNull()?.localizedMessage ?: "settings missing"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                button.isEnabled = true
            }
        }
    }

    private fun renderThread() {
        val container = findViewById<LinearLayout>(R.id.container_thread_messages)
        container.removeAllViews()
        val conversation = SmsConversationParser.group(store.list())
            .firstOrNull { it.sender == sender } ?: return
        val maxBubbleWidth = (resources.displayMetrics.widthPixels * 0.85).toInt()
        for (message in conversation.messages) {
            container.addView(bubble(message, maxBubbleWidth))
        }
        val scroll = findViewById<NestedScrollView>(R.id.thread_scroll)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun bubble(message: ParsedSms, maxBubbleWidth: Int): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val bubbleLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bubble_incoming)
            setPadding(dp(14), dp(10), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val body = TextView(this).apply {
            text = message.body
            textSize = 15f
            maxWidth = maxBubbleWidth - dp(28) // bubble width cap, minus its own padding
        }
        val time = TextView(this).apply {
            text = formatBubbleTime(message.timeMillis)
            textSize = 11f
            gravity = Gravity.END
            setTextColor(0xFF5F6368.toInt())
            setPadding(0, dp(4), 0, 0)
        }
        bubbleLayout.addView(body)
        bubbleLayout.addView(time)
        row.addView(bubbleLayout)
        return row
    }

    private fun formatBubbleTime(millis: Long): String {
        val then = Calendar.getInstance().apply { timeInMillis = millis }
        val now = Calendar.getInstance()
        val formatter = if (then.get(Calendar.YEAR) == now.get(Calendar.YEAR)) {
            bubbleTimeFormatter
        } else {
            bubbleTimeYearFormatter
        }
        return formatter.format(Date(millis))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_SENDER = "extra_sender"
        fun start(context: Context, sender: String) {
            context.startActivity(
                Intent(context, ThreadActivity::class.java).putExtra(EXTRA_SENDER, sender)
            )
        }
    }
}
