package com.jarvis.mobileai.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.jarvis.mobileai.R
import com.jarvis.mobileai.ui.MainActivity
import com.jarvis.mobileai.utils.PermissionHelper

/**
 * Official Android 14+ compliant Foreground Service that listens for "Hey JARVIS" hands-free
 * while respecting Android background microphone rules.
 */
class WakeWordService : Service() {

    companion object {
        const val EXTRA_SPOKEN_COMMAND = "extra_spoken_command"
        const val EXTRA_EVENT_ID = "extra_event_id"
        private const val CHANNEL_ID = "jarvis_wake_channel"
        private const val NOTIF_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var shouldListen = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!PermissionHelper.hasAudioPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), fgType)

        isRunning = true
        shouldListen = true
        startWakeCycle()
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        shouldListen = false
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startWakeCycle() {
        if (!shouldListen || !SpeechRecognizer.isRecognitionAvailable(this)) return

        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onError(error: Int) {
                    scheduleRestart(1200)
                }

                override fun onResults(results: Bundle?) {
                    val spoken = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        ?: ""
                    val lower = spoken.lowercase()

                    if (lower.contains("jarvis") || lower.contains("জার্ভিস")) {
                        val openIntent = Intent(this@WakeWordService, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra(EXTRA_SPOKEN_COMMAND, spoken)
                            putExtra(EXTRA_EVENT_ID, System.currentTimeMillis())
                        }
                        startActivity(openIntent)
                        scheduleRestart(3500)
                    } else {
                        scheduleRestart(800)
                    }
                }
            })
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        recognizer?.startListening(intent)
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!shouldListen) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ startWakeCycle() }, delayMs)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JARVIS Always-Ready Voice Listener",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openPending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("JARVIS MOBILE AI Active")
            .setContentText("Listening for 'Hey JARVIS'...")
            .setContentIntent(openPending)
            .setOngoing(true)
            .build()
    }
}
