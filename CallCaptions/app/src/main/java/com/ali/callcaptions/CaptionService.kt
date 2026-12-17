package com.ali.callcaptions

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions

class CaptionService : Service() {

    companion object {
        @Volatile var running = false
        private const val CHANNEL = "captions"
        private const val ACTION_STOP = "com.ali.callcaptions.STOP"
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var overlay: View? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var statusView: TextView
    private lateinit var zhView: TextView
    private lateinit var enView: TextView

    private var recognizer: SpeechRecognizer? = null
    private var stopped = false
    private var utterance = 0
    private var lastPartialTranslate = 0L
    private var lastLevelUpdate = 0L
    private var peakLevel = 0f
    private var liveEn = ""
    private val history = ArrayDeque<String>()

    private val translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.CHINESE)
            .setTargetLanguage(TranslateLanguage.ENGLISH)
            .build()
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground()
        running = true
        if (overlay == null) showOverlay()
        if (recognizer == null) startRecognizer()
        return START_NOT_STICKY
    }

    // ---------- Foreground notification ----------

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Captions", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, CaptionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Call Captions is listening")
            .setContentText("Chinese → English")
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Stop", stopIntent
                ).build()
            )
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, n)
        }
    }

    // ---------- Floating caption box ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun showOverlay() {
        wm = getSystemService(WindowManager::class.java)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.argb(200, 0, 0, 0))
                cornerRadius = dp(14).toFloat()
            }
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        statusView = TextView(this).apply {
            text = "Starting…"
            textSize = 12f
            setTextColor(Color.parseColor("#8BC34A"))
        }
        val close = TextView(this).apply {
            text = "  ✕  "
            textSize = 18f
            setTextColor(Color.WHITE)
            setOnClickListener { stopSelf() }
        }
        header.addView(statusView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(close)

        zhView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#BBBBBB"))
            maxLines = 2
        }
        enView = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 4
            text = "Captions will appear here."
        }

        box.addView(header)
        box.addView(zhView)
        box.addView(enView)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
            y = dp(120)
            horizontalMargin = 0.02f
        }

        // Drag the box up/down by its header
        var startY = 0
        var touchY = 0f
        header.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { startY = params.y; touchY = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    params.y = (startY + (e.rawY - touchY)).toInt().coerceAtLeast(0)
                    wm.updateViewLayout(box, params)
                    true
                }
                else -> false
            }
        }

        wm.addView(box, params)
        overlay = box
    }

    private fun setStatus(s: String) {
        if (::statusView.isInitialized) statusView.text = s
    }

    private fun renderEnglish() {
        val lines = history.toMutableList()
        if (liveEn.isNotBlank()) lines += liveEn
        enView.text = lines.takeLast(3).joinToString("\n")
    }

    // ---------- Speech recognition loop ----------

    private fun startRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("No speech recognizer. Install/update the Google app.")
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(listener)
        }
        listen()
    }

    private fun listen() {
        if (stopped) return
        utterance++
        liveEn = ""
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
        try {
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            setStatus("Start error: ${e.message}")
            restartSoon(1000)
        }
    }

    private fun restartSoon(ms: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ listen() }, ms)
    }

    private fun translate(zh: String, id: Int, final: Boolean) {
        translator.translate(zh)
            .addOnSuccessListener { en ->
                if (stopped) return@addOnSuccessListener
                if (final) {
                    history.addLast(en)
                    while (history.size > 3) history.removeFirst()
                    if (id == utterance) liveEn = ""
                } else if (id == utterance) {
                    liveEn = en
                }
                renderEnglish()
            }
            .addOnFailureListener { setStatus("Translate error: ${it.message}") }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(p: Bundle?) { peakLevel = 0f; setStatus("Listening… mic 0") }
        override fun onBeginningOfSpeech() {}
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(t: Int, p: Bundle?) {}

        override fun onRmsChanged(rms: Float) {
            // rms is roughly -2..10. Show it so we can see whether call audio reaches the mic.
            if (rms > peakLevel) peakLevel = rms
            val now = SystemClock.uptimeMillis()
            if (now - lastLevelUpdate > 300) {
                lastLevelUpdate = now
                val level = ((peakLevel + 2) * 10).toInt().coerceIn(0, 120)
                setStatus("Listening… mic $level")
                peakLevel = 0f
            }
        }

        override fun onPartialResults(b: Bundle?) {
            val zh = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (zh.isNullOrBlank()) return
            zhView.text = zh
            val now = SystemClock.uptimeMillis()
            if (now - lastPartialTranslate > 500) {
                lastPartialTranslate = now
                translate(zh, utterance, final = false)
            }
        }

        override fun onResults(b: Bundle?) {
            val zh = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!zh.isNullOrBlank()) {
                zhView.text = zh
                translate(zh, utterance, final = true)
            }
            restartSoon(100)
        }

        override fun onError(code: Int) {
            when (code) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restartSoon(100)
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    recognizer?.cancel(); restartSoon(500)
                }
                SpeechRecognizer.ERROR_CLIENT -> {
                    handler.postDelayed({ startRecognizer() }, 500)
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    setStatus("Mic permission denied for speech service.")
                else -> {
                    setStatus("Error ${errorName(code)} – retrying")
                    restartSoon(1500)
                }
            }
        }
    }

    private fun errorName(code: Int) = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "AUDIO (mic blocked?)"
        SpeechRecognizer.ERROR_NETWORK -> "NETWORK"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_SERVER -> "SERVER"
        10 -> "TOO_MANY_REQUESTS"
        11 -> "SERVER_DISCONNECTED"
        12 -> "LANGUAGE_NOT_SUPPORTED"
        13 -> "LANGUAGE_UNAVAILABLE"
        else -> code.toString()
    }

    override fun onDestroy() {
        stopped = true
        running = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        translator.close()
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
        super.onDestroy()
    }
}
