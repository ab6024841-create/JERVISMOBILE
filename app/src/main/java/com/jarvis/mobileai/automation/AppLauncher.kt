package com.jarvis.mobileai.automation

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import android.provider.Settings
import java.text.Normalizer

class AppLauncher(private val context: Context) {

    private val rawAliasMap = mapOf(
        // YouTube & Google Core
        "ইউটিউব" to "youtube",
        "ক্রোম" to "chrome",
        "গুগল ক্রোম" to "chrome",
        "গুগল" to "google",
        "google" to "google",

        // Google Drive
        "ড্রাইভ" to "drive",
        "গুগল ড্রাইভ" to "drive",
        "google drive" to "drive",
        "drive" to "drive",

        // Google Photos & Gallery
        "ফটোস" to "photos",
        "ফটো" to "photos",
        "ফোটোস" to "photos",
        "গুগল ফটোস" to "photos",
        "গুগল ফটো" to "photos",
        "google photos" to "photos",
        "photos" to "photos",
        "গ্যালারি" to "gallery",
        "gallery" to "gallery",

        // Dialer & Contacts
        "ফোন" to "phone",
        "ডায়ালার" to "phone",
        "ডায়লার" to "phone",
        "dialer" to "phone",
        "phone" to "phone",
        "কন্টাক্ট" to "contacts",
        "কন্টাক্টস" to "contacts",

        // Utilities & System
        "ক্যালকুলেটর" to "calculator",
        "ক্যামেরা" to "camera",
        "সেটিংস" to "settings",
        "সেটিং" to "settings",
        "ম্যাপ" to "maps",
        "ম্যাপস" to "maps",
        "গুগল ম্যাপ" to "maps",
        "গুগল ম্যাপস" to "maps",
        "google maps" to "maps",
        "প্লে স্টোর" to "play store",
        "গুগল প্লে স্টোর" to "play store",
        "play store" to "play store",
        "জিমেইল" to "gmail",
        "gmail" to "gmail",
        "ফাইলস" to "files",
        "ফাইল ম্যানেজার" to "files",
        "file manager" to "files",
        "মেসেজ" to "messages",
        "মেসেজেস" to "messages",
        "ঘড়ি" to "clock",
        "অ্যালার্ম" to "clock",

        // Social & Messaging
        "হোয়াটসঅ্যাপ" to "whatsapp",
        "হোয়াটসঅ্যাপ" to "whatsapp",
        "ফেসবুক" to "facebook",
        "ইনস্টাগ্রাম" to "instagram",
        "টেলিগ্রাম" to "telegram"
    )

    private val aliasMap: Map<String, String> = rawAliasMap.mapKeys { (k, _) ->
        normalizeText(k)
    }

    private val packageHints: Map<String, List<String>> = mapOf(
        "drive" to listOf("com.google.android.apps.docs"),
        "photos" to listOf("com.google.android.apps.photos"),
        "phone" to listOf("dialer", "incallui", "android.phone"),
        "contacts" to listOf("contacts"),
        "gallery" to listOf("gallery", "com.google.android.apps.photos"),
        "files" to listOf("documentsui", "nbu.files", "filemanager", "myfiles"),
        "messages" to listOf("messaging", "mms", "apps.messaging"),
        "play store" to listOf("com.android.vending"),
        "gmail" to listOf("com.google.android.gm"),
        "clock" to listOf("deskclock", "clock")
    )

    fun openAppByName(rawName: String): Boolean {
        val cleaned = normalizeText(rawName)
            .replace(Regex("""\s*(অ্যাপটি|অ্যাপটা|অ্যাপ|app)$"""), "")
            .trim()
        val target = aliasMap[cleaned] ?: cleaned

        when (target) {
            "settings" -> {
                val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            }
            "camera" -> {
                val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (intent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(intent)
                    return true
                }
            }
            "calculator" -> {
                val calcIntent = Intent.makeMainSelectorActivity(
                    Intent.ACTION_MAIN,
                    Intent.CATEGORY_APP_CALCULATOR
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(calcIntent)
                    return true
                } catch (_: Exception) {
                    // Fallback to dynamic PackageManager lookup
                }
            }
        }

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)

        // 1. Exact app label match
        val exactMatch = apps.firstOrNull {
            normalizeText(it.loadLabel(pm).toString()).equals(target, ignoreCase = true)
        }

        // 2. Package hint match (e.g., Google Drive -> com.google.android.apps.docs)
        val hints = packageHints[target].orEmpty()
        val hintMatch = exactMatch ?: if (hints.isNotEmpty()) {
            apps.firstOrNull { info ->
                val pkg = info.activityInfo.packageName.lowercase()
                hints.any { hint -> pkg.contains(hint) }
            }
        } else {
            null
        }

        // 3. Partial label or package name match
        val bestMatch = hintMatch ?: apps.firstOrNull { info ->
            val label = normalizeText(info.loadLabel(pm).toString())
            val pkg = info.activityInfo.packageName.lowercase()
            label.contains(target, ignoreCase = true) || pkg.contains(target, ignoreCase = true)
        }

        if (bestMatch != null) {
            val launchIntent = pm.getLaunchIntentForPackage(bestMatch.activityInfo.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                return true
            }
        }

        // 4. Final fallback for Phone / Dialer
        if (target == "phone") {
            val dialIntent = Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (dialIntent.resolveActivity(pm) != null) {
                context.startActivity(dialIntent)
                return true
            }
        }

        return false
    }

    private fun normalizeText(text: String): String {
        return Normalizer.normalize(text.lowercase().trim(), Normalizer.Form.NFC)
    }
}
