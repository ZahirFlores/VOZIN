package com.equipo4.guantetraductor

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Micrófono: escucha lo que dice la otra persona y lo manda a onText.
 * Vive dentro del servicio, así sigue escuchando aunque la app esté en segundo plano.
 * Debe usarse siempre desde el hilo principal.
 */
class VoiceInput(private val ctx: Context, private val onText: (String) -> Unit) {
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var wanted = false
    private var errors = 0

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(ctx)

    fun start() {
        wanted = true
        errors = 0
        listen()
    }

    fun stop() {
        wanted = false
        handler.removeCallbacksAndMessages(null)
        GloveState.partial.value = ""
        recognizer?.destroy()
        recognizer = null
    }

    private fun listen() {
        if (!wanted) return
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(ctx)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                // Mientras el teléfono habla, no se muestra lo que "escucha" (sería su propia voz)
                if (GloveState.speaking.value) return
                GloveState.partial.value = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull() ?: ""
            }

            override fun onResults(results: Bundle?) {
                errors = 0
                GloveState.partial.value = ""
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) onText(t)
                restart()
            }

            override fun onError(error: Int) {
                GloveState.partial.value = ""
                // 6 = sin voz, 7 = sin coincidencia: es normal, se vuelve a escuchar
                if (error != SpeechRecognizer.ERROR_NO_MATCH &&
                    error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                ) {
                    errors++
                    GloveState.log("Error de reconocimiento de voz: $error")
                }
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || errors >= 5) {
                    wanted = false
                    GloveState.listening.value = false
                    return
                }
                restart()
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        r.startListening(intent)
    }

    private fun restart() {
        if (wanted) handler.postDelayed({ listen() }, 400)
    }
}
