package com.jarvis.mobileai.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.provider.Settings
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

    private var isBatteryReceiverRegistered = false
    private var isBackgroundReceiverRegistered = false
    private var isShuttingDown = false
    private var isTtsShutDown = false
    private var isWakeStartRequested = false
    private var overlayDialogShown = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            batteryLevel = if (level >= 0) (level * 100) / scale else -1
            refreshDashboard()
        }
    }

    // ব্যাকগ্রাউন্ড সার্ভিস থেকে আসা সরাসরি ভয়েস কমান্ড ও শাটডাউন সিগন্যাল রিসিভার
    private val jarvisBackgroundReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                WakeWordService.ACTION_VOICE_COMMAND -> {
                    val command = intent
                        .getStringExtra(WakeWordService.EXTRA_COMMAND_TEXT)
                        ?.trim()
                        .orEmpty()
                    if (command.isNotEmpty() && !isShuttingDown && !isFinishing && !isDestroyed) {
                        runOnUiThread {
                            binding.tvTranscript.text = command
                            processVoiceCandidates(listOf(command))
                        }
                    }
                }

                WakeWordService.ACTION_SHUTDOWN_JARVIS -> {
                    runOnUiThread {
                        performCompleteShutdown(stopServiceToo = false)
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initEngines()
        initUiListeners()
        registerBackgroundReceiver()
        refreshDashboard()

        // মাইক্রোফোন পারমিশন থাকলে অ্যাপ খোলার সাথে সাথেই ব্যাকগ্রাউন্ড সার্ভিস চালু রাখা
        if (PermissionHelper.hasAudioPermission(this) && !WakeWordService.isRunning) {
            startWakeWordService(promptOverlayIfMissing = true)
        } else if (WakeWordService.isRunning && !Settings.canDrawOverlays(this)) {
            overlayDialogShown = true
            showOverlayPermissionDialog()
        }

        handleIntentWakeCommand(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentWakeCommand(intent)
    }

    override fun onResume() {
        super.onResume()
        if (!isBatteryReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isBatteryReceiverRegistered = true
        }

        if (WakeWordService.isRunning) {
            isWakeStartRequested = false
        }

        isSyncingSwitch = true
        binding.switchWakeWord.isChecked = WakeWordService.isRunning || isWakeStartRequested
        isSyncingSwitch = false
        refreshDashboard()
    }

    override fun onPause() {
        super.onPause()
        if (isBatteryReceiverRegistered) {
            runCatching { unregisterReceiver(batteryReceiver) }
            isBatteryReceiverRegistered = false
        }
    }

    override fun onDestroy() {
        if (isBackgroundReceiverRegistered) {
            runCatching { unregisterReceiver(jarvisBackgroundReceiver) }
            isBackgroundReceiverRegistered = false
        }
        runCatching { speechManager.stopListening() }
        safeShutdownTts()
        super.onDestroy()
    }

    private fun registerBackgroundReceiver() {
        if (isBackgroundReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WakeWordService.ACTION_VOICE_COMMAND)
            addAction(WakeWordService.ACTION_SHUTDOWN_JARVIS)
        }
        ContextCompat.registerReceiver(
            this,
            jarvisBackgroundReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isBackgroundReceiverRegistered = true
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
            onSpeak = { message, onDone ->
                if (!isShuttingDown && !isTtsShutDown) {
                    ttsManager.speak(message, onDone)
                }
            },
            onNeedConfirmation = { confirmPrompt ->
                setHudStatus(JarvisHudView.HudState.AWAITING_CONFIRMATION, "AWAITING CONFIRMATION")
                // ব্যাকগ্রাউন্ডে থাকলে কনফার্মেশনের জন্য JARVIS স্ক্রিন সামনে নিয়ে আসা
                bringJarvisToFrontIfAllowed()
                if (!isShuttingDown && !isTtsShutDown) {
                    ttsManager.speak(confirmPrompt) {
                        runOnUiThread {
                            if (
                                !isShuttingDown &&
                                !isFinishing &&
                                !isDestroyed &&
                                !WakeWordService.isRunning
                            ) {
                                speechManager.startListening()
                            }
                        }
                    }
                }
            },
            onQueueFinished = { success ->
                if (isShuttingDown) return@MultiStepQueue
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
            if (!isTtsShutDown) {
                ttsManager.stop()
            }
            // ব্যাকগ্রাউন্ড সার্ভিস চালু থাকলে দ্বিতীয় মাইক্রোফোন খুলে সংঘাত না করা
            if (WakeWordService.isRunning) {
                setHudStatus(JarvisHudView.HudState.LISTENING, "BACKGROUND LISTENING...")
                appendLog("• ব্যাকগ্রাউন্ড ভয়েস সার্ভিস চালু আছে — সরাসরি কথা বলুন।")
                return@setOnClickListener
            }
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
                startWakeWordService(promptOverlayIfMissing = true)
            } else {
                isWakeStartRequested = false
                runCatching { stopService(Intent(this, WakeWordService::class.java)) }
                appendLog("> ব্যাকগ্রাউন্ড ভয়েস সার্ভিস বন্ধ করা হয়েছে।")
            }
        }
    }

    private fun startWakeWordService(promptOverlayIfMissing: Boolean) {
        if (!PermissionHelper.hasAudioPermission(this)) {
            isWakeStartRequested = false
            isSyncingSwitch = true
            binding.switchWakeWord.isChecked = false
            isSyncingSwitch = false
            startActivity(Intent(this, PermissionSetupActivity::class.java))
            return
        }

        val serviceIntent = Intent(this, WakeWordService::class.java)
        val started = runCatching {
            ContextCompat.startForegroundService(this, serviceIntent)
        }.isSuccess

        if (started) {
            isWakeStartRequested = true
            isSyncingSwitch = true
            binding.switchWakeWord.isChecked = true
            isSyncingSwitch = false
            appendLog("> ব্যাকগ্রাউন্ড ভয়েস সার্ভিস চালু হয়েছে ('ফিরে এসো' / 'বন্ধ হয়ে যাও')।")

            if (promptOverlayIfMissing && !Settings.canDrawOverlays(this) && !overlayDialogShown) {
                overlayDialogShown = true
                showOverlayPermissionDialog()
            }
        } else {
            isWakeStartRequested = false
            isSyncingSwitch = true
            binding.switchWakeWord.isChecked = false
            isSyncingSwitch = false
            appendLog("! ব্যাকগ্রাউন্ড সার্ভিস চালু করা যায়নি। Battery ও Microphone পারমিশন দেখুন।")
        }
    }

    private fun showOverlayPermissionDialog() {
        AlertDialog.Builder(this)
            .setTitle("ফিরে এসো পারমিশন দরকার")
            .setMessage(
                "অন্য অ্যাপে থাকা অবস্থায় 'ফিরে এসো' বললে JARVIS-কে আবার সামনে আনার জন্য 'Display over other apps' পারমিশনটি Allow করে দিন।"
            )
            .setPositiveButton("অন করুন") { _, _ ->
                runCatching {
                    val overlayIntent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(overlayIntent)
                }
            }
            .setNegativeButton("পরে করব", null)
            .show()
    }

    private fun bringJarvisToFrontIfAllowed() {
        if (!Settings.canDrawOverlays(this)) return
        runCatching {
            val frontIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            startActivity(frontIntent)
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
            if (!isShuttingDown && !isTtsShutDown) {
                ttsManager.speak("হ্যাঁ, বলুন।") {
                    runOnUiThread {
                        if (
                            !isShuttingDown &&
                            !isFinishing &&
                            !isDestroyed &&
                            !WakeWordService.isRunning
                        ) {
                            speechManager.startListening()
                        }
                    }
                }
            }
        } else {
            processVoiceCandidates(listOf(spoken))
        }
    }

    private fun processVoiceCandidates(candidates: List<String>) {
        if (isShuttingDown) return
        val primaryText = candidates.firstOrNull()?.trim().orEmpty()
        if (primaryText.isEmpty()) return

        val lowerCandidates = candidates.map { it.lowercase() }

        // ১. এক কথায় পুরো শাটডাউন কমান্ড (ব্যাকগ্রাউন্ড সার্ভিস বন্ধ থাকলেও কাজ করবে)
        if (isShutdownPhrase(lowerCandidates)) {
            performCompleteShutdown(stopServiceToo = true)
            return
        }

        // ২. নিরাপত্তার কনফার্মেশন (হ্যাঁ / না) উত্তর যাচাই
        if (safetyGatekeeper.hasPendingConfirmation()) {
            val decision = safetyGatekeeper.handleVoiceReply(primaryText)
            if (decision == null && !isTtsShutDown) {
                ttsManager.speak("স্পষ্ট বোঝা যায়নি। হ্যাঁ অথবা না বলুন।") {
                    runOnUiThread {
                        if (
                            !isShuttingDown &&
                            !isFinishing &&
                            !isDestroyed &&
                            !WakeWordService.isRunning
                        ) {
                            speechManager.startListening()
                        }
                    }
                }
            }
            return
        }

        // ৩. অ্যাপ সামনে থাকা অবস্থায় 'ফিরে এসো' বললে অকারণে AI কল না করা
        if (isComeBackPhrase(lowerCandidates)) {
            appendLog("• JARVIS: আমি এখানেই আছি।")
            setHudStatus(JarvisHudView.HudState.COMPLETED, "READY")
            if (!isTtsShutDown) {
                ttsManager.speak("আমি এখানেই আছি।") {}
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
                if (isShuttingDown || isFinishing || isDestroyed) return@interpret

                if (result.error != null) {
                    appendLog("! AI: ${result.error}")
                    if (!isTtsShutDown) ttsManager.speak(result.reply) {}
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
                    if (!isTtsShutDown) ttsManager.speak(result.reply) {}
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

    private fun isShutdownPhrase(candidates: List<String>): Boolean {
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

    private fun isComeBackPhrase(candidates: List<String>): Boolean {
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

    private fun performCompleteShutdown(stopServiceToo: Boolean) {
        if (isShuttingDown) return
        isShuttingDown = true
        isWakeStartRequested = false

        runCatching { speechManager.stopListening() }
        safeShutdownTts()

        if (stopServiceToo) {
            runCatching { stopService(Intent(this, WakeWordService::class.java)) }
        }

        isSyncingSwitch = true
        binding.switchWakeWord.isChecked = false
        isSyncingSwitch = false

        binding.tvStatus.text = "STATUS: SHUTDOWN"
        if (!isFinishing && !isDestroyed) {
            finishAndRemoveTask()
        }
    }

    private fun safeShutdownTts() {
        if (!isTtsShutDown) {
            isTtsShutDown = true
            runCatching { ttsManager.stop() }
            runCatching { ttsManager.shutdown() }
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
