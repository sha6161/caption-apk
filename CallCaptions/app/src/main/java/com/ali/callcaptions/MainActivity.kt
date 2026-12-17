package com.ali.callcaptions

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ali.callcaptions.Ui.bigButton
import com.ali.callcaptions.Ui.card
import com.ali.callcaptions.Ui.chip
import com.ali.callcaptions.Ui.dp
import com.ali.callcaptions.Ui.ghostButton
import com.ali.callcaptions.Ui.gradient
import com.ali.callcaptions.Ui.rounded
import com.ali.callcaptions.Ui.lp
import com.ali.callcaptions.Ui.space
import com.ali.callcaptions.Ui.styleWindow
import com.ali.callcaptions.Ui.text
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var callChip: TextView
    private lateinit var runChip: TextView
    private lateinit var engineChip: TextView
    private lateinit var startBtn: TextView
    private var translator: Translator? = null
    private var modelReady = false
    private var downloading = false
    private lateinit var preview: TextView
    private lateinit var lookRows: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleWindow()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(36), dp(20), dp(28))
        }

        // ---- Header
        val logo = TextView(this).apply {
            text = "文A"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = gradient(Ui.ACCENT_A, Ui.ACCENT_B, 18)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(logo, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, 0, 0)
                addView(text("Call Captions", 26f, bold = true))
                addView(text("Chinese ⇄ English · fully offline", 14f, Ui.MUTED))
            })
        }
        root.addView(header)
        root.addView(space(22))

        // ---- Live captions card
        val cap = card()
        cap.addView(text("🎧  Live captions", 19f, bold = true))
        cap.addView(space(6))
        cap.addView(text(
            "Floating captions over any app. Chinese is translated to English; English speech is shown as it is.",
            14f, Ui.MUTED
        ))
        cap.addView(space(14))
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        callChip = chip("", Ui.MUTED)
        runChip = chip("", Ui.MUTED)
        engineChip = chip("", Ui.MUTED)
        chips.addView(callChip)
        chips.addView(space(1), LinearLayout.LayoutParams(dp(8), 1))
        chips.addView(runChip)
        chips.addView(space(1), LinearLayout.LayoutParams(dp(8), 1))
        chips.addView(engineChip)
        cap.addView(chips)
        cap.addView(space(16))
        startBtn = bigButton("Start captions") {
            if (CaptionService.running) {
                stopService(Intent(this, CaptionService::class.java))
                CaptionService.running = false
                refresh()
            } else nextStep()
        }
        cap.addView(startBtn, lp())
        cap.addView(space(10))
        cap.addView(ghostButton("Call mode settings (WhatsApp / WeChat calls)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, lp())
        status = text("", 13f, Ui.MUTED).apply { setPadding(0, dp(12), 0, 0) }
        cap.addView(status)
        root.addView(cap, lp())
        root.addView(space(16))

        // ---- Caption look card
        val look = card()
        look.addView(text("🎨  Caption look", 19f, bold = true))
        look.addView(space(4))
        look.addView(text("Also on the caption box: tap ⚙. Drag the box to place it anywhere.", 13f, Ui.MUTED))
        look.addView(space(12))
        preview = text("Hello, how are you?", 18f, bold = true).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        look.addView(preview, lp())
        look.addView(space(12))
        lookRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        look.addView(lookRows, lp())
        root.addView(look, lp())
        root.addView(space(16))
        buildLook()

        // ---- Voice translator card
        val tr = card()
        tr.addView(text("🗣  Voice translator", 19f, bold = true))
        tr.addView(space(6))
        tr.addView(text(
            "Talk face to face. Speak Chinese or English, see the translation and hear it spoken out loud.",
            14f, Ui.MUTED
        ))
        tr.addView(space(16))
        tr.addView(bigButton("Open translator", Ui.ZH_A, Ui.ZH_B) {
            startActivity(Intent(this, TranslatorActivity::class.java))
        }, lp())
        root.addView(tr, lp())
        root.addView(space(18))

        // ---- Tips
        root.addView(text(
            "Tips\n• On calls, use loudspeaker so the mic hears the other person.\n" +
                "• Tap the green status line on the caption box to switch microphone source.\n" +
                "• For best English detection with a strong accent, the translator's “English only” mode is the safest.",
            13f, Ui.MUTED
        ))

        setContentView(ScrollView(this).apply {
            background = Ui.background()
            isFillViewport = true
            addView(root)
        })

        // Warm up the speech engine in the background
        AsrEngine.load(this) { refresh() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        buildLook()
    }

    private fun refresh() {
        val callMode = (Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: "").contains(packageName)
        setChip(callChip, if (callMode) "● Call mode ON" else "○ Call mode OFF", if (callMode) Ui.GREEN else Ui.AMBER)
        val running = CaptionService.running
        setChip(runChip, if (running) "● Running" else "○ Stopped", if (running) Ui.GREEN else Ui.MUTED)
        setChip(engineChip, if (AsrEngine.ready) "● Engine ready" else "◌ Loading…", if (AsrEngine.ready) Ui.GREEN else Ui.MUTED)
        startBtn.text = if (running) "Stop captions" else "Start captions"
        startBtn.background = if (running) gradient(Ui.RED, Ui.ZH_B, 28) else gradient(Ui.ACCENT_A, Ui.ACCENT_B, 28)
        if (!callMode && status.text.isEmpty())
            status.text = "Turn on call mode to caption WhatsApp / WeChat calls."
    }

    private fun option(label: String, on: Boolean, click: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(if (on) Color.WHITE else Ui.TEXT)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        background = if (on) gradient(Ui.ACCENT_A, Ui.ACCENT_B, 16)
        else rounded(Color.argb(22, 255, 255, 255), 16, Color.argb(50, 255, 255, 255))
        setPadding(dp(10), dp(9), dp(10), dp(9))
        setOnClickListener { click(); buildLook() }
    }

    private fun row(vararg views: TextView) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEachIndexed { i, v ->
            if (i > 0) addView(space(1), LinearLayout.LayoutParams(dp(8), 1))
            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /** Size, position and see-through options; changes apply to the running captions at once. */
    private fun buildLook() {
        val clear = CaptionStyle.transparent(this)
        val pos = CaptionStyle.position(this)
        preview.textSize = 18f * CaptionStyle.size(this)
        preview.background = if (clear) rounded(Color.argb(30, 255, 255, 255), 14)
        else rounded(Color.argb(215, 12, 16, 32), 14, Color.argb(90, 124, 92, 255))
        if (clear) preview.setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
        else preview.setShadowLayer(0f, 0f, 0f, 0)

        lookRows.removeAllViews()
        lookRows.addView(text("Text size  ·  ${CaptionStyle.sizeLabel(this)}", 13f, Ui.MUTED))
        lookRows.addView(space(6))
        lookRows.addView(row(
            option("A−  Smaller", false) { CaptionStyle.smaller(this) },
            option("A+  Bigger", false) { CaptionStyle.bigger(this) },
        ), lp())
        lookRows.addView(space(12))
        lookRows.addView(text("Position", 13f, Ui.MUTED))
        lookRows.addView(space(6))
        lookRows.addView(row(
            option("Top", pos == CaptionStyle.TOP) { CaptionStyle.setPosition(this, CaptionStyle.TOP) },
            option("Middle", pos == CaptionStyle.MIDDLE) { CaptionStyle.setPosition(this, CaptionStyle.MIDDLE) },
            option("Bottom", pos == CaptionStyle.BOTTOM) { CaptionStyle.setPosition(this, CaptionStyle.BOTTOM) },
        ), lp())
        lookRows.addView(space(12))
        lookRows.addView(text("Background", 13f, Ui.MUTED))
        lookRows.addView(space(6))
        lookRows.addView(row(
            option("◼ Solid", !clear) { CaptionStyle.setTransparent(this, false) },
            option("◑ Clear", clear) { CaptionStyle.setTransparent(this, true) },
        ), lp())
    }

    private fun setChip(v: TextView, label: String, color: Int) {
        v.text = label
        v.setTextColor(color)
        v.background = rounded(Color.argb(38, Color.red(color), Color.green(color), Color.blue(color)), 14)
    }

    private fun nextStep() {
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(missing.toTypedArray(), 1)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            status.text = "Turn ON 'Display over other apps' for Call Captions, then come back and tap Start."
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (!modelReady) {
            if (downloading) return
            downloading = true
            status.text = "Getting the offline Chinese↔English translation pack (one time, ~30 MB)…"
            val t = translator ?: Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(TranslateLanguage.CHINESE)
                    .setTargetLanguage(TranslateLanguage.ENGLISH)
                    .build()
            ).also { translator = it }
            t.downloadModelIfNeeded()
                .addOnSuccessListener { downloading = false; modelReady = true; nextStep() }
                .addOnFailureListener {
                    downloading = false
                    status.text = "Download failed: ${it.message}\nConnect to the internet once and tap Start again."
                }
            return
        }
        startForegroundService(Intent(this, CaptionService::class.java))
        CaptionService.running = true
        status.text = "Captions running. Start your call on loudspeaker."
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) nextStep()
        else status.text = "Microphone permission is required."
    }

    override fun onDestroy() {
        translator?.close()
        super.onDestroy()
    }
}
