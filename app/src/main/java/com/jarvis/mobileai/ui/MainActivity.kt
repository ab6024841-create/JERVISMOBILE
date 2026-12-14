package com.jarvis.mobileai.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.jarvis.mobileai.R
import com.jarvis.mobileai.brain.CommandParser
import com.jarvis.mobileai.brain.MultiStepQueue
import com.jarvis.mobileai.brain.SafetyGatekeeper
import com.jarvis.mobileai.databinding.ActivityMainBinding
import com.jarvis.mobileai.utils.NetworkChecker
import com.jarvis.mobileai.utils.PermissionHelper
import com.jarvis.mobileai.voice.SpeechManager
import com.jarvis.mobileai.voice.TtsManager
import com.jarvis.mobileai.voice.WakeWordService

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var ttsManager: TtsManager
    private lateinit var speechManager: SpeechManager
    private lateinit var multiStepQueue: MultiStepQueue
    private val safetyGatekeeper = SafetyGatekeeper()

    private var isBengaliMode = true
    private var batteryLevel = -1
    private var isSyncingSwitch = false
    private var lastHandledWakeEventId = -1L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            batteryLevel = if (level >= 0) (level * 100) / scale else -1
            refreshDashboard()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initEngines()
        initUiListeners()
        refreshDashboard()
        handleIntentWakeCommand(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentWakeCommand(intent)
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isSyncingSwitch = true
        binding.switchWakeWord.isChecked = WakeWordService.isRunning
        isSyncingSwitch = false
        refreshDashboard()
    }

    override fun onPause() {
        super.onPause()
        runCatching { unregisterReceiver(batteryReceiver) }
    }

    override fun onDestroy() {
        super.onDestroy()
        speechManager.stopListening()
        ttsManager.shutdown()
    }

    private fun initEngines() {
        ttsManager = TtsManager(this)

        speechManager = SpeechManager(
            context = this,
            onListeningStarted = {
                setHudStatus(JarvisHudView.HudState.LISTENING, "LISTENING...")
            },
            onRmsChanged = { rms ->
                binding.jarvisHudView.updateAudioLevel(rms)
            },
            onPartialResult = { partial ->
                binding.tvTranscript.text = partial
            },
            onFinalResult = { spokenText ->
                binding.tvTranscript.text = spokenText
                processVoiceInput(spokenText)
            },
            onError = { errMsg ->
                appendLog("! $errMsg")
                setHudStatus(JarvisHudView.HudState.ERROR, "IDLE (RETRY)")
            }
        )

        multiStepQueue = MultiStepQueue(
            context = this,
            scope = lifecycleScope,
            safetyGatekeeper = safetyGatekeeper,
            onLog = { line -> appendLog(line) },
            onSpeak = { message, onDone -> ttsManager.speak(message, onDone) },
            onNeedConfirmation = { confirmPrompt ->
                setHudStatus(JarvisHudView.HudState.AWAITING_CONFIRMATION, "AWAITING CONFIRMATION")
                ttsManager.speak(confirmPrompt) {
                    runOnUiThread {
                        speechManager.startListening()
                    }
                }
            },
            onQueueFinished = { success ->
                if (success) {
                    setHudStatus(JarvisHudView.HudState.COMPLETED, "COMPLETED")
                } else {
                    setHudStatus(JarvisHudView.HudState.ERROR, "ATTENTION NEEDED")
                }
            }
        )
    }

    private fun initUiListeners() {
        binding.btnMic.setOnClickListener {
            if (!PermissionHelper.hasAudioPermission(this)) {
                startActivity(Intent(this, PermissionSetupActivity::class.java))
                return@setOnClickListener
            }
            ttsManager.stop()
            speechManager.startListening()
        }

        binding.btnLanguage.setOnClickListener {
            isBengaliMode = !isBengaliMode
            speechManager.languageTag = if (isBengaliMode) "bn-IN" else "en-IN"
            binding.btnLanguage.text = getString(
                if (isBengaliMode) R.string.lang_bengali else R.string.lang_english
            )
            appendLog("> Voice language set to ${speechManager.languageTag}")
        }

        binding.btnPermissions.setOnClickListener {
            startActivity(Intent(this, PermissionSetupActivity::class.java))
        }

        binding.btnOfflineInfo.setOnClickListener {
            showOfflineCapabilitiesDialog()
        }

        binding.switchWakeWord.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingSwitch) return@setOnCheckedChangeListener
            if (isChecked) {
                if (!PermissionHelper.hasAudioPermission(this)) {
                    isSyncingSwitch = true
                    binding.switchWakeWord.isChecked = false
                    isSyncingSwitch = false
                    startActivity(Intent(this, PermissionSetupActivity::class.java))
                    return@setOnCheckedChangeListener
                }
                val serviceIntent = Intent(this, WakeWordService::class.java)
                ContextCompat.startForegroundService(this, serviceIntent)
                appendLog("> Wake Word Service started ('Hey JARVIS').")
            } else {
                stopService(Intent(this, WakeWordService::class.java))
                appendLog("> Wake Word Service stopped.")
            }
        }
    }

    private fun handleIntentWakeCommand(incomingIntent: Intent?) {
        val spoken = incomingIntent?.getStringExtra(WakeWordService.EXTRA_SPOKEN_COMMAND) ?: return
        val eventId = incomingIntent.getLongExtra(WakeWordService.EXTRA_EVENT_ID, -1L)
        if (eventId != -1L && eventId == lastHandledWakeEventId) return
        lastHandledWakeEventId = eventId

        binding.tvTranscript.text = spoken
        val actions = CommandParser.parseMultiStep(spoken)
        if (actions.isEmpty()) {
            ttsManager.speak("হ্যাঁ, বলুন।") {
                runOnUiThread { speechManager.startListening() }
            }
        } else {
            processVoiceInput(spoken)
        }
    }

    private fun processVoiceInput(spokenText: String) {
        if (safetyGatekeeper.hasPendingConfirmation()) {
            val decision = safetyGatekeeper.handleVoiceReply(spokenText)
            if (decision == null) {
                ttsManager.speak("স্পষ্ট বোঝা যায়নি। হ্যাঁ অথবা না বলুন।") {
                    runOnUiThread { speechManager.startListening() }
                }
            }
            return
        }

        setHudStatus(JarvisHudView.HudState.PROCESSING, "PROCESSING...")
        appendLog("• Heard: \"$spokenText\"")
        val actions = CommandParser.parseMultiStep(spokenText)

        setHudStatus(JarvisHudView.HudState.EXECUTING, "EXECUTING...")
        multiStepQueue.execute(actions)
    }

    private fun setHudStatus(state: JarvisHudView.HudState, label: String) {
        binding.jarvisHudView.setState(state)
        binding.tvStatus.text = "STATUS: $label"
    }

    private fun refreshDashboard() {
        val net = if (NetworkChecker.isOnline(this)) "ONLINE" else "OFFLINE"
        val bat = if (batteryLevel >= 0) "$batteryLevel%" else "--%"
        val auto = if (PermissionHelper.isAccessibilityEnabled(this)) "ON" else "OFF"
        binding.tvSystemStats.text = "NET: $net | BAT: $bat | AUTO: $auto"
    }

    private fun appendLog(line: String) {
        binding.tvActionLog.append("\n$line")
        binding.scrollLog.post {
            binding.scrollLog.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun showOfflineCapabilitiesDialog() {
        val online = NetworkChecker.isOnline(this)
        val statusHeader = if (online) "বর্তমান অবস্থা: ONLINE" else "বর্তমান অবস্থা: OFFLINE"
        val body = """
            $statusHeader

            ✓ ইন্টারনেট ছাড়া চলবে (Offline):
            • Installed Apps খোলা (Camera, Calculator, Settings ইত্যাদি)
            • Contacts খোঁজা ও কনফার্মেশনসহ কল করা
            • Calculator-এ হিসাব করা
            • Flashlight অন/অফ ও Volume কন্ট্রোল
            • Home, Back, Recent Apps নেভিগেশন
            • Wi-Fi ও Bluetooth সেটিংস প্যানেল

            ✗ ইন্টারনেট লাগবে (Online Only):
            • YouTube সার্চ ও ভিডিও চালানো
            • Google Search ও ছবি সার্চ
            • Weather, Gold Rate ও Cricket News
            • Google Maps নেভিগেশন
        """.trimIndent()

        AlertDialog.Builder(this)
            .setTitle("Offline vs Online Capabilities")
            .setMessage(body)
            .setPositiveButton("ঠিক আছে", null)
            .show()
    }
}
