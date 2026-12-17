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
    private lateinit var controls: LinearLayout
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
    private val scale get() = CaptionStyle.size(this)

    private fun pill(label: String, on: Boolean = false, click: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setPadding(dp(11), dp(6), dp(11), dp(6))
        background = GradientDrawable().apply {
            setColor(if (on) Color.argb(200, 124, 92, 255) else Color.argb(120, 0, 0, 0))
            cornerRadius = dp(14).toFloat()
        }
        setOnClickListener { click() }
    }

    private fun showOverlay() {
        wm = getSystemService(WindowManager::class.java)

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
            maxLines = 1
            setTextColor(Color.parseColor("#9AA3C7"))
            setPadding(dp(8), 0, 0, 0)
            setOnClickListener { switchSource() }
        }
        header.addView(statusView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        styleBtn = TextView(this).apply {
            text = "⚙"
            textSize = 17f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(2), dp(8), dp(2))
            setOnClickListener {
                controls.visibility = if (controls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }
        header.addView(styleBtn)
        header.addView(TextView(this).apply {
            text = "✕"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(2), dp(4), dp(2))
            setOnClickListener { stopSelf() }
        })

        // Hidden control row: size, position, look
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, dp(2))
        }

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
        box.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(controls)
        })
        box.addView(lines)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { horizontalMargin = 0.03f }
        placeBox()

        // Drag the box up/down by its top bar or the caption text; the spot is remembered.
        var startY = 0
        var touchY = 0f
        var moved = false
        val drag = View.OnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    val loc = IntArray(2); box.getLocationOnScreen(loc)
                    params.gravity = Gravity.TOP
                    params.y = loc[1] - statusBar()
                    startY = params.y; touchY = e.rawY; moved = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.abs(e.rawY - touchY) > dp(6)) moved = true
                    if (moved) {
                        params.y = (startY + (e.rawY - touchY)).toInt().coerceAtLeast(0)
                        wm.updateViewLayout(box, params)
                    }
                    moved
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) CaptionStyle.setCustomY(this, params.y)
                    moved
                }
                else -> false
            }
        }
        header.setOnTouchListener(drag)
        header.isClickable = true
        lines.setOnTouchListener(drag)
        lines.isClickable = true

        CaptionStyle.onChange = { if (!stopped) applyStyle() }
        applyStyle()
        wm.addView(box, params)
        overlay = box
    }

    private fun statusBar(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    private fun placeBox() {
        when (CaptionStyle.position(this)) {
            CaptionStyle.TOP -> { params.gravity = Gravity.TOP; params.y = dp(40) }
            CaptionStyle.MIDDLE -> { params.gravity = Gravity.CENTER_VERTICAL; params.y = 0 }
            CaptionStyle.BOTTOM -> { params.gravity = Gravity.BOTTOM; params.y = dp(110) }
            else -> {
                params.gravity = Gravity.TOP
                val y = CaptionStyle.customY(this)
                params.y = if (y >= 0) y else dp(120)
            }
        }
    }

    private fun buildControls() {
        controls.removeAllViews()
        val gap = { controls.addView(View(this), LinearLayout.LayoutParams(dp(6), 1)) }
        controls.addView(pill("A−") { CaptionStyle.smaller(this) }); gap()
        controls.addView(TextView(this).apply {
            text = CaptionStyle.sizeLabel(this@CaptionService)
            textSize = 12f
            setTextColor(Color.WHITE)
            shadow(this)
        }); gap()
        controls.addView(pill("A+") { CaptionStyle.bigger(this) }); gap(); gap()
        val pos = CaptionStyle.position(this)
        controls.addView(pill("Top", pos == CaptionStyle.TOP) { CaptionStyle.setPosition(this, CaptionStyle.TOP) }); gap()
        controls.addView(pill("Middle", pos == CaptionStyle.MIDDLE) { CaptionStyle.setPosition(this, CaptionStyle.MIDDLE) }); gap()
        controls.addView(pill("Bottom", pos == CaptionStyle.BOTTOM) { CaptionStyle.setPosition(this, CaptionStyle.BOTTOM) }); gap(); gap()
        controls.addView(pill(if (transparent) "◑ Clear" else "◼ Solid", transparent) {
            CaptionStyle.setTransparent(this, !transparent)
        })
    }

    /** Solid dark card, or see-through with shadowed text. Also size and position. */
    private fun applyStyle() {
        transparent = CaptionStyle.transparent(this)
        box.background = if (transparent) null else GradientDrawable().apply {
            setColor(Color.argb(215, 12, 16, 32))
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), Color.argb(90, 124, 92, 255))
        }
        shadow(statusView)
        buildControls()
        placeBox()
        if (overlay != null) runCatching { wm.updateViewLayout(box, params) }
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
                    textSize = 13f * scale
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
        textSize = 10f * maxOf(1f, scale * 0.85f)
        setTextColor(c)
        typeface = Typeface.DEFAULT_BOLD
        shadow(this)
    }

    private fun big(s: String) = TextView(this).apply {
        text = s
        textSize = 18f * scale
        setTextColor(Color.WHITE)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        maxLines = 3
        shadow(this)
    }

    override fun onDestroy() {
        stopped = true
        running = false
        CaptionStyle.onChange = null
        listener?.stopAndWait()
        listener = null
        translator.close()
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
        super.onDestroy()
    }
}
