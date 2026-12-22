package app.shilex.android.wake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import app.shilex.android.Diag
import app.shilex.android.local.OfflineSpeech
import app.shilex.android.local.SelfVoice
import org.json.JSONObject
import org.vosk.Recognizer

/**
 * Lightweight always-on wake-word listener using the bundled offline Vosk model with a
 * grammar-constrained recognizer ("hey shilex", "hey jarvis", "hey siri", "ok shilex").
 * Releases the microphone immediately when a wake phrase is heard so command listening
 * can take over without conflict.
 */
class WakeListener(
    private val context: Context,
    private val onWake: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var worker: Thread? = null

    fun start() {
        if (running) return
        if (!OfflineSpeech.get(context).available()) return
        running = true
        worker = Thread({ loop() }, "wake-listener").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        worker = null
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val rate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            rate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, rate * 2),
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            running = false
            Diag.w("wake: mic busy")
            return
        }
        val model = runCatching { OfflineSpeech.get(context).model() }.getOrElse {
            record.release()
            running = false
            Diag.w("wake: model load failed (${it.javaClass.simpleName})")
            return
        }
        var woken = false
        try {
            record.startRecording()
            Recognizer(model, rate.toFloat(), GRAMMAR).use { recognizer ->
                val chunk = ShortArray(CHUNK)
                while (running) {
                    val read = record.read(chunk, 0, chunk.size)
                    if (read <= 0) break
                    if (SelfVoice.recent()) continue
                    val done = recognizer.acceptWaveForm(chunk, read)
                    val heard = if (done) text(recognizer.result, "text") else text(recognizer.partialResult, "partial")
                    if (isWake(heard)) {
                        Diag.i("wake: heard \"$heard\"")
                        woken = true
                        running = false
                        break
                    }
                }
            }
        } catch (e: Exception) {
            Diag.w("wake: listener error (${e.javaClass.simpleName})")
        } finally {
            runCatching { record.stop() }
            record.release()
        }
        if (woken) {
            main.post { onWake() }
        }
    }

    private fun text(json: String, key: String): String =
        runCatching { JSONObject(json).optString(key) }.getOrDefault("").lowercase().trim()

    private fun isWake(heard: String): Boolean {
        if (heard.isEmpty()) return false
        return PHRASES.any { it in heard }
    }

    companion object {
        private const val CHUNK = 1600
        private val PHRASES = listOf("hey shilex", "hey jarvis", "hey siri", "ok shilex", "ok jarvis")
        private const val GRAMMAR = """["hey shilex", "hey jarvis", "hey siri", "ok shilex", "ok jarvis", "[unk]"]"""
    }
}
