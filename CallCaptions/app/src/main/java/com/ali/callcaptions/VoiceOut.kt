package com.ali.callcaptions

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Speaks text out loud, one item after another, in the order it was queued.
 * Chinese uses a voice built into the app (works offline on every phone);
 * English uses the phone's own text-to-speech.
 */
class VoiceOut(context: Context, private val onSpeaking: (Boolean) -> Unit) {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val pending = AtomicInteger(0)
    @Volatile private var cancelled = 0L
    @Volatile private var track: AudioTrack? = null

    private var sysTts: TextToSpeech? = null
    @Volatile private var sysReady = false
    private var zhTts: OfflineTts? = null

    init {
        sysTts = TextToSpeech(app) { st -> sysReady = st == TextToSpeech.SUCCESS }
        // Load the Chinese voice in the background so the first sentence is quick.
        worker.execute { runCatching { zh() } }
    }

    private fun zh(): OfflineTts {
        zhTts?.let { return it }
        val d = "tts-zh"
        val cfg = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                matcha = OfflineTtsMatchaModelConfig(
                    acousticModel = "$d/model-steps-3.onnx",
                    vocoder = "vocos-22khz-univ.onnx",
                    lexicon = "$d/lexicon.txt",
                    tokens = "$d/tokens.txt",
                ),
                numThreads = 2,
            ),
            ruleFsts = "$d/phone.fst,$d/date.fst,$d/number.fst",
            maxNumSentences = 1,
        )
        return OfflineTts(app.assets, cfg).also { zhTts = it }
    }

    /** Queue a sentence. lang = "zh" or "en". */
    fun speak(text: String, lang: String) {
        if (text.isBlank()) return
        val ticket = cancelled
        if (pending.incrementAndGet() == 1) main.post { onSpeaking(true) }
        worker.execute {
            try {
                if (ticket == cancelled) {
                    if (lang == "zh") playChinese(text, ticket) else playEnglish(text, ticket)
                }
            } catch (e: Throwable) {
            } finally {
                if (pending.decrementAndGet() <= 0) {
                    // short gap so the speaker's echo isn't heard as speech
                    main.postDelayed({ if (pending.get() <= 0) onSpeaking(false) }, 350)
                }
            }
        }
    }

    /** Stop everything that is playing or waiting. */
    fun stopAll() {
        cancelled = SystemClock.uptimeMillis()
        runCatching { track?.pause(); track?.flush() }
        sysTts?.stop()
    }

    private fun playChinese(text: String, ticket: Long) {
        val tts = zh()
        val audio = tts.generate(text, sid = 0, speed = 1.0f)
        if (ticket != cancelled || audio.samples.isEmpty()) return
        val sr = audio.sampleRate
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, sr * 4 / 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        try {
            t.play()
            t.write(audio.samples, 0, audio.samples.size, AudioTrack.WRITE_BLOCKING)
            // wait until the last sample has actually been played
            val total = audio.samples.size
            val deadline = SystemClock.uptimeMillis() + total * 1000L / sr + 1500
            while (ticket == cancelled && t.playbackHeadPosition < total &&
                SystemClock.uptimeMillis() < deadline) {
                Thread.sleep(30)
            }
        } finally {
            runCatching { t.stop() }
            t.release()
            track = null
        }
    }

    private fun playEnglish(text: String, ticket: Long) {
        val t = sysTts ?: return
        var waited = 0
        while (!sysReady && waited < 3000) { Thread.sleep(100); waited += 100 }
        if (!sysReady || ticket != cancelled) return
        t.setLanguage(Locale.US)
        val done = CountDownLatch(1)
        val id = "u" + SystemClock.uptimeMillis()
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { done.countDown() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { done.countDown() }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { done.countDown() }
        })
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        done.await(30, TimeUnit.SECONDS)
    }

    fun shutdown() {
        stopAll()
        worker.execute { runCatching { zhTts?.release() } }
        worker.shutdown()
        sysTts?.shutdown()
    }
}
