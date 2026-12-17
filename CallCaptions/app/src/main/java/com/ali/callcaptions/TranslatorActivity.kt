package com.ali.callcaptions

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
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
import java.util.Locale

/** Face-to-face voice translator: Chinese ⇄ English, offline. */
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
    private lateinit var zhBtn: TextView
    private lateinit var enBtn: TextView
    private lateinit var emptyHint: TextView

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speakAloud = true
    private var listener: SpeechListener? = null
    private var listeningAs: String? = null // "zh" or "en"
    private var liveBubble: TextView? = null
    private var packsReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleWindow()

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
            addView(text("中文 ⇄ English · offline", 13f, Ui.MUTED))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val soundChip = chip("🔊 Speak", Ui.GREEN)
        soundChip.setOnClickListener {
            speakAloud = !speakAloud
            soundChip.text = if (speakAloud) "🔊 Speak" else "🔇 Silent"
            soundChip.setTextColor(if (speakAloud) Ui.GREEN else Ui.MUTED)
            if (!speakAloud) tts?.stop()
        }
        header.addView(soundChip)
        root.addView(header)
        root.addView(space(14))

        // Conversation
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        emptyHint = text(
            "Tap a button below and speak.\n\n🇨🇳 Red button: speak Chinese → English\n🇬🇧 Blue button: speak English → Chinese\n\nIt stops by itself when you pause, or tap again to finish.",
            15f, Ui.MUTED
        ).apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(40), dp(12), dp(40)) }
        list.addView(emptyHint)
        scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // Status + level
        status = text("Loading speech engine…", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }
        root.addView(status, lp())
        root.addView(space(6))
        val track = LinearLayout(this).apply {
            background = rounded(Color.argb(30, 255, 255, 255), 3)
        }
        levelBar = View(this).apply { background = gradient(Ui.ACCENT_A, Ui.ACCENT_B, 3) }
        track.addView(levelBar, LinearLayout.LayoutParams(0, dp(6)))
        root.addView(track, LinearLayout.LayoutParams(-1, dp(6)))
        root.addView(space(14))

        // Buttons
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        zhBtn = micButton("🎤  中文", "Chinese → English", Ui.ZH_A, Ui.ZH_B) { toggle("zh") }
        enBtn = micButton("🎤  English", "English → 中文", Ui.EN_A, Ui.EN_B) { toggle("en") }
        row.addView(zhBtn, LinearLayout.LayoutParams(0, dp(96), 1f))
        row.addView(space(1), LinearLayout.LayoutParams(dp(12), 1))
        row.addView(enBtn, LinearLayout.LayoutParams(0, dp(96), 1f))
        root.addView(row, lp())

        setContentView(root)

        tts = TextToSpeech(this) { st -> ttsReady = st == TextToSpeech.SUCCESS }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)

        AsrEngine.load(this) { err ->
            status.text = if (err == null) "Ready. Tap a button and speak." else "Engine error: $err"
        }
        zhEn.downloadModelIfNeeded().continueWithTask { enZh.downloadModelIfNeeded() }
            .addOnSuccessListener { packsReady = true }
            .addOnFailureListener {
                status.text = "Translation pack missing – connect to the internet once. (${it.message})"
            }
    }

    private fun micButton(title: String, sub: String, a: Int, b: Int, onClick: () -> Unit) =
        TextView(this).apply {
            text = "$title\n$sub"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = gradient(a, b, 26)
            elevation = 8f
            setOnClickListener { onClick() }
        }

    private fun toggle(lang: String) {
        if (listeningAs != null) {
            // second tap: finish this sentence
            listener?.stop()
            return
        }
        if (!AsrEngine.ready) { status.text = "Speech engine still loading…"; return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2); return
        }
        // The caption overlay also uses the mic – pause it while translating.
        if (CaptionService.running) {
            stopService(Intent(this, CaptionService::class.java))
            CaptionService.running = false
        }
        tts?.stop()
        listeningAs = lang
        setButtons()
        status.text = if (lang == "zh") "Listening… 请说中文" else "Listening… speak English"
        if (emptyHint.parent != null) list.removeView(emptyHint)
        liveBubble = bubble("…", "", lang, live = true)

        listener = SpeechListener(this, MediaRecorder.AudioSource.VOICE_RECOGNITION, false, lang,
            object : SpeechListener.Callback {
                override fun onLevel(level: Int, muted: Boolean) {
                    val w = (level / 100f * (levelBar.parent as View).width).toInt()
                    levelBar.layoutParams = levelBar.layoutParams.apply { width = w }
                    levelBar.requestLayout()
                }
                override fun onPartial(r: AsrEngine.Result) {
                    liveBubble?.text = r.text
                    scrollDown()
                }
                override fun onFinal(r: AsrEngine.Result) { finishUtterance(lang, r.text) }
                override fun onError(msg: String) { status.text = msg }
                override fun onStopped() {
                    listeningAs = null
                    listener = null
                    setButtons()
                    levelBar.layoutParams = levelBar.layoutParams.apply { width = 0 }
                    levelBar.requestLayout()
                }
            })
        listener?.start()
    }

    private fun setButtons() {
        zhBtn.text = if (listeningAs == "zh") "■  Done\nTap to finish" else "🎤  中文\nChinese → English"
        enBtn.text = if (listeningAs == "en") "■  Done\nTap to finish" else "🎤  English\nEnglish → 中文"
        zhBtn.alpha = if (listeningAs == "en") 0.35f else 1f
        enBtn.alpha = if (listeningAs == "zh") 0.35f else 1f
    }

    private fun finishUtterance(lang: String, said: String) {
        val live = liveBubble
        liveBubble = null
        live?.let { (it.parent as? View)?.let { p -> list.removeView(p) } }
        if (said.isBlank()) {
            status.text = "Didn't catch that – try again, a bit closer to the mic."
            return
        }
        status.text = "Translating…"
        val src = bubble(said, "", lang, live = false)
        val tr = if (lang == "zh") zhEn else enZh
        tr.translate(said)
            .addOnSuccessListener { out ->
                setTranslation(src, out)
                status.text = "Tap a bubble to hear it again."
                speak(out, if (lang == "zh") "en" else "zh")
            }
            .addOnFailureListener {
                status.text = if (packsReady) "Translate error: ${it.message}"
                else "Translation pack not downloaded yet – connect to the internet once."
            }
    }

    /** Adds a chat bubble. Returns the original-text view; translation goes in its sibling. */
    private fun bubble(original: String, translation: String, lang: String, live: Boolean): TextView {
        val mine = lang == "zh"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(14))
            background = if (mine) gradient(Color.parseColor("#3A1626"), Color.parseColor("#3A2416"), 20)
            else gradient(Color.parseColor("#132544"), Color.parseColor("#0F3340"), 20)
        }
        box.addView(text(if (mine) "中文 → EN" else "EN → 中文", 11f, if (mine) Ui.ZH_B else Ui.EN_B, bold = true))
        val orig = text(original, 15f, if (live) Ui.MUTED else Color.parseColor("#C9CFEA"))
        box.addView(orig)
        val trans = text(translation, 20f, Ui.TEXT, bold = true).apply {
            visibility = if (translation.isEmpty()) View.GONE else View.VISIBLE
            setPadding(0, dp(6), 0, 0)
        }
        box.addView(trans)
        box.setOnClickListener {
            if (trans.text.isNotEmpty()) speak(trans.text.toString(), if (mine) "en" else "zh", force = true)
        }
        val params = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(10)
            if (mine) rightMargin = dp(36) else leftMargin = dp(36)
        }
        list.addView(box, params)
        scrollDown()
        return orig
    }

    private fun setTranslation(orig: TextView, out: String) {
        val box = orig.parent as LinearLayout
        val trans = box.getChildAt(2) as TextView
        trans.text = out
        trans.visibility = View.VISIBLE
        scrollDown()
    }

    private fun speak(textOut: String, lang: String, force: Boolean = false) {
        if (!speakAloud && !force) return
        val t = tts ?: return
        if (!ttsReady) { status.text = "Text-to-speech is not ready on this phone."; return }
        val locale = if (lang == "zh") Locale.SIMPLIFIED_CHINESE else Locale.US
        val ok = t.setLanguage(locale)
        if (ok == TextToSpeech.LANG_MISSING_DATA || ok == TextToSpeech.LANG_NOT_SUPPORTED) {
            status.text = if (lang == "zh")
                "No Chinese voice installed. Settings → Accessibility → Text-to-speech → install Chinese voice."
            else "No English voice installed in Text-to-speech settings."
            return
        }
        t.speak(textOut, TextToSpeech.QUEUE_FLUSH, null, "utt")
    }

    private fun scrollDown() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }

    override fun onDestroy() {
        listener?.stopAndWait()
        tts?.shutdown()
        zhEn.close(); enZh.close()
        super.onDestroy()
    }
}
