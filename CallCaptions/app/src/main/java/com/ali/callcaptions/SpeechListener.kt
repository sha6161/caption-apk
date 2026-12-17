package com.ali.callcaptions

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Records the microphone, finds speech with a VAD and recognises it with [AsrEngine].
 * - continuous = true  : keeps listening forever (live captions), partial results while speaking.
 * - continuous = false : one utterance, then stops (voice translator).
 * All callbacks arrive on the main thread.
 */
class SpeechListener(
    private val context: Context,
    private val source: Int,
    private val continuous: Boolean,
    private val lang: String = "", // "" = auto, "zh" or "en" to force
    private val cb: Callback,
    private val pauseSec: Float = if (continuous) 0.35f else 0.9f,
    private val maxSpeechSec: Float = if (continuous) 8f else 25f,
) {
    /** While true the mic audio is ignored (e.g. while the app itself is talking). */
    @Volatile var paused = false
    interface Callback {
        fun onLevel(level: Int, muted: Boolean) {}
        fun onPartial(r: AsrEngine.Result) {}
        fun onFinal(r: AsrEngine.Result) {}
        fun onError(msg: String) {}
        fun onStopped() {}
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var finishNow = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        finishNow = false
        thread = Thread { loop() }.apply { start() }
    }

    /** Continuous: stop at once. Single: stop recording and recognise what was said. */
    fun stop() {
        if (continuous) running = false else finishNow = true
    }

    fun stopAndWait() {
        running = false
        thread?.join(1500)
        thread = null
    }

    private fun post(f: () -> Unit) {
        main.post { f() }
    }

    private fun loop() {
        val sr = AsrEngine.SAMPLE_RATE
        val chunk = sr / 10 // 100 ms
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(source, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sr * 4))
        } catch (e: Exception) {
            post { cb.onError("Mic error: ${e.message}"); cb.onStopped() }
            running = false
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            post { cb.onError("Microphone not available"); cb.onStopped() }
            running = false
            return
        }
        val vad = try {
            AsrEngine.newVad(context, maxSpeech = maxSpeechSec, minSilence = pauseSec)
        } catch (e: Throwable) {
            rec.release()
            post { cb.onError("VAD error: ${e.message}"); cb.onStopped() }
            running = false
            return
        }

        val shorts = ShortArray(chunk)
        val floats = FloatArray(chunk)
        val buf = FloatBuf()
        val win = 512
        var offset = 0
        var speech = false
        var speechStart = 0
        var lastDecode = 0L
        var decodeGap = 300L
        var lastPartial = ""
        var silentMs = 0L
        var lastUi = 0L
        val startedAt = SystemClock.uptimeMillis()
        var heardAnything = false

        try {
            rec.startRecording()
            while (running) {
                val n = rec.read(shorts, 0, chunk)
                if (n <= 0) { Thread.sleep(50); continue }
                if (paused) {
                    if (buf.size > 0 || speech) {
                        buf.clear(); offset = 0; speech = false; lastPartial = ""
                        vad.reset()
                    }
                    continue
                }

                // level + muted detection
                var sum = 0.0
                var allZero = true
                for (i in 0 until n) {
                    val v = shorts[i]
                    if (v.toInt() != 0) allZero = false
                    sum += v.toDouble() * v
                    floats[i] = v / 32768f
                }
                silentMs = if (allZero) silentMs + n * 1000L / sr else 0L
                val now = SystemClock.uptimeMillis()
                if (now - lastUi > 150) {
                    lastUi = now
                    val rms = Math.sqrt(sum / n)
                    val db = if (rms > 0) 20 * Math.log10(rms / 32768.0) else -100.0
                    val level = ((db + 70) * 100 / 70).toInt().coerceIn(0, 100)
                    val muted = silentMs > 2000
                    post { cb.onLevel(level, muted) }
                }

                buf.add(floats, n)
                while (offset + win <= buf.size) {
                    vad.acceptWaveform(buf.slice(offset, offset + win))
                    offset += win
                    if (!speech && vad.isSpeechDetected()) {
                        speech = true
                        heardAnything = true
                        speechStart = maxOf(0, offset - sr * 2 / 5) // 0.4 s pre-roll
                        lastDecode = 0L
                    }
                }

                // Live (partial) text while someone is speaking
                if (speech && now - lastDecode > decodeGap) {
                    val t0 = SystemClock.uptimeMillis()
                    val r = AsrEngine.recognize(buf.slice(speechStart, offset), lang)
                    val took = SystemClock.uptimeMillis() - t0
                    decodeGap = maxOf(250L, took * 2)
                    lastDecode = SystemClock.uptimeMillis()
                    if (r.text.isNotEmpty() && r.text != lastPartial) {
                        lastPartial = r.text
                        post { cb.onPartial(r) }
                    }
                }

                // Finished sentences
                while (!vad.empty()) {
                    val seg = vad.front().samples
                    vad.pop()
                    val r = AsrEngine.recognizeFinal(seg, lang)
                    post { cb.onFinal(r) }
                    speech = false
                    lastPartial = ""
                    buf.clear(); offset = 0
                    if (!continuous) { running = false; break }
                }

                // Don't let the buffer grow during silence
                if (!speech && buf.size > sr * 3) {
                    val dropped = buf.keepLast(sr)
                    offset = maxOf(0, offset - dropped)
                }

                if (!continuous && running) {
                    val waited = SystemClock.uptimeMillis() - startedAt
                    if (finishNow || (!heardAnything && waited > 10_000) || waited > 30_000) {
                        val r = if (speech) AsrEngine.recognizeFinal(buf.slice(speechStart, buf.size), lang)
                        else AsrEngine.Result("", "")
                        post { cb.onFinal(r) }
                        running = false
                    }
                }
            }
        } catch (e: Throwable) {
            post { cb.onError("Listening error: ${e.message}") }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            vad.release()
            running = false
            post { cb.onStopped() }
        }
    }
}
