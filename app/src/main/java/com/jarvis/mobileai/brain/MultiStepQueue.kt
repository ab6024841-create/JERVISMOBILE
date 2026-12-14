package com.jarvis.mobileai.brain

import android.content.Context
import com.jarvis.mobileai.automation.AppLauncher
import com.jarvis.mobileai.automation.CalculatorAutomator
import com.jarvis.mobileai.automation.ContactsManager
import com.jarvis.mobileai.automation.IntentExecutor
import com.jarvis.mobileai.automation.JarvisAccessibilityService
import com.jarvis.mobileai.automation.SystemController
import com.jarvis.mobileai.utils.NetworkChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sequentially executes multi-step voice commands with offline checks
 * and mandatory SafetyGatekeeper confirmation for sensitive actions.
 */
class MultiStepQueue(
    private val context: Context,
    private val scope: CoroutineScope,
    private val safetyGatekeeper: SafetyGatekeeper,
    private val onLog: (String) -> Unit,
    private val onSpeak: (String, (() -> Unit)?) -> Unit,
    private val onNeedConfirmation: (String) -> Unit,
    private val onQueueFinished: (Boolean) -> Unit
) {
    private val appLauncher = AppLauncher(context)
    private val intentExecutor = IntentExecutor(context)
    private val systemController = SystemController(context)
    private val contactsManager = ContactsManager(context)
    private val calculatorAutomator = CalculatorAutomator(appLauncher)

    fun execute(actions: List<JarvisAction>) {
        if (actions.isEmpty()) {
            onSpeak("দুঃখিত, আমি কোনো কমান্ড বুঝতে পারিনি। আবার বলুন।", null)
            onQueueFinished(false)
            return
        }

        scope.launch(Dispatchers.Main) {
            var allSucceeded = true
            var awaitingUserApproval = false

            for ((index, action) in actions.withIndex()) {
                val stepNum = index + 1
                onLog("> Step $stepNum/${actions.size}: $action")

                if (action.requiresInternet && !NetworkChecker.isOnline(context)) {
                    val msg = "ইন্টারনেট সংযোগ নেই। এই কাজটি করতে ইন্টারনেট প্রয়োজন।"
                    onLog("! Offline blocked: $action")
                    onSpeak(msg, null)
                    allSucceeded = false
                    break
                }

                // Mandatory voice confirmation for sensitive actions (e.g., Calling)
                if (action is JarvisAction.CallContact) {
                    val match = withContext(Dispatchers.IO) {
                        contactsManager.findContact(action.contactName)
                    }
                    if (match == null) {
                        val msg = "${action.contactName} নামে কোনো কন্টাক্ট পাওয়া যায়নি।"
                        onLog("! Contact not found: ${action.contactName}")
                        onSpeak(msg, null)
                        allSucceeded = false
                        break
                    }

                    val confirmMsg = "আপনি কি ${match.name}-কে কল করতে চান? হ্যাঁ অথবা না বলুন।"
                    onLog("? Confirmation required: Call ${match.name} (${match.phoneNumber})")
                    safetyGatekeeper.requestConfirmation(
                        action = action,
                        promptMessage = confirmMsg,
                        onApproved = {
                            val called = contactsManager.placeCall(match.phoneNumber)
                            if (called) {
                                onLog("✓ Calling ${match.name}...")
                                onSpeak("${match.name}-কে কল করা হচ্ছে।", null)
                            } else {
                                onLog("! Call permission missing. Opened dialer instead.")
                                onSpeak("কল পারমিশন নেই, ডায়ালার খোলা হয়েছে।", null)
                            }
                            onQueueFinished(true)
                        },
                        onRejected = {
                            onLog("× Call cancelled by user.")
                            onSpeak("কল বাতিল করা হয়েছে।", null)
                            onQueueFinished(true)
                        }
                    )
                    awaitingUserApproval = true
                    onNeedConfirmation(confirmMsg)
                    break
                }

                val feedback = executeSafeAction(action)
                if (feedback.startsWith("ERROR:")) {
                    allSucceeded = false
                    val cleanErr = feedback.removePrefix("ERROR:").trim()
                    onLog("! $cleanErr")
                    onSpeak(cleanErr, null)
                    break
                } else {
                    onLog("✓ $feedback")
                    if (index == actions.lastIndex) {
                        onSpeak(feedback, null)
                    }
                }

                if (index < actions.lastIndex) {
                    delay(1400)
                }
            }

            if (!awaitingUserApproval) {
                onQueueFinished(allSucceeded)
            }
        }
    }

    private fun executeSafeAction(action: JarvisAction): String {
        return when (action) {
            is JarvisAction.OpenApp -> {
                val opened = appLauncher.openAppByName(action.appName)
                if (opened) "${action.appName} খোলা হয়েছে।"
                else "ERROR: ${action.appName} অ্যাপটি ফোনে খুঁজে পাওয়া যায়নি।"
            }

            is JarvisAction.YouTubeSearch -> {
                val accessibility = JarvisAccessibilityService.instance
                if (accessibility != null) {
                    appLauncher.openAppByName("YouTube")
                    accessibility.queueYouTubeSearch(action.query)
                    "YouTube-এ ${action.query} সার্চ করা হচ্ছে।"
                } else {
                    intentExecutor.searchYouTube(action.query)
                    "YouTube-এ ${action.query} সার্চ করা হয়েছে।"
                }
            }

            is JarvisAction.GoogleSearch -> {
                intentExecutor.searchGoogle(action.query, action.openInChrome)
                "Google-এ ${action.query} সার্চ করা হয়েছে।"
            }

            is JarvisAction.ImageSearch -> {
                intentExecutor.searchImages(action.query, action.openInChrome)
                "${action.query}-এর ছবি সার্চ করা হয়েছে।"
            }

            is JarvisAction.WeatherSearch -> {
                val query = if (action.location != null) "weather in ${action.location}" else "weather today"
                intentExecutor.searchGoogle(query, false)
                "আবহাওয়ার তথ্য দেখানো হচ্ছে।"
            }

            is JarvisAction.GoldRateSearch -> {
                intentExecutor.searchGoogle("today gold rate", false)
                "আজকের সোনার দাম দেখানো হচ্ছে।"
            }

            is JarvisAction.CricketNewsSearch -> {
                intentExecutor.searchGoogle("latest cricket news score", false)
                "ক্রিকেট নিউজ দেখানো হচ্ছে।"
            }

            is JarvisAction.MapsNavigation -> {
                intentExecutor.startNavigation(action.destination)
                "${action.destination}-এর নেভিগেশন শুরু হচ্ছে।"
            }

            is JarvisAction.Calculate -> {
                val result = calculatorAutomator.openAndCalculate(action.expression)
                if (result != null) {
                    "হিসাব সম্পন্ন হয়েছে। উত্তর হলো $result।"
                } else {
                    "ERROR: অঙ্কটি বুঝতে পারিনি। যেমন বলুন 250 multiplied by 40।"
                }
            }

            is JarvisAction.SystemNavigation -> {
                val service = JarvisAccessibilityService.instance
                if (service != null) {
                    service.performSystemNavigation(action.navType)
                    when (action.navType) {
                        NavType.HOME -> "হোম স্ক্রিনে যাওয়া হয়েছে।"
                        NavType.BACK -> "পিছনে যাওয়া হয়েছে।"
                        NavType.RECENTS -> "রিসেন্ট অ্যাপস খোলা হয়েছে।"
                    }
                } else {
                    "ERROR: এই কাজের জন্য Accessibility Service চালু করুন।"
                }
            }

            is JarvisAction.VolumeControl -> {
                systemController.adjustVolume(action.direction)
                when (action.direction) {
                    VolumeDirection.UP -> "ভলিউম বাড়ানো হয়েছে।"
                    VolumeDirection.DOWN -> "ভলিউম কমানো হয়েছে।"
                    VolumeDirection.MUTE -> "ভলিউম মিউট করা হয়েছে।"
                    VolumeDirection.MAX -> "ভলিউম সর্বোচ্চ করা হয়েছে।"
                }
            }

            is JarvisAction.FlashlightControl -> {
                val ok = systemController.setFlashlight(action.turnOn)
                if (ok) {
                    if (action.turnOn) "টর্চ চালু করা হয়েছে।" else "টর্চ বন্ধ করা হয়েছে।"
                } else {
                    "ERROR: এই ফোনে ফ্ল্যাশলাইট নিয়ন্ত্রণ করা যায়নি।"
                }
            }

            is JarvisAction.OpenConnectivityPanel -> {
                when (action.panelType) {
                    PanelType.WIFI -> {
                        systemController.openWifiPanel()
                        "Wi-Fi কন্ট্রোল প্যানেল খোলা হয়েছে।"
                    }
                    PanelType.BLUETOOTH -> {
                        systemController.openBluetoothSettings()
                        "Bluetooth সেটিংস খোলা হয়েছে।"
                    }
                }
            }

            is JarvisAction.CallContact -> "কনফার্মেশন অপেক্ষমাণ।"

            is JarvisAction.Unknown -> {
                "ERROR: '${action.rawText}' নির্দেশটি স্পষ্ট নয়। অনুগ্রহ করে আবার বলুন।"
            }
        }
    }
}
