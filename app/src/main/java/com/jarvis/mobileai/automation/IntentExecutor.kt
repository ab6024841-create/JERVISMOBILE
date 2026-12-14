package com.jarvis.mobileai.automation

import android.content.Context
import android.content.Intent
import android.net.Uri

class IntentExecutor(private val context: Context) {

    fun searchYouTube(query: String) {
        val encoded = Uri.encode(query)
        val appIntent = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra("query", query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(appIntent)
        } catch (_: Exception) {
            val webIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=$encoded")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(webIntent)
        }
    }

    fun searchGoogle(query: String, forceChrome: Boolean = false) {
        val encoded = Uri.encode(query)
        openUrl("https://www.google.com/search?q=$encoded", forceChrome)
    }

    fun searchImages(query: String, forceChrome: Boolean = true) {
        val encoded = Uri.encode(query)
        openUrl("https://www.google.com/search?tbm=isch&q=$encoded", forceChrome)
    }

    fun startNavigation(destination: String) {
        val encoded = Uri.encode(destination)
        val mapUri = Uri.parse("google.navigation:q=$encoded")
        val mapIntent = Intent(Intent.ACTION_VIEW, mapUri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(mapIntent)
        } catch (_: Exception) {
            openUrl("https://www.google.com/maps/dir/?api=1&destination=$encoded", false)
        }
    }

    private fun openUrl(url: String, forceChrome: Boolean) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (forceChrome) {
                setPackage("com.android.chrome")
            }
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallback)
        }
    }
}
