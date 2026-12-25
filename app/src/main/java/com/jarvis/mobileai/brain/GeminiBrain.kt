package com.jarvis.mobileai.brain

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Layer 3 Cloud AI Brain (Google Gemini REST API - zero extra Gradle dependencies).
 * Only called when offline Layers 1 & 2 cannot confidently understand the command.
 * Never hardcode API keys on GitHub; store them locally via SharedPreferences.
 */
object GeminiBrain {

    private const val PREFS_NAME = "jarvis_ai_prefs"
    private const val KEY_API_KEY = "gemini_api_key"
    private const val KEY_MODEL_NAME = "gemini_model_name"

    data class AiResult(
        val action: JarvisAction?,
        val reply: String,
        val error: String? = null
    )

    fun saveApiKey(context: Context, apiKey: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_API_KEY, apiKey.trim())
            .apply()
    }

    fun getApiKey(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_API_KEY, "")
            ?.trim()
            .orEmpty()
    }

    fun hasApiKey(context: Context): Boolean = getApiKey(context).isNotEmpty()

    fun saveModelName(context: Context, modelName: String) {
        val cleaned = modelName.trim().removePrefix("models/")
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODEL_NAME, cleaned)
            .apply()
    }

    fun getModelName(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODEL_NAME, "")
            ?.trim()
            ?.removePrefix("models/")
            .orEmpty()
    }

    fun interpret(
        context: Context,
        userText: String,
        onResult: (AiResult) -> Unit
    ) {
        val appContext = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        val apiKey = getApiKey(appContext)
        val modelName = getModelName(appContext)

        if (apiKey.isEmpty()) {
            mainHandler.post {
                onResult(
                    AiResult(
                        action = null,
                        reply = "AI ব্রেন চালু করতে Settings-এ আপনার Gemini API Key দিন।",
                        error = "Missing API Key"
                    )
                )
            }
            return
        }

        if (modelName.isEmpty()) {
            mainHandler.post {
                onResult(
                    AiResult(
                        action = null,
                        reply = "Google AI Studio থেকে চালু একটি Flash মডেলের নাম Settings-এ সেভ করুন।",
                        error = "Missing Model Name"
                    )
                )
            }
            return
        }

        Thread {
            val result = callGeminiSync(apiKey, modelName, userText)
            mainHandler.post { onResult(result) }
        }.start()
    }

    private fun callGeminiSync(apiKey: String, modelName: String, userText: String): AiResult {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent"
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", apiKey)
            }

            val payload = buildRequestPayload(userText)
            conn.outputStream.use { out ->
                out.write(payload.toString().toByteArray(Charsets.UTF_8))
            }

            val responseCode = conn.responseCode
            val stream = if (responseCode in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { reader ->
                    reader.readText()
                }
            }.orEmpty()

            if (responseCode !in 200..299) {
                val friendlyMessage = when (responseCode) {
                    404 -> "মডেল '$modelName' পাওয়া যায়নি (404)। Google AI Studio থেকে চালু Flash মডেলের নাম দিন।"
                    401, 403 -> "Gemini API Key সঠিক নয় বা অনুমতি নেই ($responseCode)।"
                    429 -> "ফ্রি API লিমিট সাময়িকভাবে শেষ, একটু পরে আবার চেষ্টা করুন।"
                    else -> "AI সার্ভারে সমস্যা হয়েছে (Error $responseCode)।"
                }
                return AiResult(action = null, reply = friendlyMessage, error = "HTTP $responseCode: $body")
            }

            parseGeminiResponse(body)
        } catch (_: SocketTimeoutException) {
            AiResult(
                action = null,
                reply = "AI থেকে উত্তর আসতে দেরি হচ্ছে। দ্রুতগতির Flash মডেল ব্যবহার করে আবার চেষ্টা করুন।",
                error = "Timeout"
            )
        } catch (e: Exception) {
            AiResult(
                action = null,
                reply = "ইন্টারনেট সংযোগ পরীক্ষা করুন। এই মুহূর্তে AI ব্রেনে পৌঁছানো যায়নি।",
                error = e.message ?: "Unknown error"
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun buildRequestPayload(userText: String): JSONObject {
        val systemPrompt = """
            You are JARVIS, a bilingual (Bengali & English) Android voice assistant.
            The user's speech-to-text input may contain Bengali spelling/phonetic typos
            (for example: "দয়ালার" = Dialer, "ফোটোস" = Photos, "কেলকুলেটর" = Calculator).
            Respond ONLY with a single valid JSON object in this exact format:
            {"intent":"...","value":"...","reply":"short friendly Bengali reply"}

            Allowed intent values:
            - "open_app" (value: app name like "Dialer", "Photos", "Google Drive", "YouTube", "Google", "Calculator", "Chrome", "WhatsApp", "Settings")
            - "call_contact" (value: contact name)
            - "youtube_search" (value: search query)
            - "google_search" (value: search query)
            - "image_search" (value: search query)
            - "maps_navigation" (value: destination)
            - "calculate" (value: math expression using digits and + - * /)
            - "weather" (value: city or empty string)
            - "gold_rate" (value: "")
            - "cricket" (value: "")
            - "flashlight" (value: "on" or "off")
            - "volume" (value: "up", "down", "mute", or "max")
            - "wifi" (value: "")
            - "bluetooth" (value: "")
            - "nav" (value: "home", "back", or "recents")
            - "reply_only" (value: "", use when it is a general question, joke, chat, or explanation)
        """.trimIndent()

        return JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemPrompt))
                )
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", userText))
                    )
                )
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.2)
                    .put("responseMimeType", "application/json")
            )
        }
    }

    private fun parseGeminiResponse(rawBody: String): AiResult {
        val root = JSONObject(rawBody)
        val candidates = root.optJSONArray("candidates")
            ?: return AiResult(null, "AI কোনো উত্তর দেয়নি।", "No candidates")

        if (candidates.length() == 0) {
            return AiResult(null, "AI কোনো উত্তর দেয়নি।", "Empty candidates")
        }

        val parts = candidates.getJSONObject(0)
            .optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return AiResult(null, "AI থেকে টেক্সট পাওয়া যায়নি।", "No parts")

        val textBuilder = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            // Ignore internal reasoning parts if present
            if (part.optBoolean("thought", false)) continue
            val text = part.optString("text", "")
            if (text.isNotEmpty()) {
                textBuilder.append(text)
            }
        }

        val cleanedJson = extractJsonObject(textBuilder.toString())
            ?: return AiResult(null, textBuilder.toString().trim().ifEmpty { "বুঝতে পারিনি।" }, "Non-JSON response")

        val obj = JSONObject(cleanedJson)
        val intent = obj.optString("intent", "reply_only").trim().lowercase()
        val value = obj.optString("value", "").trim()
        val reply = obj.optString("reply", "").trim().ifEmpty { "ঠিক আছে, দেখছি।" }

        val action: JarvisAction? = when (intent) {
            "open_app" -> if (value.isNotEmpty()) JarvisAction.OpenApp(value) else null
            "call_contact" -> if (value.isNotEmpty()) JarvisAction.CallContact(value) else null
            "youtube_search" -> if (value.isNotEmpty()) JarvisAction.YouTubeSearch(value) else null
            "google_search" -> if (value.isNotEmpty()) JarvisAction.GoogleSearch(query = value, openInChrome = false) else null
            "image_search" -> if (value.isNotEmpty()) JarvisAction.ImageSearch(query = value, openInChrome = true) else null
            "maps_navigation" -> if (value.isNotEmpty()) JarvisAction.MapsNavigation(value) else null
            "calculate" -> if (value.isNotEmpty()) JarvisAction.Calculate(value) else null
            "weather" -> JarvisAction.WeatherSearch(value.ifEmpty { null })
            "gold_rate" -> JarvisAction.GoldRateSearch
            "cricket" -> JarvisAction.CricketNewsSearch
            "flashlight" -> JarvisAction.FlashlightControl(
                turnOn = !value.equals("off", ignoreCase = true) && !value.contains("বন্ধ")
            )
            "volume" -> when {
                value.contains("mute", ignoreCase = true) -> JarvisAction.VolumeControl(VolumeDirection.MUTE)
                value.contains("max", ignoreCase = true) -> JarvisAction.VolumeControl(VolumeDirection.MAX)
                value.contains("down", ignoreCase = true) -> JarvisAction.VolumeControl(VolumeDirection.DOWN)
                else -> JarvisAction.VolumeControl(VolumeDirection.UP)
            }
            "wifi" -> JarvisAction.OpenConnectivityPanel(PanelType.WIFI)
            "bluetooth" -> JarvisAction.OpenConnectivityPanel(PanelType.BLUETOOTH)
            "nav" -> when {
                value.contains("home", ignoreCase = true) -> JarvisAction.SystemNavigation(NavType.HOME)
                value.contains("recent", ignoreCase = true) -> JarvisAction.SystemNavigation(NavType.RECENTS)
                else -> JarvisAction.SystemNavigation(NavType.BACK)
            }
            else -> null
        }

        return AiResult(action = action, reply = reply)
    }

    private fun extractJsonObject(raw: String): String? {
        val stripped = raw
            .replace("```json", "")
            .replace("```", "")
            .trim()
        val start = stripped.indexOf('{')
        val end = stripped.lastIndexOf('}')
        if (start == -1 || end == -1 || end <= start) return null
        return stripped.substring(start, end + 1)
    }
}
