package com.iris.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Listens, then speaks. What to do with the words is decided by [onHeard]. */
class Iri(
    private val activity: Activity,
    private val face: IriView,
    private val show: (String) -> Unit,
    private val onHeard: (String) -> Unit,
    private val fallback: () -> Unit
) {
    private var recognizer: SpeechRecognizer? = null
    private var ready = false
    private lateinit var voice: TextToSpeech
    private var waiting: String? = null
    @Volatile private var closed = false

    val isBusy: Boolean
        get() = face.state != IriView.State.IDLE

    init {
        voice = TextToSpeech(activity) { status ->
            if (status == TextToSpeech.SUCCESS && !closed) {
                voice.language = Locale.US
                ready = true
                waiting?.let { say(it) }
                waiting = null
            }
        }
        voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = set(IriView.State.SPEAKING)
<<<<<<< HEAD
            override fun onDone(id: String?) {
                set(IriView.State.IDLE)
                if (id != null && id == askedId) {
                    askedId = null
                    activity.runOnUiThread {
                        if (!closed && activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED) listen()
                    }
                }
            }
=======
            override fun onDone(id: String?) = set(IriView.State.IDLE)
>>>>>>> origin/main
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = set(IriView.State.IDLE)
        })
    }

    private fun set(s: IriView.State) = activity.runOnUiThread { if (!closed) face.state = s }

    fun listen() {
        if (closed) return
        voice.stop()
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            fallback()
            return
        }
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(activity)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {
                if (closed) return
                face.state = IriView.State.LISTENING
                show("Iri is listening...")
            }

            override fun onRmsChanged(db: Float) {
                if (closed) return
                face.level = (db / 10f).coerceIn(0f, 1f)
            }

            override fun onEndOfSpeech() {
                if (closed) return
                face.state = IriView.State.THINKING
            }

            override fun onResults(results: Bundle?) {
                if (closed) return
                val said = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (said == null) onError(SpeechRecognizer.ERROR_NO_MATCH) else onHeard(said)
            }

            override fun onError(error: Int) {
                if (closed) return
                face.state = IriView.State.IDLE
                // 6 and 7 mean silence or unclear speech; others mean the service failed
                if (error == 6 || error == 7) show("I didn't catch that. Tap me and try again.")
                else {
                    show("Voice error $error, opening the phone's voice input")
                    fallback()
                }
            }

            override fun onBeginningOfSpeech() {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onPartialResults(partial: Bundle?) {}
            override fun onEvent(type: Int, params: Bundle?) {}
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
        )
    }

    fun say(text: String) {
        if (closed) return
        show("Iri: $text")
        face.state = IriView.State.IDLE
        if (ready) voice.speak(text, TextToSpeech.QUEUE_FLUSH, null, "iri")
        else waiting = text
    }

<<<<<<< HEAD
    private var askId = 0
    private var askedId: String? = null

    /** Says [text], then opens the microphone as soon as the speech has finished. */
    fun ask(text: String) {
        if (closed) return
        show("Iri: $text")
        face.state = IriView.State.IDLE
        val id = "ask${++askId}"
        askedId = id
        if (!ready) { waiting = text; return }
        voice.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }

=======
>>>>>>> origin/main
    fun noteQuietly(text: String) {
        if (closed) return
        show("Iri: $text")
    }

    fun close() {
        closed = true
        recognizer?.destroy()
        voice.shutdown()
    }
}
