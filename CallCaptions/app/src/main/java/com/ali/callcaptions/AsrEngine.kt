package com.ali.callcaptions

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/** One shared offline speech engine (SenseVoice: Chinese + English with language detection). */
object AsrEngine {
    const val SAMPLE_RATE = 16000

    data class Result(val text: String, val lang: String) {
        /** true when the speech was English (no translation needed for captions). */
        val isEnglish: Boolean
            get() = text.none { AsrEngine.isCjk(it) } &&
                (lang.contains("en") || text.any { it in 'a'..'z' || it in 'A'..'Z' })
    }

    @Volatile private var recognizer: OfflineRecognizer? = null
    private var baseConfig: OfflineRecognizerConfig? = null
    private var currentLang = ""
    private var loading = false
    private val waiting = mutableListOf<(String?) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    val ready: Boolean get() = recognizer != null

    /** Loads the model once; callback gets null on success or an error message. Main thread. */
    fun load(context: Context, done: (String?) -> Unit) {
        if (recognizer != null) { done(null); return }
        waiting += done
        if (loading) return
        loading = true
        val assets = context.applicationContext.assets
        Thread {
            val err = try {
                val config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        senseVoice = OfflineSenseVoiceModelConfig(
                            model = "sv/model.int8.onnx",
                            language = "",
                            useInverseTextNormalization = true,
                        ),
                        tokens = "sv/tokens.txt",
                        numThreads = 4,
                    ),
                )
                recognizer = OfflineRecognizer(assets, config)
                baseConfig = config
                null
            } catch (e: Throwable) {
                e.message ?: e.toString()
            }
            main.post {
                loading = false
                val list = waiting.toList(); waiting.clear()
                list.forEach { it(err) }
            }
        }.start()
    }

    /** Each listener needs its own VAD (it keeps state). */
    fun newVad(context: Context, maxSpeech: Float = 8f, minSilence: Float = 0.35f): Vad =
        Vad(
            context.applicationContext.assets,
            VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = "silero_vad.onnx",
                    threshold = 0.5f,
                    minSilenceDuration = minSilence,
                    minSpeechDuration = 0.2f,
                    windowSize = 512,
                    maxSpeechDuration = maxSpeech,
                ),
                sampleRate = SAMPLE_RATE,
                numThreads = 1,
            )
        )

    /** Recognise a chunk of 16 kHz mono audio. Safe to call from any background thread. */
    fun recognize(samples: FloatArray, lang: String = ""): Result {
        val r = recognizer ?: return Result("", "")
        if (samples.size < SAMPLE_RATE / 5) return Result("", "")
        synchronized(lock) {
            if (lang != currentLang) {
                baseConfig?.let { base ->
                    r.setConfig(base.copy(modelConfig = base.modelConfig.copy(
                        senseVoice = base.modelConfig.senseVoice.copy(language = lang))))
                    currentLang = lang
                }
            }
            val s = r.createStream()
            try {
                s.acceptWaveform(samples, SAMPLE_RATE)
                r.decode(s)
                val res = r.getResult(s)
                return Result(res.text.trim(), res.lang)
            } finally {
                s.release()
            }
        }
    }

    fun isCjk(c: Char): Boolean = c in '\u4e00'..'\u9fff' || c in '\u3400'..'\u4dbf'
}

/** Growable float buffer for audio. */
class FloatBuf {
    var data = FloatArray(SAMPLE_CAP)
    var size = 0
    fun add(src: FloatArray, n: Int = src.size) {
        if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n))
        System.arraycopy(src, 0, data, size, n)
        size += n
    }
    fun slice(from: Int, to: Int): FloatArray = data.copyOfRange(from.coerceIn(0, size), to.coerceIn(0, size))
    /** Keep only the last [keep] samples. Returns how many were dropped. */
    fun keepLast(keep: Int): Int {
        if (size <= keep) return 0
        val drop = size - keep
        System.arraycopy(data, drop, data, 0, keep)
        size = keep
        return drop
    }
    fun clear() { size = 0 }
    companion object { const val SAMPLE_CAP = AsrEngine.SAMPLE_RATE * 10 }
}
