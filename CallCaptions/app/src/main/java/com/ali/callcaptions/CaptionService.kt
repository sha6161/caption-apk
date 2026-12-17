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
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions

class CaptionService : Service(), SpeechListener.Callback {

    companion object {
        @Volatile var running = false
        private const val CHANNEL = "captions"
        private const val ACTION_STOP = "com.ali.callcaptions.STOP"
    }

    /** One caption line. Chinese lines carry a translation; English lines are shown as heard. */
    private class Line(var src: String, var en: String, var english: Boolean)

    private lateinit var wm: WindowManager
    private var overlay: View? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var statusView: TextView
    private lateinit var dot: View
    private lateinit var lines: LinearLayout
    private lateinit var box: LinearLayout
    private lateinit var styleBtn: TextView
    private var transparent = false
    private var shownAny = false

    private val sources = listOf(
        MediaRecorder.AudioSource.VOICE_RECOGNITION to "Voice",
        MediaRecorder.AudioSource.MIC to "Mic",
        MediaRecorder.AudioSource.UNPROCESSED to "Raw",
        MediaRecorder.AudioSource.CAMCORDER to "Camcorder",
        MediaRecorder.AudioSource.VOICE_COMMUNICATION to "Call",
    )
    private var sourceIndex = 0
    private var listener: SpeechListener? = null
    private var stopped = false

    private val history = ArrayDeque<Line>()
    private var live: Line? = null
    private var liveId = 0
    private var translating = false
    private var pending = false

    private val translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.CHINESE)
            .setTargetLanguage(TranslateLanguage.ENGLISH)
            .build()
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        goForeground()
        running = true
        if (overlay == null) showOverlay()
        if (listener == null) {
            setStatus("Loading speech engine…")
            AsrEngine.load(this) { err ->
                if (stopped) return@load
                if (err != null) setStatus("Engine error: $err") else startListening()
            }
        }
        return START_NOT_STICKY
    }

    private fun startListening() {
        listener?.stopAndWait()
        listener = SpeechListener(this, sources[sourceIndex].first, true, "", this).also { it.start() }
    }

    private fun switchSource() {
        if (!AsrEngine.ready) return
        sourceIndex = (sourceIndex + 1) % sources.size
        setStatus("Switching to ${sources[sourceIndex].second} mic…")
        startListening()
    }

    // ---------- Listener callbacks (main thread) ----------

    override fun onLevel(level: Int, muted: Boolean) {
        if (stopped) return
        val name = sources[sourceIndex].second
        if (muted) {
            setStatus("Mic muted by phone ($name) · tap to switch")
            dot.background = circle(Ui.RED)
        } else {
            setStatus("Listening · $name mic · tap to switch")
            dot.background = circle(if (level > 25) Ui.GREEN else Color.parseColor("#4B5563"))
        }
    }

    override fun onPartial(r: AsrEngine.Result) {
        if (stopped) return
        val l = live ?: Line("", "", false).also { live = it }
        l.src = r.text
        l.english = r.isEnglish
        if (l.english) { l.en = r.text; render() } else { render(); translateLive() }
    }

    override fun onFinal(r: AsrEngine.Result) {
        if (stopped) return
        val prev = live
        live = null
        liveId++
        if (r.text.isBlank()) { render(); return }
        val line = Line(r.text, if (r.isEnglish) r.text else (prev?.en ?: ""), r.isEnglish)
        history.addLast(line)
        while (history.size > 2) history.removeFirst()
        render()
        if (!line.english) {
            translator.translate(line.src).addOnSuccessListener { en ->
                if (!stopped) { line.en = en; render() }
            }
        }
    }

    override fun onError(msg: String) { setStatus("$msg · tap to switch") }

    private fun translateLive() {
        val l = live ?: return
        if (translating) { pending = true; return }
        translating = true
        val id = liveId
        translator.translate(l.src)
            .addOnSuccessListener { en -> if (!stopped && id == liveId) { live?.en = en; render() } }
            .addOnFailureListener { setStatus("Translate error: ${it.message}") }
            .addOnCompleteListener {
                translating = false
                if (pending && !stopped) { pending = false; translateLive() }
            }
    }

    // ---------- Foreground notification ----------

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Captions", NotificationManager.IMPORTANCE_LOW))
        val stopIntent = PendingIntent.getService(
            this, 0, Intent(this, CaptionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Call Captions is listening")
            .setContentText("Chinese → English · English shown as heard")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop", stopIntent
            ).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, n)
    }

    // ---------- Floating caption box ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun circle(c: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }

    private fun showOverlay() {
        wm = getSystemService(WindowManager::class.java)

        transparent = getSharedPreferences("cc", android.content.Context.MODE_PRIVATE).getBoolean("transparent", false)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dot = View(this).apply { background = circle(Color.parseColor("#4B5563")) }
        header.addView(dot, LinearLayout.LayoutParams(dp(9), dp(9)))
        statusView = TextView(this).apply {
            text = "Starting…"
            textSize = 12f
            setTextColor(Color.parseColor("#9AA3C7"))
            setPadding(dp(8), 0, 0, 0)
            setOnClickListener { switchSource() }
        }
        header.addView(statusView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        styleBtn = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                transparent = !transparent
                getSharedPreferences("cc", android.content.Context.MODE_PRIVATE).edit().putBoolean("transparent", transparent).apply()
                applyStyle()
            }
        }
        header.addView(styleBtn)
        header.addView(TextView(this).apply {
            text = "✕"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(2), dp(4), dp(2))
            setOnClickListener { stopSelf() }
        })

        lines = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        lines.addView(TextView(this).apply {
            text = "Captions will appear here."
            textSize = 16f
            setTextColor(Color.parseColor("#9AA3C7"))
        })

        box.addView(header)
        box.addView(lines)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
            y = dp(120)
            horizontalMargin = 0.03f
        }

        var startY = 0
        var touchY = 0f
        header.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { startY = params.y; touchY = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    params.y = (startY + (e.rawY - touchY)).toInt().coerceAtLeast(0)
                    wm.updateViewLayout(box, params); true
                }
                else -> false
            }
        }

        applyStyle()
        wm.addView(box, params)
        overlay = box
    }

    /** Solid dark card, or see-through with shadowed text. */
    private fun applyStyle() {
        box.background = if (transparent) null else GradientDrawable().apply {
            setColor(Color.argb(215, 12, 16, 32))
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), Color.argb(90, 124, 92, 255))
        }
        styleBtn.text = if (transparent) "◑ Clear" else "◼ Solid"
        styleBtn.background = GradientDrawable().apply {
            setColor(Color.argb(if (transparent) 110 else 45, 0, 0, 0))
            cornerRadius = dp(12).toFloat()
        }
        shadow(statusView)
        render()
    }

    private fun shadow(t: TextView) {
        if (transparent) t.setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
        else t.setShadowLayer(0f, 0f, 0f, 0)
    }

    private fun setStatus(s: String) {
        if (::statusView.isInitialized) statusView.text = s
    }

    private fun render() {
        if (!::lines.isInitialized) return
        val all = history.toMutableList()
        live?.let { all += it }
        if (all.isEmpty() && !shownAny) return
        shownAny = true
        lines.removeAllViews()
        all.forEachIndexed { i, l ->
            val isLive = l === live
            val faded = !isLive && i < all.size - 1
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(4), 0, dp(4))
                alpha = if (faded) 0.55f else 1f
            }
            if (l.english) {
                row.addView(tag("EN", Color.parseColor("#06B6D4")))
                row.addView(big(l.src))
            } else {
                row.addView(tag("中文 → EN", Color.parseColor("#FB923C")))
                row.addView(TextView(this).apply {
                    text = l.src
                    textSize = 13f
                    setTextColor(Color.parseColor(if (transparent) "#E5E7F5" else "#B7BDD9"))
                    maxLines = 2
                    shadow(this)
                })
                if (l.en.isNotEmpty()) row.addView(big(l.en))
            }
            lines.addView(row)
        }
    }

    private fun tag(s: String, c: Int) = TextView(this).apply {
        text = s
        textSize = 10f
        setTextColor(c)
        typeface = Typeface.DEFAULT_BOLD
        shadow(this)
    }

    private fun big(s: String) = TextView(this).apply {
        text = s
        textSize = 18f
        setTextColor(Color.WHITE)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        maxLines = 3
        shadow(this)
    }

    override fun onDestroy() {
        stopped = true
        running = false
        listener?.stopAndWait()
        listener = null
        translator.close()
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
        super.onDestroy()
    }
}
