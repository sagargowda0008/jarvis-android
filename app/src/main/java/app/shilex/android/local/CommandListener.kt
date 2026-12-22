package app.shilex.android.local

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.shilex.android.Diag
import app.shilex.android.control.ControlService
import app.shilex.android.data.Settings

/**
 * One command recognition at a time for [LocalTurn]: the phone's speech recogniser (on-device,
 * or online if allowed) or Vosk offline. Only one recogniser exists at once ([close] before the
 * next), so two listeners never record together. A language the phone lacks steps down by itself.
 */
class CommandListener(private val context: Context, private val events: Events) {
    interface Events {
        fun ready()
        fun speechStarted()
        fun heard(texts: List<String>)
        fun nothingHeard()
        /** The microphone was taken or the recogniser is stuck. */
        fun failed(error: Int)
        /** No recogniser can run: Gemini should hear it instead. */
        fun unavailable()
    }

    private val settings = Settings(context)
    private val offline = OfflineSpeech.get(context)
    private var recognizer: SpeechRecognizer? = null
    private var currentKind: String? = null
    private var attempt: Pair<String, Boolean>? = null
    // Locale + offline combinations this phone's recogniser refused; remembered while the app runs.
    private val missing = mutableSetOf<Pair<String, Boolean>>()

    /** Where speech goes: on-device, network (only if allowed in Settings), Vosk offline, or null. */
    fun kind(): String? = when {
        Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> "on-device"
        settings.networkSpeech && SpeechRecognizer.isRecognitionAvailable(context) -> "network"
        offline.available() -> "offline"
        else -> null
    }

    fun listen(kind: String) {
        close()
        ControlService.instance?.overlay?.showListening(true)
        if (kind == "offline") {
            Diag.i("local: listening (offline speech)")
            events.ready()
            offline.listen { texts -> if (texts.isEmpty()) events.nothingHeard().also { Diag.i("local: heard nothing") } else events.heard(texts) }
            return
        }
        val created = if (kind == "on-device" && Build.VERSION.SDK_INT >= 31) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer = created
        currentKind = kind
        created.setRecognitionListener(Listener())
        // The user's language (Settings), so "पीछे जाओ", "પાછળ જાઓ" or "go back" all come through.
        // A language this phone's recogniser lacks steps down: online, then Indian English.
        val wanted = CommandWords.speechLocale(settings.replyLanguage)
        val (locale, preferOffline) = SpeechFallback.choose(wanted, kind, missing)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
        attempt = locale to preferOffline
        Diag.i("local: listening ($kind speech, $locale${if (preferOffline) ", offline" else ""})")
        created.startListening(intent)
    }

    /** Stops and releases the recogniser (and its microphone). */
    fun close() {
        recognizer?.destroy()
        recognizer = null
    }

    private inner class Listener : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            close()
            events.heard(texts)
        }

        override fun onError(error: Int) {
            close()
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    Diag.i("local: heard nothing (error $error)")
                    events.nothingHeard()
                }
                SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                    Diag.w("local: speech error $error")
                    events.failed(error)
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    val tried = attempt
                    if (tried != null && missing.add(tried)) {
                        Diag.w("local: ${tried.first} not available here (error $error), trying the next choice")
                        currentKind?.let(::listen)
                    } else if (offline.available()) {
                        Diag.i("local: falling back to Vosk offline speech")
                        listen("offline")
                    } else {
                        events.unavailable()
                    }
                }
                else -> {
                    if (currentKind != "offline" && offline.available()) {
                        Diag.i("local: speech error $error, falling back to Vosk offline speech")
                        listen("offline")
                    } else {
                        Diag.w("local: speech error $error, using Gemini")
                        events.unavailable()
                    }
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {
            Diag.i("local: ready")
            events.ready()
        }

        override fun onBeginningOfSpeech() {
            Diag.i("local: speech started")
            events.speechStarted()
        }

        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
