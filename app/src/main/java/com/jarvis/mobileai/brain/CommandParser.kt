package com.jarvis.mobileai.brain

/**
 * Local offline bilingual (Bengali + English) Multi-Step Command Parser.
 * Works 100% free without any paid API.
 */
object CommandParser {

    fun parseMultiStep(rawInput: String): List<JarvisAction> {
        val cleaned = stripWakeWord(rawInput).trim()
        if (cleaned.isEmpty()) return emptyList()

        // Split multi-step commands on Bengali & English conjunctions
        val rawSteps = cleaned
            .split(Regex("""\s+(?:এবং|তারপর|এরপর|and then|then|and)\s+|,\s*""", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val actions = mutableListOf<JarvisAction>()
        var chromeContext = false
        var youtubeContext = false

        for (step in rawSteps) {
            val action = parseSingleStep(step, chromeContext, youtubeContext)
            if (action is JarvisAction.OpenApp) {
                val appLower = action.appName.lowercase()
                if (appLower.contains("chrome") || appLower.contains("ক্রোম")) chromeContext = true
                if (appLower.contains("youtube") || appLower.contains("ইউটিউব")) youtubeContext = true
            }

            // If user says "ক্যালকুলেটর খোলো এবং টু ইনটু টু করো", Calculate already opens Calculator
            val lastAction = actions.lastOrNull()
            if (action is JarvisAction.Calculate && lastAction is JarvisAction.OpenApp) {
                val prevApp = lastAction.appName.lowercase()
                if (prevApp.contains("calculator") || prevApp.contains("ক্যালকুলেটর")) {
                    actions.removeAt(actions.lastIndex)
                }
            }

            actions.add(action)
        }

        return actions
    }

    private fun stripWakeWord(text: String): String {
        return text.replace(
            Regex("""^(hey\s+jarvis|ok\s+jarvis|jarvis|হে\s+জার্ভিস|জার্ভিস)[,\s:-]*""", RegexOption.IGNORE_CASE),
            ""
        )
    }

    private fun parseSingleStep(
        step: String,
        chromeContext: Boolean,
        youtubeContext: Boolean
    ): JarvisAction {
        val lower = step.lowercase().trim()

        // 1. System Navigation (Home, Back, Recent Apps)
        if (lower.matches(Regex(""".*(home screen|go home|হোম স্ক্রিন|হোমে যাও|^home$).*"""))) {
            return JarvisAction.SystemNavigation(NavType.HOME)
        }
        if (lower.matches(Regex(""".*(go back|ব্যাক করো|পিছনে যাও|^back$|ব্যাক).*"""))) {
            return JarvisAction.SystemNavigation(NavType.BACK)
        }
        if (lower.matches(Regex(""".*(recent apps|recents|রিসেন্ট অ্যাপ|সাম্প্রতিক অ্যাপ).*"""))) {
            return JarvisAction.SystemNavigation(NavType.RECENTS)
        }

        // 2. Flashlight Control
        if (lower.contains("flashlight") || lower.contains("torch") || lower.contains("টর্চ") || lower.contains("ফ্ল্যাশ")) {
            val turnOff = lower.contains("off") || lower.contains("বন্ধ") || lower.contains("নিভাও")
            return JarvisAction.FlashlightControl(turnOn = !turnOff)
        }

        // 3. Volume Control
        if (lower.contains("volume") || lower.contains("ভলিউম") || lower.contains("সাউন্ড")) {
            return when {
                lower.contains("mute") || lower.contains("silent") || lower.contains("মিউট") || lower.contains("বন্ধ") ->
                    JarvisAction.VolumeControl(VolumeDirection.MUTE)
                lower.contains("max") || lower.contains("full") || lower.contains("ফুল") ->
                    JarvisAction.VolumeControl(VolumeDirection.MAX)
                lower.contains("down") || lower.contains("decrease") || lower.contains("low") || lower.contains("কমাও") || lower.contains("কম") ->
                    JarvisAction.VolumeControl(VolumeDirection.DOWN)
                else -> JarvisAction.VolumeControl(VolumeDirection.UP)
            }
        }

        // 4. Wi-Fi & Bluetooth Official Panels
        if (lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("ওয়াইফাই") || lower.contains("ওয়াই-ফাই")) {
            return JarvisAction.OpenConnectivityPanel(PanelType.WIFI)
        }
        if (lower.contains("bluetooth") || lower.contains("ব্লুটুথ")) {
            return JarvisAction.OpenConnectivityPanel(PanelType.BLUETOOTH)
        }

        // 5. Contacts & Calling (Sensitive Action -> Confirmation Required)
        if (lower.startsWith("call ") || lower.contains("phone ") || lower.contains("কল করো") || lower.contains("ফোন করো") || lower.contains("কল দাও")) {
            val name = step
                .replace(Regex("""^(call|phone|dial)\s+""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""(কে ফোন করো|কে কল করো|কে কল দাও|ফোন করো|কল করো|কল দাও|কে)$"""), "")
                .trim()
            if (name.isNotEmpty()) {
                return JarvisAction.CallContact(name)
            }
        }

        // 6. Calculator Math Expression (Supports digits + Bengali phonetic words like "টু ইনটু টু")
        val normalizedMath = normalizeMathWords(lower)
        if (looksLikeCalculation(normalizedMath)) {
            val expr = extractMathExpression(normalizedMath)
            if (expr.isNotEmpty()) {
                return JarvisAction.Calculate(expr)
            }
        }

        // 7. Weather, Gold Rate, Cricket News
        if (lower.contains("weather") || lower.contains("আবহাওয়া")) {
            val location = step
                .replace(Regex("""(weather|আবহাওয়া|search|সার্চ|দেখাও|বলো|জানাও|in|of|এর|কেমন)""", RegexOption.IGNORE_CASE), "")
                .trim()
                .ifEmpty { null }
            return JarvisAction.WeatherSearch(location)
        }
        if (lower.contains("gold rate") || lower.contains("gold price") || lower.contains("সোনার দাম") || lower.contains("স্বর্ণের দাম")) {
            return JarvisAction.GoldRateSearch
        }
        if (lower.contains("cricket") || lower.contains("ক্রিকেট")) {
            return JarvisAction.CricketNewsSearch
        }

        // 8. Google Maps Navigation
        if (lower.contains("navigate to") || lower.contains("directions to") || lower.contains("route to") ||
            lower.contains("যাওয়ার রাস্তা") || lower.contains("ম্যাপে দেখাও") || lower.contains("maps")) {
            val dest = step
                .replace(Regex("""(navigate to|directions to|route to|open google maps|google maps|maps|যাওয়ার রাস্তা দেখাও|যাওয়ার রাস্তা|ম্যাপে দেখাও|দেখাও)""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (dest.isNotEmpty()) {
                return JarvisAction.MapsNavigation(dest)
            }
        }

        // 9. Image Search (e.g., "Google-এ Virat Kohli-এর ছবি সার্চ করো")
        if (lower.contains("ছবি") || lower.contains("image") || lower.contains("photo") || lower.contains("picture")) {
            val query = cleanSearchQuery(step)
            if (query.isNotEmpty()) {
                return JarvisAction.ImageSearch(query = query, openInChrome = true)
            }
        }

        // 10. YouTube Open or Search
        if (youtubeContext || lower.contains("youtube") || lower.contains("ইউটিউব") || lower.contains("ভিডিও") || lower.contains("video")) {
            val isJustOpenYouTube = lower.matches(
                Regex("""^(open|launch|start|ওপেন|খোলো|চালু করো|অন করো)?\s*(youtube|ইউটিউব)\s*(অ্যাপ|app)?\s*(খোলো|ওপেন করো|ওপেন|চালু করো|অন করো)?$""")
            )
            if (isJustOpenYouTube) {
                return JarvisAction.OpenApp("YouTube")
            }
            val query = cleanSearchQuery(step)
            if (query.isNotEmpty()) {
                return JarvisAction.YouTubeSearch(query)
            }
        }

        // 11. Google Open or Search
        if (lower.contains("search") || lower.contains("সার্চ") || lower.contains("খোঁজো") || lower.contains("গুগল") || lower.contains("google")) {
            val isJustOpenGoogle = lower.matches(
                Regex("""^(open|launch|start|ওপেন|খোলো|চালু করো|অন করো)?\s*(google|গুগল)\s*(অ্যাপ|app)?\s*(খোলো|ওপেন করো|ওপেন|চালু করো|অন করো)?$""")
            )
            if (isJustOpenGoogle) {
                return JarvisAction.OpenApp("Google")
            }
            val query = cleanSearchQuery(step)
            if (query.isNotEmpty()) {
                return JarvisAction.GoogleSearch(query = query, openInChrome = chromeContext)
            }
        }

        // 12. Open App (English & Bengali including "ওপেন ...")
        if (lower.startsWith("open ") || lower.startsWith("launch ") || lower.startsWith("start ") ||
            lower.startsWith("ওপেন ") || lower.startsWith("খোলো ") ||
            lower.contains("খোলো") || lower.contains("ওপেন") || lower.contains("চালু করো")) {
            val appName = step
                .replace(Regex("""^(open|launch|start|ওপেন|খোলো|চালু করো|অন করো)\s+""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s*(অ্যাপ|app)?\s*(খোলো|ওপেন করো|ওপেন|চালু করো|অন করো)$""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (appName.isNotEmpty()) {
                return JarvisAction.OpenApp(appName)
            }
        }

        return JarvisAction.Unknown(step)
    }

    private fun normalizeMathWords(input: String): String {
        var text = convertBengaliDigits(input)

        val numberWords = listOf(
            "জিরো" to "0", "শূন্য" to "0",
            "ওয়ান" to "1", "ওয়ান" to "1", "এক" to "1",
            "টু" to "2", "দুই" to "2",
            "থ্রি" to "3", "তিন" to "3",
            "ফোর" to "4", "চার" to "4",
            "ফাইভ" to "5", "পাঁচ" to "5",
            "সিক্স" to "6", "ছয়" to "6", "ছয়" to "6",
            "সেভেন" to "7", "সাত" to "7",
            "এইট" to "8", "আট" to "8",
            "নাইন" to "9", "নয়" to "9", "নয়" to "9",
            "টেন" to "10", "দশ" to "10"
        )

        for ((word, digit) in numberWords) {
            text = text.replace(
                Regex("""(?<=^|[\s,।?!+\-*/×÷()])${Regex.escape(word)}(?=$|[\s,।?!+\-*/×÷()])"""),
                digit
            )
        }

        text = text
            .replace("মাল্টিপ্লাইড বাই", "*")
            .replace("মাল্টিপ্লাই", "*")
            .replace("ইনটু", "*")
            .replace("টাইমস", "*")
            .replace("ডিভাইডেড বাই", "/")
            .replace("ডিভাইড বাই", "/")
            .replace("ডিভাইড", "/")
            .replace("প্লাস", "+")
            .replace("মাইনাস", "-")

        return text
    }

    private fun looksLikeCalculation(normalizedLower: String): Boolean {
        val hasNumber = normalizedLower.any { it.isDigit() }
        val hasOperatorWord = normalizedLower.contains("multiplied") || normalizedLower.contains("multiply") ||
            normalizedLower.contains("plus") || normalizedLower.contains("minus") || normalizedLower.contains("divided") ||
            normalizedLower.contains("divide") || normalizedLower.contains("into") || normalizedLower.contains("হিসাব") ||
            normalizedLower.contains("গুণ") || normalizedLower.contains("যোগ") || normalizedLower.contains("বিয়োগ") ||
            normalizedLower.contains("ভাগ") || normalizedLower.contains("+") || normalizedLower.contains("-") ||
            normalizedLower.contains("*") || normalizedLower.contains("/") || normalizedLower.contains("×") ||
            normalizedLower.contains("x")
        return hasNumber && hasOperatorWord
    }

    private fun extractMathExpression(normalizedLower: String): String {
        val expr = normalizedLower
            .replace("multiplied by", "*")
            .replace("multiply by", "*")
            .replace("multiply", "*")
            .replace("into", "*")
            .replace("times", "*")
            .replace("×", "*")
            .replace("গুণ", "*")
            .replace("divided by", "/")
            .replace("divide by", "/")
            .replace("divide", "/")
            .replace("ভাগ", "/")
            .replace("plus", "+")
            .replace("যোগ", "+")
            .replace("minus", "-")
            .replace("বিয়োগ", "-")
            .replace(Regex("""(?<=\d)\s*x\s*(?=\d)"""), "*")

        return expr.replace(Regex("""[^0-9+\-*/().]"""), "").trim()
    }

    private fun convertBengaliDigits(input: String): String {
        val map = mapOf(
            '০' to '0', '১' to '1', '২' to '2', '৩' to '3', '৪' to '4',
            '৫' to '5', '৬' to '6', '৭' to '7', '৮' to '8', '৯' to '9'
        )
        return input.map { map[it] ?: it }.joinToString("")
    }

    private fun cleanSearchQuery(step: String): String {
        return step
            .replace(Regex("""(youtube-এ|youtube এ|youtube|ইউটিউবে|ইউটিউব)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""(google-এ|google এ|google|গুগলে|গুগল|chrome-এ|chrome|ক্রোমে)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""(ভিডিও|video|ছবি|image|images|photo|photos|picture|pictures)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""(সার্চ করো|সার্চ|খোঁজো|দেখাও|search for|search|find|show me|play)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""-এর\b|\sএর\b"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}
