package com.jarvis.mobileai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import com.jarvis.mobileai.brain.GeminiBrain
import com.jarvis.mobileai.utils.NetworkChecker
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class TtsManager(private val context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val tts = TextToSpeech(appContext, this)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private var isReady = false
    private val pendingCallbacks = mutableMapOf<String, () -> Unit>()

    @Volatile
    private var currentAudioTrack: AudioTrack? = null
    private val requestCounter = AtomicLong(0L)

    companion object {
        private const val GEMINI_VOICE_NAME = "Charon"
        private const val GEMINI_TTS_MODEL = "gemini-2.5-flash-preview-tts"
        private const val SAMPLE_RATE = 24000

        private const val OFFLINE_PITCH = 0.78f
        private const val OFFLINE_SPEECH_RATE = 0.94f
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isReady = true
            tts.setPitch(OFFLINE_PITCH)
            tts.setSpeechRate(OFFLINE_SPEECH_RATE)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { id ->
                        mainHandler.post {
                            val cb = pendingCallbacks.remove(id)
                            WakeWordService.resumeAfterSpeaking(300L)
                            cb?.invoke()
                        }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    utteranceId?.let { id ->
                        mainHandler.post {
                            val cb = pendingCallbacks.remove(id)
                            WakeWordService.resumeAfterSpeaking(300L)
                            cb?.invoke()
                        }
                    }
                }
            })
        }
    }

    fun speak(text: String, onComplete: (() -> Unit)? = null) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            onComplete?.invoke()
            return
        }

        WakeWordService.pauseForSpeaking()
        stop(resumeMic = false)
        val reqId = requestCounter.incrementAndGet()

        val apiKey = GeminiBrain.getApiKey(appContext)
        val canUseOnlineVoice = NetworkChecker.isOnline(appContext) && apiKey.isNotBlank()

        if (canUseOnlineVoice) {
            executor.execute {
                val pcmBytes = fetchGeminiTtsPcm(apiKey, cleanText)
                if (reqId != requestCounter.get()) return@execute

                if (pcmBytes != null && pcmBytes.isNotEmpty()) {
                    playPcmAudio(pcmBytes, reqId, onComplete)
                } else {
                    mainHandler.post {
                        if (reqId == requestCounter.get()) {
                            speakOffline(cleanText, onComplete)
                        }
                    }
                }
            }
        } else {
            speakOffline(cleanText, onComplete)
        }
    }

    private fun fetchGeminiTtsPcm(apiKey: String, text: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            val endpoint =
                "https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_TTS_MODEL:generateContent?key=$apiKey"
            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 8000
                readTimeout = 15000
                doOutput = true
            }

            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray().put(
                                JSONObject().put(
                                    "text",
                                    "Speak in a calm, deep, futuristic AI assistant tone: $text"
                                )
                            )
                        )
                    )
                )
                put(
                    "generationConfig",
                    JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put(
                            "speechConfig",
                            JSONObject().put(
                                "voiceConfig",
                                JSONObject().put(
                                    "prebuiltVoiceConfig",
                                    JSONObject().put("voiceName", GEMINI_VOICE_NAME)
                                )
                            )
                        )
                    }
                )
            }

            connection.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
            }

            if (connection.responseCode !in 200..299) {
                return null
            }

            val responseText = BufferedReader(InputStreamReader(connection.inputStream)).use {
                it.readText()
            }
            val root = JSONObject(responseText)
            val base64Audio = root
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optJSONObject("inlineData")
                ?.optString("data")
                .orEmpty()

            if (base64Audio.isEmpty()) null else Base64.decode(base64Audio, Base64.DEFAULT)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun playPcmAudio(pcmBytes: ByteArray, reqId: Long, onComplete: (() -> Unit)?) {
        var track: AudioTrack? = null
        try {
            val minBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = maxOf(minBuffer, pcmBytes.size)

            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            currentAudioTrack = track
            track.write(pcmBytes, 0, pcmBytes.size)
            track.play()

            val durationMs = ((pcmBytes.size / 2L) * 1000L) / SAMPLE_RATE
            mainHandler.postDelayed({
                if (reqId == requestCounter.get()) {
                    releaseAudioTrack()
                    WakeWordService.resumeAfterSpeaking(300L)
                    onComplete?.invoke()
                }
            }, durationMs + 250L)
        } catch (_: Exception) {
            releaseAudioTrack()
            mainHandler.post {
                if (reqId == requestCounter.get()) {
                    WakeWordService.resumeAfterSpeaking(300L)
                    onComplete?.invoke()
                }
            }
        }
    }

    private fun speakOffline(text: String, onComplete: (() -> Unit)?) {
        if (!isReady) {
            WakeWordService.resumeAfterSpeaking(300L)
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

        tts.setPitch(OFFLINE_PITCH)
        tts.setSpeechRate(OFFLINE_SPEECH_RATE)

        val utteranceId = UUID.randomUUID().toString()
        if (onComplete != null) {
            pendingCallbacks[utteranceId] = onComplete
        }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    private fun releaseAudioTrack() {
        try {
            currentAudioTrack?.stop()
            currentAudioTrack?.release()
        } catch (_: Exception) {
        }
        currentAudioTrack = null
    }

    fun stop(resumeMic: Boolean = true) {
        requestCounter.incrementAndGet()
        releaseAudioTrack()
        try {
            tts.stop()
        } catch (_: Exception) {
        }
        pendingCallbacks.clear()
        if (resumeMic) {
            WakeWordService.resumeAfterSpeaking(300L)
        }
    }

    fun shutdown() {
        stop(resumeMic = false)
        executor.shutdownNow()
        try {
            tts.shutdown()
        } catch (_: Exception) {
        }
    }
}
