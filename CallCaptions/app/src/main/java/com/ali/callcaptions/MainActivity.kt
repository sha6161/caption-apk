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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions

class MainActivity : Activity() {

    private lateinit var status: TextView
    private var translator: Translator? = null
    private var modelReady = false
    private var downloading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "Call Captions"
            textSize = 24f
        })
        root.addView(TextView(this).apply {
            text = "Chinese speech → English captions over any app.\n\n" +
                "1. Tap START and allow everything it asks.\n" +
                "2. Start your video call and put it on LOUDSPEAKER.\n" +
                "3. Watch the caption box. The 'mic' number should jump when the other person talks.\n\n" +
                "If the mic number stays flat during the call, your phone is blocking the mic for other apps."
            textSize = 15f
            setPadding(0, pad, 0, pad)
        })
        status = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#4CAF50"))
            setPadding(0, 0, 0, pad)
        }
        root.addView(status)

        root.addView(Button(this).apply {
            text = "Turn on call mode (needed for WhatsApp/WeChat calls)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })
        root.addView(Button(this).apply {
            text = "Start captions"
            setOnClickListener { nextStep() }
        })
        root.addView(Button(this).apply {
            text = "Stop captions"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptionService::class.java))
                status.text = "Stopped."
            }
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        val callMode = (Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: "").contains(packageName)
        val modeLine = if (callMode) "Call mode: ON ✓" else
            "Call mode: OFF – tap 'Turn on call mode', open Call Captions and switch it on."
        status.text = modeLine + "\n" + when {
            CaptionService.running -> "Captions are running."
            else -> "Ready. Tap Start captions.\nTip: test first without a call — play a Chinese video on another device."
        }
    }

    private fun nextStep() {
        // 1. Microphone (+ notifications on Android 13+)
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(missing.toTypedArray(), 1)
            return
        }

        // 2. Draw over other apps
        if (!Settings.canDrawOverlays(this)) {
            status.text = "Turn ON 'Display over other apps' for Call Captions, then come back and tap Start again."
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }

        // 3. Offline Chinese→English translation pack
        if (!modelReady) {
            if (downloading) return
            downloading = true
            status.text = "Downloading Chinese→English pack (~30 MB, one time)…"
            val t = translator ?: Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(TranslateLanguage.CHINESE)
                    .setTargetLanguage(TranslateLanguage.ENGLISH)
                    .build()
            ).also { translator = it }
            t.downloadModelIfNeeded()
                .addOnSuccessListener {
                    downloading = false
                    modelReady = true
                    nextStep()
                }
                .addOnFailureListener {
                    downloading = false
                    status.text = "Download failed: ${it.message}\nCheck internet (VPN may be needed in China) and tap Start again."
                }
            return
        }

        // 4. Start the caption service
        startForegroundService(Intent(this, CaptionService::class.java))
        status.text = "Captions running. Start your call on loudspeaker."
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            nextStep()
        } else {
            status.text = "Microphone permission is required."
        }
    }

    override fun onDestroy() {
        translator?.close()
        super.onDestroy()
    }
}
