package com.jarvis.mobileai.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.jarvis.mobileai.R
import com.jarvis.mobileai.brain.CommandParser
import com.jarvis.mobileai.brain.GeminiBrain
import com.jarvis.mobileai.brain.JarvisAction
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
                processVoiceCandidates(listOf(spokenText))
            },
            onError = { errMsg ->
                appendLog("! $errMsg")
                setHudStatus(JarvisHudView.HudState.ERROR, "IDLE (RETRY)")
            },
            onFinalCandidates = { candidates ->
                binding.tvTranscript.text = candidates.first()
                processVoiceCandidates(candidates)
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
            processVoiceCandidates(listOf(spoken))
        }
    }

    private fun processVoiceCandidates(candidates: List<String>) {
        val primaryText = candidates.firstOrNull()?.trim().orEmpty()
        if (primaryText.isEmpty()) return

        if (safetyGatekeeper.hasPendingConfirmation()) {
            val decision = safetyGatekeeper.handleVoiceReply(primaryText)
            if (decision == null) {
                ttsManager.speak("স্পষ্ট বোঝা যায়নি। হ্যাঁ অথবা না বলুন।") {
                    runOnUiThread { speechManager.startListening() }
                }
            }
            return
        }

        setHudStatus(JarvisHudView.HudState.PROCESSING, "PROCESSING...")
        if (candidates.size > 1) {
            appendLog("• Heard: \"$primaryText\" (+${candidates.size - 1} alt)")
        } else {
            appendLog("• Heard: \"$primaryText\"")
        }

        // Layers 1 & 2: Multi-Hypothesis + Offline Fuzzy/Phonetic Parser
        val actions = CommandParser.parseBestCandidate(candidates)
        val allUnknown = actions.isEmpty() || actions.all { it is JarvisAction.Unknown }

        if (!allUnknown) {
            setHudStatus(JarvisHudView.HudState.EXECUTING, "EXECUTING...")
            multiStepQueue.execute(actions)
            return
        }

        // Layer 3: Gemini AI Cloud Brain fallback when offline parser cannot understand
        val aiReady = GeminiBrain.hasApiKey(this) && GeminiBrain.getModelName(this).isNotEmpty()
        if (NetworkChecker.isOnline(this) && aiReady) {
            appendLog("• Asking Gemini AI...")
            setHudStatus(JarvisHudView.HudState.PROCESSING, "AI THINKING...")
            GeminiBrain.interpret(this, primaryText) { result ->
                if (isFinishing || isDestroyed) return@interpret

                if (result.error != null) {
                    appendLog("! AI: ${result.error}")
                    ttsManager.speak(result.reply) {}
                    setHudStatus(JarvisHudView.HudState.ERROR, "AI ERROR")
                    return@interpret
                }

                val aiAction = result.action
                if (aiAction != null) {
                    appendLog("• AI understood → ${aiAction::class.simpleName}")
                    if (result.reply.isNotEmpty()) {
                        appendLog("• JARVIS: ${result.reply}")
                    }
                    setHudStatus(JarvisHudView.HudState.EXECUTING, "EXECUTING...")
                    multiStepQueue.execute(listOf(aiAction))
                } else {
                    appendLog("• JARVIS: ${result.reply}")
                    setHudStatus(JarvisHudView.HudState.COMPLETED, "AI REPLIED")
                    ttsManager.speak(result.reply) {}
                }
            }
        } else {
            if (!aiReady) {
                appendLog("• Tip: Offline Info → AI Settings-এ Gemini Key ও Model সেট করুন।")
            }
            setHudStatus(JarvisHudView.HudState.EXECUTING, "EXECUTING...")
            multiStepQueue.execute(actions)
        }
    }

    private fun setHudStatus(state: JarvisHudView.HudState, label: String) {
        binding.jarvisHudView.setState(state)
        binding.tvStatus.text = "STATUS: $label"
    }

    private fun refreshDashboard() {
        val net = if (NetworkChecker.isOnline(this)) "ONLINE" else "OFFLINE"
        val bat = if (batteryLevel >= 0) "$batteryLevel%" else "--%"
        val auto = if (PermissionHelper.isAccessibilityEnabled(this)) "ON" else "OFF"
        val ai = if (GeminiBrain.hasApiKey(this) && GeminiBrain.getModelName(this).isNotEmpty()) "ON" else "OFF"
        binding.tvSystemStats.text = "NET: $net | BAT: $bat | AUTO: $auto | AI: $ai"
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
        val aiStatus = if (GeminiBrain.hasApiKey(this) && GeminiBrain.getModelName(this).isNotEmpty()) {
            "AI ব্রেন (Gemini): চালু (${GeminiBrain.getModelName(this)})"
        } else {
            "AI ব্রেন (Gemini): সেট করা হয়নি (নিচের AI Settings বাটন চাপুন)"
        }

        val body = """
            $statusHeader
            $aiStatus

            ✓ ইন্টারনেট ছাড়া চলবে (Offline):
            • ৫টি স্পিচ অনুমান ও বানান-সংশোধন (Fuzzy AI)
            • Installed Apps খোলা (Camera, Calculator, Settings ইত্যাদি)
            • Contacts খোঁজা ও কনফার্মেশনসহ কল করা
            • Calculator-এ হিসাব করা
            • Flashlight অন/অফ ও Volume কন্ট্রোল
            • Home, Back, Recent Apps নেভিগেশন
            • Wi-Fi ও Bluetooth সেটিংস প্যানেল

            ✗ ইন্টারনেট লাগবে (Online Only):
            • Gemini AI ব্রেন (জটিল কমান্ড ও সাধারণ প্রশ্নোত্তর)
            • YouTube সার্চ ও ভিডিও চালানো
            • Google Search ও ছবি সার্চ
            • Weather, Gold Rate ও Cricket News
            • Google Maps নেভিগেশন
        """.trimIndent()

        AlertDialog.Builder(this)
            .setTitle("Offline vs Online & AI Settings")
            .setMessage(body)
            .setPositiveButton("ঠিক আছে", null)
            .setNeutralButton("AI Settings") { _, _ ->
                showGeminiSettingsDialog()
            }
            .show()
    }

    private fun showGeminiSettingsDialog() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val gap = (12 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, gap, pad, gap)
        }

        val keyLabel = TextView(this).apply {
            text = "Gemini API Key (Google AI Studio থেকে নিন):"
        }
        val keyInput = EditText(this).apply {
            hint = "আপনার API Key পেস্ট করুন"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(GeminiBrain.getApiKey(this@MainActivity))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val modelLabel = TextView(this).apply {
            text = "Model Name (AI Studio-তে চালু একটি Flash মডেলের নাম):"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
        }
        val modelInput = EditText(this).apply {
            hint = "AI Studio থেকে সঠিক মডেল আইডি বসান"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(GeminiBrain.getModelName(this@MainActivity))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val noteLabel = TextView(this).apply {
            text = "সুরক্ষা: Key শুধু আপনার ফোনেই সেভ থাকবে, GitHub-এ যাবে না।"
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = gap
            }
        }

        container.addView(keyLabel)
        container.addView(keyInput)
        container.addView(modelLabel)
        container.addView(modelInput)
        container.addView(noteLabel)

        AlertDialog.Builder(this)
            .setTitle("Gemini AI Brain Settings")
            .setView(container)
            .setPositiveButton("সেভ করুন") { _, _ ->
                val newKey = keyInput.text.toString().trim()
                val newModel = modelInput.text.toString().trim()
                GeminiBrain.saveApiKey(this, newKey)
                GeminiBrain.saveModelName(this, newModel)
                refreshDashboard()
                if (newKey.isNotEmpty() && newModel.isNotEmpty()) {
                    appendLog("> Gemini AI ব্রেন সেভ হয়েছে ($newModel)।")
                } else {
                    appendLog("! API Key এবং Model Name দুটোই দিতে হবে।")
                }
            }
            .setNeutralButton("মুছে ফেলুন") { _, _ ->
                GeminiBrain.saveApiKey(this, "")
                GeminiBrain.saveModelName(this, "")
                refreshDashboard()
                appendLog("> Gemini AI সেটিংস মুছে ফেলা হয়েছে।")
            }
            .setNegativeButton("বাতিল", null)
            .show()
    }
}
