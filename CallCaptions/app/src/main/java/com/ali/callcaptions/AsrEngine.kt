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
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentification
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationConfig
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationWhisperConfig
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
    @Volatile private var lid: SpokenLanguageIdentification? = null
    private val lidLock = Any()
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
                // Second opinion on the language (Whisper). Optional: captions still work without it.
                lid = runCatching {
                    SpokenLanguageIdentification(assets, SpokenLanguageIdentificationConfig(
                        whisper = SpokenLanguageIdentificationWhisperConfig(
                            encoder = "lid/tiny-encoder.int8.onnx",
                            decoder = "lid/tiny-decoder.onnx",
                        ),
                        numThreads = 2,
                    ))
                }.getOrNull()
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

    /**
     * Recognise a finished sentence. With lang = "" the language is decided by two models:
     * SenseVoice's own guess plus Whisper language ID, which is much better at telling
     * accented English (Pakistani, Indian, Chinese-accented…) apart from Chinese.
     */
    fun recognizeFinal(samples: FloatArray, lang: String = ""): Result {
        if (lang.isNotEmpty()) return recognize(samples, lang)
        val auto = recognize(samples, "")
        if (auto.text.isEmpty()) return auto
        // Japanese kana in the output means SenseVoice misheard (often accented English), not Chinese
        val kana = auto.text.any { it in '\u3040'..'\u30ff' }
        val svZh = !kana && (auto.text.any { isCjk(it) } || auto.lang.contains("zh") || auto.lang.contains("yue"))
        val heard = detect(samples)
        val seconds = samples.size.toFloat() / SAMPLE_RATE
        val zh = when (heard) {
            "zh", "yue" -> true
            // South-Asian languages: accented English is often heard as these; never Chinese
            "ur", "hi", "pa", "sd", "ps", "bn", "ne", "mr", "gu" -> false
            // Whisper is unreliable on very short clips, so trust it only from ~1.2 s
            "en" -> svZh && seconds < 1.2f
            "" -> svZh
            else -> svZh
        }
        val want = if (zh) "zh" else "en"
        if (zh == svZh) return Result(auto.text, "<|$want|>")
        val fixed = recognize(samples, want)
        return if (fixed.text.isEmpty()) auto else Result(fixed.text, "<|$want|>")
    }

    /** Whisper language ID ("en", "zh", "ur", …) or "" if unavailable. */
    fun detect(samples: FloatArray): String {
        val l = lid ?: return ""
        if (samples.size < SAMPLE_RATE / 4) return ""
        return synchronized(lidLock) {
            runCatching {
                val s = l.createStream()
                try {
                    s.acceptWaveform(samples, SAMPLE_RATE)
                    l.compute(s).trim()
                } finally {
                    s.release()
                }
            }.getOrDefault("")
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
