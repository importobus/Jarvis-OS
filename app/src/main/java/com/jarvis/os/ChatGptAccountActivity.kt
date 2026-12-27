package com.jarvis.os

import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.jarvis.os.ai.ChatGptRevocation
import com.jarvis.os.ai.ChatGptSecureStore
import com.jarvis.os.ai.ChatGptSignInCoordinator
import kotlinx.coroutines.runBlocking

/**
 * Isolated account settings. Does not switch JARVIS's active Gemini Live engine.
 */
class ChatGptAccountActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var connect: Button
    private lateinit var disconnect: Button
    private val coordinator by lazy { ChatGptSignInCoordinator(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(32, 64, 32, 32)
        }
        val title = TextView(this).apply {
            text = "ChatGPT · JARVIS OS"
            textSize = 24f
        }
        status = TextView(this).apply {
            textSize = 16f
            setPadding(0, 28, 0, 28)
        }
        connect = Button(this).apply {
            text = "Continue with ChatGPT"
            setOnClickListener { beginSignIn() }
        }
        disconnect = Button(this).apply {
            text = "Disconnect ChatGPT"
            setOnClickListener {
                disconnect.isEnabled = false
                status.text = "Disconnecting ChatGPT…"
                Thread {
                    val revoked = runCatching {
                        runBlocking {
                            ChatGptRevocation(ChatGptSecureStore(applicationContext)).disconnect()
                        }
                    }.getOrDefault(false)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        render()
                        if (!revoked) {
                            status.text = "Disconnected locally. To revoke remote access, open ChatGPT settings."
                        }
                    }
                }.start()
            }
        }
        root.addView(title, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(status, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(connect, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(disconnect, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        render()
    }

    private fun render() {
        val profile = coordinator.connectedProfile()
        status.text = when {
            profile == null -> "ChatGPT disconnected. Gemini Live remains active."
            profile.canUsePlan -> "ChatGPT connected · Plan usage permitted · Gemini Live remains active."
            else -> "ChatGPT connected · Plan usage not granted · Gemini Live remains active."
        }
        connect.isEnabled = true
        disconnect.isEnabled = profile != null
    }

    private fun beginSignIn() {
        connect.isEnabled = false
        status.text = "Opening secure ChatGPT sign-in in your browser…"
        Thread {
            val outcome = runCatching { runBlocking { coordinator.signIn() } }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (outcome.isSuccess) {
                    render()
                } else {
                    render()
                    status.text = "ChatGPT sign-in failed. Try again or check network and permissions."
                }
            }
        }.start()
    }
}
