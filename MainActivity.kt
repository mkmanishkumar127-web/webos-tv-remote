package com.manish.bttvremote

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.manish.bttvremote.databinding.ActivityMainBinding
import kotlin.math.abs

class MainActivity : AppCompatActivity(), WebOsRemoteClient.Listener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var tvClient: WebOsRemoteClient
    private val repeatHandler = Handler(Looper.getMainLooper())

    private var touchpadMode = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var totalMove = 0f
    private var lastSentMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        tvClient = WebOsRemoteClient(this, this)
        val savedIp = tvClient.getSavedIp()
        if (savedIp.isNotEmpty()) {
            binding.etTvIp.setText(savedIp)
        }

        setupControls()
    }

    override fun onDestroy() {
        super.onDestroy()
        repeatHandler.removeCallbacksAndMessages(null)
        tvClient.disconnect()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        binding.btnConnect.setOnClickListener {
            vibrate(it)
            if (tvClient.connected()) {
                tvClient.disconnect()
            } else {
                val ip = binding.etTvIp.text.toString().trim()
                if (ip.isEmpty()) {
                    Toast.makeText(this, "TV ki Wi-Fi settings se IP address daalein", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                tvClient.connect(ip)
            }
        }

        binding.btnHelp.setOnClickListener {
            vibrate(it)
            AlertDialog.Builder(this)
                .setTitle("TV ka IP Address Kaise Nikalein")
                .setMessage(
                    "1. Phone aur webOS TV ko SAME Wi-Fi (ya phone ke Hotspot) se connect karein.\n\n" +
                    "2. TV mein jayein:\n   Settings → Network → Wi-Fi Connection → Advanced Wi-Fi Settings\n\n" +
                    "3. Wahan jo IP Address likha ho (jaise 192.168.1.5 ya 192.168.43.xxx), woh upar box mein daal kar Connect dabayein.\n\n" +
                    "4. Pehli baar TV screen par 'ALLOW / YES' pop-up aayega — usko Accept karein!"
                )
                .setPositiveButton("OK", null)
                .show()
        }

        binding.btnModeToggle.setOnClickListener {
            vibrate(it)
            touchpadMode = !touchpadMode
            if (touchpadMode) {
                binding.btnModeToggle.text = "Switch to D-Pad Remote"
                binding.dpadContainer.visibility = View.GONE
                binding.touchpadContainer.visibility = View.VISIBLE
            } else {
                binding.btnModeToggle.text = "Switch to Magic Mouse Touchpad"
                binding.dpadContainer.visibility = View.VISIBLE
                binding.touchpadContainer.visibility = View.GONE
            }
        }

        // Top row: Power / Mute / Home
        binding.btnPower.setOnClickListener {
            vibrate(it)
            tvClient.sendUri("ssap://system/turnOff", null, "POWER OFF")
        }
        binding.btnMute.setOnClickListener {
            vibrate(it)
            tvClient.toggleMute()
        }
        binding.btnSearch.setOnClickListener {
            vibrate(it)
            showTypeDialog()
        }

        // D-Pad (webOS native buttons with hold-to-repeat)
        bindRepeatable(binding.btnUp) { tvClient.sendButton("UP") }
        bindRepeatable(binding.btnDown) { tvClient.sendButton("DOWN") }
        bindRepeatable(binding.btnLeft) { tvClient.sendButton("LEFT") }
        bindRepeatable(binding.btnRight) { tvClient.sendButton("RIGHT") }
        binding.btnOk.setOnClickListener {
            vibrate(it)
            tvClient.sendButton("ENTER")
        }

        // Magic Mouse Touchpad
        binding.touchpadArea.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = event.x
                    lastTouchY = event.y
                    totalMove = 0f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ((event.x - lastTouchX) * 1.4f).toInt()
                    val dy = ((event.y - lastTouchY) * 1.4f).toInt()
                    totalMove += abs(event.x - lastTouchX) + abs(event.y - lastTouchY)
                    val now = System.currentTimeMillis()
                    if ((dx != 0 || dy != 0) && now - lastSentMs >= 20L) {
                        tvClient.sendMouseMove(dx, dy)
                        lastTouchX = event.x
                        lastTouchY = event.y
                        lastSentMs = now
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (totalMove < 18f) {
                        vibrate(v)
                        tvClient.sendMouseClick()
                    }
                    true
                }
                else -> false
            }
        }
        binding.btnMouseClick.setOnClickListener {
            vibrate(it)
            tvClient.sendMouseClick()
        }

        // Back / Home / Menu
        binding.btnBack.setOnClickListener {
            vibrate(it)
            tvClient.sendButton("BACK")
        }
        binding.btnHome.setOnClickListener {
            vibrate(it)
            tvClient.sendButton("HOME")
        }
        binding.btnMenu.setOnClickListener {
            vibrate(it)
            tvClient.sendButton("MENU")
        }

        // Volume & Channel rockers (hold-to-repeat)
        bindRepeatable(binding.btnVolUp) {
            tvClient.sendUri("ssap://audio/volumeUp", null, "VOL +")
        }
        bindRepeatable(binding.btnVolDown) {
            tvClient.sendUri("ssap://audio/volumeDown", null, "VOL -")
        }
        bindRepeatable(binding.btnChUp) {
            tvClient.sendUri("ssap://tv/channelUp", null, "CH +")
        }
        bindRepeatable(binding.btnChDown) {
            tvClient.sendUri("ssap://tv/channelDown", null, "CH -")
        }

        // Keyboard typing
        binding.btnKeyboard.setOnClickListener {
            vibrate(it)
            showTypeDialog()
        }

        // Media controls
        binding.btnRewind.setOnClickListener {
            vibrate(it)
            tvClient.sendUri("ssap://media.controls/rewind", null, "REWIND")
        }
        binding.btnPlayPause.setOnClickListener {
            vibrate(it)
            tvClient.togglePlayPause()
        }
        binding.btnForward.setOnClickListener {
            vibrate(it)
            tvClient.sendUri("ssap://media.controls/fastForward", null, "FORWARD")
        }
        binding.btnStop.setOnClickListener {
            vibrate(it)
            tvClient.sendUri("ssap://media.controls/stop", null, "STOP")
        }
        binding.btnYouTube.setOnClickListener {
            vibrate(it)
            tvClient.sendUri(
                "ssap://system.launcher/launch",
                org.json.JSONObject().put("id", "youtube.leanback.v4"),
                "YOUTUBE"
            )
        }
        binding.btnExit.setOnClickListener {
            vibrate(it)
            tvClient.sendButton("EXIT")
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindRepeatable(view: View, action: () -> Unit) {
        var isHeld = false
        val runnable = object : Runnable {
            override fun run() {
                if (isHeld) {
                    action()
                    repeatHandler.postDelayed(this, 180L)
                }
            }
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isHeld = true
                    v.isPressed = true
                    vibrate(v)
                    action()
                    repeatHandler.postDelayed(runnable, 420L)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isHeld = false
                    v.isPressed = false
                    repeatHandler.removeCallbacks(runnable)
                    true
                }
                else -> false
            }
        }
    }

    private fun showTypeDialog() {
        if (!tvClient.connected()) {
            Toast.makeText(this, "Pehle webOS TV se connect karein", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            hint = "TV search box mein type karne ke liye likhein..."
            setSingleLine(false)
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        input.setPadding(pad, pad, pad, pad)

        AlertDialog.Builder(this)
            .setTitle("TV Keyboard Typing")
            .setView(input)
            .setPositiveButton("Send + Enter") { _, _ ->
                val txt = input.text.toString()
                if (txt.isNotEmpty()) tvClient.sendText(txt, true)
            }
            .setNeutralButton("Send Only") { _, _ ->
                val txt = input.text.toString()
                if (txt.isNotEmpty()) tvClient.sendText(txt, false)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun vibrate(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    override fun onStatus(connected: Boolean, message: String) {
        binding.tvStatus.text = message
        binding.btnConnect.text = if (connected) "Disconnect" else "Connect"
        val dotColor = if (connected) Color.parseColor("#22C55E") else Color.parseColor("#EF4444")
        binding.statusDot.background.setTint(dotColor)
    }

    override fun onLog(message: String, isError: Boolean) {
        binding.tvDiag.text = "LOG: $message"
        binding.tvDiag.setTextColor(
            if (isError) Color.parseColor("#F87171") else Color.parseColor("#4ADE80")
        )
    }
}
