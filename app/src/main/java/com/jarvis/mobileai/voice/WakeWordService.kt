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
 * Android 14+ উপযোগী Foreground Service:
 * - ব্যাকগ্রাউন্ডে একটানা কমান্ড শোনে
 * - "ফিরে এসো" বললে MainActivity সামনে আনে
 * - "বন্ধ হয়ে যাও" বললে সার্ভিস ও অ্যাপ শাটডাউন করে
 */
class WakeWordService : Service() {

    companion object {
        const val EXTRA_SPOKEN_COMMAND = "extra_spoken_command"
        const val EXTRA_EVENT_ID = "extra_event_id"

        const val ACTION_VOICE_COMMAND = "com.jarvis.mobileai.VOICE_COMMAND"
        const val ACTION_SHUTDOWN_JARVIS = "com.jarvis.mobileai.SHUTDOWN_JARVIS"
        const val EXTRA_COMMAND_TEXT = "command_text"

        private const val CHANNEL_ID = "jarvis_wake_channel"
        private const val NOTIF_ID = 1001
        private const val SHUTDOWN_REQ_CODE = 1002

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
        // নোটিফিকেশনের "বন্ধ করুন" বাটন বা অন্য কোথাও থেকে শাটডাউন সিগন্যাল এলে
        if (intent?.action == ACTION_SHUTDOWN_JARVIS) {
            shutdownJarvisCompletely()
            return START_NOT_STICKY
        }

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

        if (!isRunning || !shouldListen) {
            isRunning = true
            shouldListen = true
            startWakeCycle()
        }

        // START_NOT_STICKY দেওয়ায় "বন্ধ হয়ে যাও" বললে Android নিজে থেকে আর চালু করবে না
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        shouldListen = false
        isRunning = false
        cleanupRecognizer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startWakeCycle() {
        if (!shouldListen || !SpeechRecognizer.isRecognitionAvailable(this)) return

        cleanupRecognizer()

        try {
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
                        if (!shouldListen) return

                        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS &&
                            !PermissionHelper.hasAudioPermission(this@WakeWordService)
                        ) {
                            shutdownJarvisCompletely()
                            return
                        }

                        // মাইক্রোফোন ব্যস্ত থাকলে একটু বেশি সময় অপেক্ষা করে আবার চালু হবে
                        val delay = if (
                            error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            error == SpeechRecognizer.ERROR_AUDIO
                        ) {
                            2000L
                        } else {
                            1000L
                        }
                        scheduleRestart(delay)
                    }

                    override fun onResults(results: Bundle?) {
                        if (!shouldListen) return

                        val allMatches = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            .orEmpty()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }

                        if (allMatches.isEmpty()) {
                            scheduleRestart(800L)
                            return
                        }

                        val primary = allMatches.first()
                        val lowerMatches = allMatches.map { it.lowercase() }

                        when {
                            // ১. সম্পূর্ণ শাটডাউন কমান্ড
                            isShutdownCommand(lowerMatches) -> {
                                shutdownJarvisCompletely()
                                return
                            }

                            // ২. ব্যাকগ্রাউন্ড থেকে অ্যাপ সামনে আনার কমান্ড
                            isComeBackCommand(lowerMatches) -> {
                                bringJarvisToFront()
                                scheduleRestart(2000L)
                                return
                            }

                            // ৩. পুরোনো "Hey JARVIS" ওয়েক-ওয়ার্ড সাপোর্ট
                            isWakeWordCommand(lowerMatches) -> {
                                openMainWithCommand(primary)
                                scheduleRestart(3000L)
                                return
                            }

                            // ৪. ব্যাকগ্রাউন্ডে যেকোনো সরাসরি কমান্ড (MainActivity-তে পাঠাবে)
                            else -> {
                                broadcastVoiceCommand(primary)
                                scheduleRestart(800L)
                            }
                        }
                    }
                })
            }

            val listenIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                // বাংলা ও ইংরেজি মিশ্রিত কমান্ড ভালোভাবে ধরার জন্য bn-IN
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-IN")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            recognizer?.startListening(listenIntent)
        } catch (_: Exception) {
            scheduleRestart(2000L)
        }
    }

    private fun isShutdownCommand(candidates: List<String>): Boolean {
        val keywords = listOf(
            "বন্ধ হয়ে যাও",
            "বন্ধ হয়ে যাও",
            "বন্ধ হও",
            "শাটডাউন",
            "শাট ডাউন",
            "পুরো বন্ধ",
            "চুপ করে যাও",
            "bondho hoye jao",
            "bondho hao",
            "shutdown",
            "shut down",
            "stop jarvis"
        )
        return candidates.any { text -> keywords.any { key -> text.contains(key) } }
    }

    private fun isComeBackCommand(candidates: List<String>): Boolean {
        val keywords = listOf(
            "ফিরে এসো",
            "ফিরে আসো",
            "ফিরে আয়",
            "ফিরে আয়",
            "সামনে এসো",
            "সামনে আসো",
            "fire esho",
            "fire aso",
            "come back",
            "back to jarvis"
        )
        return candidates.any { text -> keywords.any { key -> text.contains(key) } }
    }

    private fun isWakeWordCommand(candidates: List<String>): Boolean {
        val keywords = listOf("jarvis", "jervis", "জার্ভিস", "জারভিস")
        return candidates.any { text -> keywords.any { key -> text.contains(key) } }
    }

    private fun bringJarvisToFront() {
        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun openMainWithCommand(spoken: String) {
        try {
            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                putExtra(EXTRA_SPOKEN_COMMAND, spoken)
                putExtra(EXTRA_EVENT_ID, System.currentTimeMillis())
            }
            startActivity(openIntent)
        } catch (_: Exception) {
        }
    }

    private fun broadcastVoiceCommand(spoken: String) {
        val cmdIntent = Intent(ACTION_VOICE_COMMAND).apply {
            setPackage(packageName)
            putExtra(EXTRA_COMMAND_TEXT, spoken)
        }
        sendBroadcast(cmdIntent)
    }

    private fun shutdownJarvisCompletely() {
        shouldListen = false
        isRunning = false
        cleanupRecognizer()

        // MainActivity চালু থাকলে সেটাও বন্ধ হওয়ার সিগন্যাল পাঠাবে
        val shutdownIntent = Intent(ACTION_SHUTDOWN_JARVIS).apply {
            setPackage(packageName)
        }
        sendBroadcast(shutdownIntent)

        // নোটিফিকেশন মুছে সার্ভিস পুরোপুরি বন্ধ করা
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupRecognizer() {
        handler.removeCallbacksAndMessages(null)
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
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
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val shutdownIntent = Intent(this, WakeWordService::class.java).apply {
            action = ACTION_SHUTDOWN_JARVIS
        }
        val shutdownPending = PendingIntent.getService(
            this,
            SHUTDOWN_REQ_CODE,
            shutdownIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("JARVIS MOBILE AI চালু আছে")
            .setContentText("ফিরে আনতে বলুন 'ফিরে এসো' | বন্ধ করতে বলুন 'বন্ধ হয়ে যাও'")
            .setContentIntent(openPending)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "বন্ধ করুন",
                shutdownPending
            )
            .setOngoing(true)
            .build()
    }
}
