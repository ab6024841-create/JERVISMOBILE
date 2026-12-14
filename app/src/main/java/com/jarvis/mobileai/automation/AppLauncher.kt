package com.jarvis.mobileai.automation

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import android.provider.Settings

class AppLauncher(private val context: Context) {

    private val aliasMap = mapOf(
        "ইউটিউব" to "youtube",
        "ক্রোম" to "chrome",
        "গুগল" to "google",
        "ক্যালকুলেটর" to "calculator",
        "ক্যামেরা" to "camera",
        "সেটিংস" to "settings",
        "ম্যাপ" to "maps",
        "গুগল ম্যাপ" to "maps",
        "হোয়াটসঅ্যাপ" to "whatsapp",
        "ফেসবুক" to "facebook",
        "ইনস্টাগ্রাম" to "instagram",
        "ফোন" to "phone",
        "ডায়ালার" to "phone",
        "গ্যালারি" to "gallery"
    )

    fun openAppByName(rawName: String): Boolean {
        val target = aliasMap[rawName.lowercase().trim()] ?: rawName.lowercase().trim()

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

        val exactMatch = apps.firstOrNull {
            it.loadLabel(pm).toString().equals(target, ignoreCase = true)
        }
        val partialMatch = exactMatch ?: apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(target) ||
                it.activityInfo.packageName.lowercase().contains(target)
        }

        return if (partialMatch != null) {
            val launchIntent = pm.getLaunchIntentForPackage(partialMatch.activityInfo.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                true
            } else {
                false
            }
        } else {
            false
        }
    }
}
