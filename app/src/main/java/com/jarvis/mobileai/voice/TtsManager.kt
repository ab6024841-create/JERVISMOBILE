package com.jarvis.mobileai.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

class TtsManager(context: Context) : TextToSpeech.OnInitListener {

    private val tts = TextToSpeech(context.applicationContext, this)
    private var isReady = false
    private val pendingCallbacks = mutableMapOf<String, () -> Unit>()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isReady = true
            tts.setSpeechRate(1.05f)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { pendingCallbacks.remove(it)?.invoke() }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    utteranceId?.let { pendingCallbacks.remove(it)?.invoke() }
                }
            })
        }
    }

    fun speak(text: String, onComplete: (() -> Unit)? = null) {
        if (!isReady) {
            onComplete?.invoke()
            return
        }

        val hasBengaliScript = text.any { it in '\u0980'..'\u09FF' }
        val locale = if (hasBengaliScript) {
            Locale.forLanguageTag("bn-IN")
        } else {
            Locale.forLanguageTag("en-IN")
        }
        val langResult = tts.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.language = Locale.US
        }

        val utteranceId = UUID.randomUUID().toString()
        if (onComplete != null) {
            pendingCallbacks[utteranceId] = onComplete
        }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    fun stop() {
        tts.stop()
        pendingCallbacks.clear()
    }

    fun shutdown() {
        tts.stop()
        tts.shutdown()
    }
}
