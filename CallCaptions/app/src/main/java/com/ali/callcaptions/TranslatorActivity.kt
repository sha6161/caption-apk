package com.ali.callcaptions

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaRecorder
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ali.callcaptions.Ui.chip
import com.ali.callcaptions.Ui.dp
import com.ali.callcaptions.Ui.gradient
import com.ali.callcaptions.Ui.lp
import com.ali.callcaptions.Ui.rounded
import com.ali.callcaptions.Ui.space
import com.ali.callcaptions.Ui.styleWindow
import com.ali.callcaptions.Ui.text
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions

/**
 * Hands-free conversation translator.
 * Opens listening. Whoever talks (Chinese or English) is detected automatically,
 * translated into the other language, shown in order and spoken out loud in order.
 */
class TranslatorActivity : Activity() {

    private val zhEn = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.CHINESE)
            .setTargetLanguage(TranslateLanguage.ENGLISH).build()
    )
    private val enZh = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.CHINESE).build()
    )

    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var levelBar: View
    private lateinit var micBtn: TextView
    private lateinit var emptyHint: TextView
    private val modeChips = mutableMapOf<String, TextView>()

    private var voice: VoiceOut? = null
    private var speakAloud = true
    private var speaking = false
    private var userPaused = false
    private var visible = false
    private var mode = "" // "" auto, "zh" Chinese only, "en" English only
    private var listener: SpeechListener? = null
    private var liveBox: LinearLayout? = null

    // keeps translations and speech in the same order people spoke
    private var nextSeq = 0
    private var nextToSpeak = 0
    private val ready = mutableMapOf<Int, Pair<String, String>?>() // seq -> (text, lang) or null = skip

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleWindow()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.background()
            setPadding(dp(16), dp(28), dp(16), dp(16))
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(text("‹", 30f).apply {
            setPadding(dp(4), 0, dp(14), dp(4))
            setOnClickListener { finish() }
        })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text("Voice translator", 22f, bold = true))
            addView(text("中文 ⇄ English · hands-free · offline", 13f, Ui.MUTED))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val soundChip = chip("🔊 Speak", Ui.GREEN)
        soundChip.setOnClickListener {
            speakAloud = !speakAloud
            soundChip.text = if (speakAloud) "🔊 Speak" else "🔇 Silent"
            soundChip.setTextColor(if (speakAloud) Ui.GREEN else Ui.MUTED)
            if (!speakAloud) voice?.stopAll()
        }
        header.addView(soundChip)
        root.addView(header)
        root.addView(space(12))

        // Language mode: Auto / Chinese only / English only
        val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("" to "✨ Auto detect", "zh" to "中文 only", "en" to "English only").forEach { (m, label) ->
            val c = chip(label, Ui.MUTED).apply {
                textSize = 13f
                setPadding(dp(14), dp(7), dp(14), dp(7))
                setOnClickListener { setMode(m) }
            }
            modeChips[m] = c
            modes.addView(c)
            modes.addView(space(1), LinearLayout.LayoutParams(dp(8), 1))
        }
        modes.addView(space(1), LinearLayout.LayoutParams(0, 1, 1f))
        modes.addView(chip("🗑 Clear", Ui.MUTED).apply {
            textSize = 13f
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { clearChat() }
        })
        root.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(modes)
        })
        root.addView(space(10))

        // Conversation
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        emptyHint = text(
            "Just talk.\n\nChinese is translated to English, English to Chinese, and both are spoken out loud — in the order you speak.\n\nTip: use “English only” if your accent gets detected wrongly.",
            15f, Ui.MUTED
        ).apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(36), dp(12), dp(36)) }
        list.addView(emptyHint)
        scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // Status + level
        status = text("Loading speech engine…", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }
        root.addView(status, lp())
        root.addView(space(6))
        val track = LinearLayout(this).apply { background = rounded(Color.argb(30, 255, 255, 255), 3) }
        levelBar = View(this).apply { background = gradient(Ui.ACCENT_A, Ui.ACCENT_B, 3) }
        track.addView(levelBar, LinearLayout.LayoutParams(0, dp(6)))
        root.addView(track, LinearLayout.LayoutParams(-1, dp(6)))
        root.addView(space(14))

        // One big mic button: pause / resume
        micBtn = TextView(this).apply {
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            elevation = 8f
            setOnClickListener {
                userPaused = !userPaused
                updateListening()
            }
        }
        root.addView(micBtn, LinearLayout.LayoutParams(-1, dp(72)))

        setContentView(root)
        setMode(getSharedPreferences("cc", MODE_PRIVATE).getString("trMode", "") ?: "")

        voice = VoiceOut(this) { on ->
            speaking = on
            updateListening()
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)

        AsrEngine.load(this) { err ->
            if (err != null) status.text = "Engine error: $err" else startListening()
        }
        zhEn.downloadModelIfNeeded().continueWithTask { enZh.downloadModelIfNeeded() }
            .addOnFailureListener {
                status.text = "Translation pack missing – connect to the internet once. (${it.message})"
            }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        // The caption overlay also uses the mic – pause it while translating.
        if (CaptionService.running) {
            stopService(Intent(this, CaptionService::class.java))
            CaptionService.running = false
        }
        if (AsrEngine.ready) startListening()
    }

    override fun onStop() {
        visible = false
        listener?.stopAndWait()
        listener = null
        voice?.stopAll()
        super.onStop()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (AsrEngine.ready) startListening()
    }

    private fun setMode(m: String) {
        mode = m
        getSharedPreferences("cc", MODE_PRIVATE).edit().putString("trMode", m).apply()
        modeChips.forEach { (k, v) ->
            val on = k == m
            v.setTextColor(if (on) Color.WHITE else Ui.MUTED)
            v.background = if (on) gradient(Ui.ACCENT_A, Ui.ACCENT_B, 16)
            else rounded(Color.argb(25, 255, 255, 255), 16)
        }
        if (listener != null) { listener?.stopAndWait(); listener = null; startListening() }
    }

    private fun startListening() {
        if (!visible || listener != null || !AsrEngine.ready) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        listener = SpeechListener(
            this, MediaRecorder.AudioSource.VOICE_RECOGNITION, true, mode, callback,
            pauseSec = 0.6f, maxSpeechSec = 15f,
        ).also { it.start() }
        updateListening()
    }

    /** Mic is muted while the app is talking (so it doesn't translate itself) or when paused. */
    private fun updateListening() {
        listener?.paused = userPaused || speaking
        when {
            userPaused -> {
                micBtn.text = "▶  Tap to start listening"
                micBtn.background = gradient(Color.parseColor("#374151"), Color.parseColor("#4B5563"), 36)
                status.text = "Paused"
            }
            speaking -> {
                micBtn.text = "🔊  Speaking…  (tap to pause)"
                micBtn.background = gradient(Ui.ZH_A, Ui.ZH_B, 36)
                status.text = "Playing translation – mic waits until it's done"
            }
            else -> {
                micBtn.text = "🎙  Listening…  (tap to pause)"
                micBtn.background = gradient(Ui.ACCENT_A, Ui.ACCENT_B, 36)
                if (AsrEngine.ready) status.text = when (mode) {
                    "zh" -> "Listening for Chinese"
                    "en" -> "Listening for English"
                    else -> "Listening – speak Chinese or English"
                }
            }
        }
        if (userPaused || speaking) setLevel(0)
    }

    private fun setLevel(level: Int) {
        val w = (level / 100f * (levelBar.parent as View).width).toInt()
        levelBar.layoutParams = levelBar.layoutParams.apply { width = w }
        levelBar.requestLayout()
    }

    private fun langOf(r: AsrEngine.Result): String = when {
        mode.isNotEmpty() -> mode
        r.text.any { AsrEngine.isCjk(it) } -> "zh"
        else -> "en"
    }

    private val callback = object : SpeechListener.Callback {
        override fun onLevel(level: Int, muted: Boolean) {
            if (!userPaused && !speaking) setLevel(level)
        }

        override fun onPartial(r: AsrEngine.Result) {
            if (userPaused || speaking) return
            if (emptyHint.parent != null) list.removeView(emptyHint)
            val box = liveBox ?: bubble(langOf(r), live = true).also { liveBox = it }
            (box.getChildAt(1) as TextView).text = r.text
            scrollDown()
        }

        override fun onFinal(r: AsrEngine.Result) {
            liveBox?.let { list.removeView(it) }
            liveBox = null
            if (r.text.isBlank()) return
            if (emptyHint.parent != null) list.removeView(emptyHint)
            val lang = langOf(r)
            val box = bubble(lang, live = false)
            (box.getChildAt(1) as TextView).text = r.text
            val seq = nextSeq++
            val target = if (lang == "zh") "en" else "zh"
            (if (lang == "zh") zhEn else enZh).translate(r.text)
                .addOnSuccessListener { out ->
                    val t = box.getChildAt(2) as TextView
                    t.text = out
                    t.visibility = View.VISIBLE
                    box.setOnClickListener { voice?.speak(out, target) }
                    box.setOnLongClickListener {
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("translation", out))
                        android.widget.Toast.makeText(this@TranslatorActivity, "Translation copied", android.widget.Toast.LENGTH_SHORT).show()
                        true
                    }
                    scrollDown()
                    ready[seq] = out to target
                    flushSpeech()
                }
                .addOnFailureListener {
                    status.text = "Translate error: ${it.message}"
                    ready[seq] = null
                    flushSpeech()
                }
        }

        override fun onError(msg: String) { status.text = msg }
    }

    private fun clearChat() {
        voice?.stopAll()
        list.removeAllViews()
        liveBox = null
        list.addView(emptyHint)
    }

    /** Speak finished translations strictly in the order they were said. */
    private fun flushSpeech() {
        while (ready.containsKey(nextToSpeak)) {
            val item = ready.remove(nextToSpeak)
            nextToSpeak++
            if (item != null && speakAloud) voice?.speak(item.first, item.second)
        }
    }

    /** Chat bubble: [0] label, [1] what was said, [2] translation. */
    private fun bubble(lang: String, live: Boolean): LinearLayout {
        val zh = lang == "zh"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(14))
            background = if (zh) gradient(Color.parseColor("#3A1626"), Color.parseColor("#3A2416"), 20)
            else gradient(Color.parseColor("#132544"), Color.parseColor("#0F3340"), 20)
            alpha = if (live) 0.75f else 1f
        }
        box.addView(text(
            (if (zh) "中文 → EN" else "EN → 中文") + if (live) "  · listening…" else "",
            11f, if (zh) Ui.ZH_B else Ui.EN_B, bold = true
        ))
        box.addView(text("…", 15f, Color.parseColor("#C9CFEA")))
        box.addView(text("", 20f, Ui.TEXT, bold = true).apply {
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        })
        val params = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(10)
            if (zh) rightMargin = dp(36) else leftMargin = dp(36)
        }
        list.addView(box, params)
        scrollDown()
        return box
    }

    private fun scrollDown() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

    override fun onDestroy() {
        listener?.stopAndWait()
        voice?.shutdown()
        zhEn.close(); enZh.close()
        super.onDestroy()
    }
}
