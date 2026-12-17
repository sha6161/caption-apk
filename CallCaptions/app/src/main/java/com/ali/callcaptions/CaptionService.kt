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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

class CaptionService : Service() {

    companion object {
        @Volatile var running = false
        private const val CHANNEL = "captions"
        private const val ACTION_STOP = "com.ali.callcaptions.STOP"
        private const val SAMPLE_RATE = 16000
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var overlay: View? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var statusView: TextView
    private lateinit var zhView: TextView
    private lateinit var enView: TextView

    private val sources = listOf(
        MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
        MediaRecorder.AudioSource.MIC to "MIC",
        MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED",
        MediaRecorder.AudioSource.CAMCORDER to "CAMCORDER",
        MediaRecorder.AudioSource.VOICE_COMMUNICATION to "VOICE_COMM"
    )
    private var sourceIndex = 0
    @Volatile private var recognizer: OnlineRecognizer? = null
    private var loading = false
    @Volatile private var capturing = false
    private var captureThread: Thread? = null
    @Volatile private var stopped = false
    // Live caption state
    private var blockId = 0
    private var currentZh = ""      // finished pieces of the sentence being spoken
    private var partialZh = ""      // words still being recognised
    private var lastFinalAt = 0L
    private var liveEn = ""
    private var translating = false
    private var pendingTranslate = false
    private val history = ArrayDeque<String>()
    private val ticker = object : Runnable {
        override fun run() {
            // Close the sentence after a short pause so captions don't pile up
            if (currentZh.isNotEmpty() && partialZh.isEmpty() &&
                SystemClock.uptimeMillis() - lastFinalAt > 700
            ) commitBlock()
            if (!stopped) handler.postDelayed(this, 300)
        }
    }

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
        if (recognizer == null && !loading) loadModel()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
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
            textSize = 13f
            setTextColor(Color.parseColor("#8BC34A"))
            setOnClickListener { switchSource() }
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
        zhView.text = (currentZh + partialZh).takeLast(40)
    }

    // ---------- Offline recognition (sherpa-onnx) ----------

    private fun loadModel() {
        loading = true
        setStatus("Loading Chinese speech model…")
        Thread {
            try {
                val dir = "asr-zh"
                val config = OnlineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = "$dir/encoder.int8.onnx",
                            decoder = "$dir/decoder.onnx",
                            joiner = "$dir/joiner.int8.onnx",
                        ),
                        tokens = "$dir/tokens.txt",
                        modelType = "zipformer2",
                        numThreads = 4,
                    ),
                    endpointConfig = EndpointConfig(
                        rule1 = EndpointRule(false, 2.0f, 0.0f),
                        rule2 = EndpointRule(true, 0.8f, 0.0f),
                        rule3 = EndpointRule(false, 0.0f, 12.0f),
                    ),
                    enableEndpoint = true,
                    decodingMethod = "modified_beam_search",
                    maxActivePaths = 4,
                )
                val r = OnlineRecognizer(assets, config)
                handler.post {
                    loading = false
                    if (stopped) { r.release(); return@post }
                    recognizer = r
                    startCapture()
                }
            } catch (e: Throwable) {
                handler.post { loading = false; setStatus("Model error: ${e.message}") }
            }
        }.start()
    }

    private fun clean(t: String) = t.replace(" ", "").trim()

    private fun startCapture() {
        stopCapture()
        val r = recognizer ?: return
        val (src, name) = sources[sourceIndex]
        capturing = true
        captureThread = Thread {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val chunk = SAMPLE_RATE / 10 // 100 ms of samples
            val rec = try {
                AudioRecord(
                    src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, chunk * 2) * 2
                )
            } catch (e: Exception) {
                handler.post { setStatus("Mic error ($name): ${e.message} – tap to switch") }
                return@Thread
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                handler.post { setStatus("Mic source $name not available – tap to switch") }
                return@Thread
            }
            val stream = try {
                r.createStream()
            } catch (e: Exception) {
                rec.release()
                handler.post { setStatus("Recognizer error: ${e.message}") }
                return@Thread
            }
            val buf = ShortArray(chunk)
            val samples = FloatArray(chunk)
            var silentMs = 0L
            var lastUi = 0L
            var lastPartial = ""
            try {
                rec.startRecording()
                while (capturing) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n <= 0) {
                        handler.post { setStatus("Mic read error $n ($name) – tap to switch") }
                        Thread.sleep(300)
                        continue
                    }
                    var sum = 0.0
                    var allZero = true
                    for (i in 0 until n) {
                        val v = buf[i].toDouble()
                        if (v != 0.0) allZero = false
                        sum += v * v
                    }
                    val rms = Math.sqrt(sum / n)
                    val db = if (rms > 0) 20 * Math.log10(rms / 32768.0) else -100.0
                    val level = ((db + 70) * 100 / 70).toInt().coerceIn(0, 100)
                    silentMs = if (allZero) silentMs + n * 1000L / SAMPLE_RATE else 0L

                    val now = SystemClock.uptimeMillis()
                    if (now - lastUi > 300) {
                        lastUi = now
                        val msg = if (silentMs > 2000)
                            "⚠ Mic muted by phone ($name) – tap to switch"
                        else
                            "Listening · $name · mic $level  (tap to switch)"
                        handler.post { setStatus(msg) }
                    }

                    for (i in 0 until n) samples[i] = buf[i] / 32768f
                    stream.acceptWaveform(if (n == chunk) samples else samples.copyOf(n), SAMPLE_RATE)
                    while (r.isReady(stream)) r.decode(stream)
                    val text = clean(r.getResult(stream).text)
                    if (r.isEndpoint(stream)) {
                        r.reset(stream)
                        lastPartial = ""
                        if (text.isNotEmpty()) handler.post { onFinal(text) }
                    } else if (text.isNotEmpty() && text != lastPartial) {
                        lastPartial = text
                        handler.post { onPartial(text) }
                    }
                }
            } catch (e: Exception) {
                handler.post { setStatus("Capture error: ${e.message}") }
            } finally {
                runCatching { rec.stop() }
                rec.release()
                stream.release()
            }
        }.apply { start() }
    }

    private fun stopCapture() {
        capturing = false
        captureThread?.join(1000)
        captureThread = null
    }

    private fun switchSource() {
        sourceIndex = (sourceIndex + 1) % sources.size
        setStatus("Switching to ${sources[sourceIndex].second}…")
        startCapture()
    }

    private fun onPartial(zh: String) {
        if (stopped) return
        partialZh = zh
        requestTranslate()
    }

    private fun onFinal(zh: String) {
        if (stopped) return
        currentZh += zh
        partialZh = ""
        lastFinalAt = SystemClock.uptimeMillis()
        if (currentZh.length >= 28) commitBlock() else requestTranslate()
    }

    // Translate the whole sentence so far (better context, live updates)
    private fun requestTranslate() {
        val text = currentZh + partialZh
        renderEnglish()
        if (text.isBlank()) return
        if (translating) { pendingTranslate = true; return }
        translating = true
        val id = blockId
        translator.translate(text)
            .addOnSuccessListener { en ->
                if (!stopped && id == blockId) { liveEn = en; renderEnglish() }
            }
            .addOnFailureListener { setStatus("Translate error: ${it.message}") }
            .addOnCompleteListener {
                translating = false
                if (pendingTranslate && !stopped) { pendingTranslate = false; requestTranslate() }
            }
    }

    // Sentence finished: translate it once more in full and move it up
    private fun commitBlock() {
        val zh = currentZh
        currentZh = ""
        blockId++
        liveEn = ""
        if (zh.isBlank()) return
        translator.translate(zh)
            .addOnSuccessListener { en ->
                if (stopped) return@addOnSuccessListener
                history.addLast(en)
                while (history.size > 2) history.removeFirst()
                renderEnglish()
            }
    }

    override fun onDestroy() {
        stopped = true
        running = false
        handler.removeCallbacksAndMessages(null)
        stopCapture()
        recognizer?.release()
        recognizer = null
        translator.close()
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
        super.onDestroy()
    }
}
