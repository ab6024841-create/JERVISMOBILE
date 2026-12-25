package com.jarvis.mobileai.brain

import java.text.Normalizer

/**
 * Local offline bilingual (Bengali + English) Multi-Step Command Parser
 * with Fuzzy (Levenshtein) & Phonetic correction for voice-typing typos.
 */
object CommandParser {

    private val fuzzyDictionary: Map<String, List<String>> = mapOf(
        "ডায়লার" to listOf("ডায়লার", "ডাইলার", "দয়ালার", "ডায়ালার", "ডায়ালর", "dialer", "diler", "dailer"),
        "ফটোস" to listOf("ফটোস", "ফোটোস", "ফটোজ", "ফোটোজ", "ফোটো", "photos", "potos", "fotos"),
        "ক্যালকুলেটর" to listOf("ক্যালকুলেটর", "কেলকুলেটর", "কালকুলেটর", "ক্যালকুলেটার", "calculator", "calculater"),
        "ক্যামেরা" to listOf("ক্যামেরা", "কেমেরা", "ক্যামের", "camera", "camara"),
        "ইউটিউব" to listOf("ইউটিউব", "ইউটুব", "ইয়ুটিউব", "উটিউব", "youtube", "utube"),
        "গুগল" to listOf("গুগল", "গুগোল", "গুগুল", "google", "gogle", "googl"),
        "ড্রাইভ" to listOf("ড্রাইভ", "ড্রাইব", "drive"),
        "ক্রোম" to listOf("ক্রোম", "ক্রম", "chrome", "crome"),
        "হোয়াটসঅ্যাপ" to listOf("হোয়াটসঅ্যাপ", "হোয়াটসআপ", "হোয়াটস্যাপ", "whatsapp", "whatsap"),
        "সেটিংস" to listOf("সেটিংস", "সেটিং", "সেটিংজ", "settings", "seting"),
        "ম্যাপস" to listOf("ম্যাপস", "ম্যাপ", "মেপ", "মেপস", "maps"),
        "জিমেইল" to listOf("জিমেইল", "জিমেল", "gmail"),
        "খোলো" to listOf("খোলো", "খুলো", "খলো", "খুলুন", "খোল"),
        "ওপেন" to listOf("ওপেন", "অপেন", "উপেন", "open", "opn"),
        "ভলিউম" to listOf("ভলিউম", "ভলুম", "ভোলিউম", "volume"),
        "ওয়াইফাই" to listOf("ওয়াইফাই", "ওআইফাই", "wifi"),
        "ব্লুটুথ" to listOf("ব্লুটুথ", "ব্লুটুট", "ব্লুটূথ", "bluetooth"),
        "টর্চ" to listOf("টর্চ", "টর্স", "torch"),
        "ফ্ল্যাশলাইট" to listOf("ফ্ল্যাশলাইট", "ফ্লাশলাইট", "ফ্লাশ", "flashlight"),
        "আবহাওয়া" to listOf("আবহাওয়া", "ওয়েদার", "weather"),
        "সার্চ" to listOf("সার্চ", "সার্ছ", "সারচ", "search", "serch"),
        "রিসেন্ট" to listOf("রিসেন্ট", "রিসেন্টস", "রিছেন্ট", "recent", "recents"),
        "ব্যাক" to listOf("ব্যাক", "বেক", "back"),
        "হোম" to listOf("হোম", "home")
    )

    private val exactAliasMap: Map<String, String> = buildMap {
        fuzzyDictionary.forEach { (canonical, variants) ->
            variants.forEach { variant ->
                put(normalizeBengali(variant), canonical)
            }
        }
    }

    private val protectedWords: Set<String> = setOf(
        "হলো", "ভালো", "বলো", "চলো", "হোমে",
        "বাবা", "দাদা", "কাকা", "মামা", "দিদি", "বোন", "ভাই", "বন্ধু",
        "নাম", "কাম", "গান", "ছবি", "ভিডিও", "ফোন", "কল", "দাও", "করো", "করে",
        "থেকে", "এবং", "তারপর", "এরপর", "কেমন", "কত", "হয়", "হয়"
    ).map { normalizeBengali(it) }.toSet()

    /**
     * Layer 1 helper: evaluates all up to 5 SpeechRecognizer hypotheses
     * and returns the best parsed action list.
     */
    fun parseBestCandidate(candidates: List<String>): List<JarvisAction> {
        var bestActions: List<JarvisAction> = emptyList()
        var bestScore = -1

        for (candidate in candidates) {
            val actions = parseMultiStep(candidate)
            if (actions.isEmpty()) continue
            val knownCount = actions.count { it !is JarvisAction.Unknown }
            if (knownCount > bestScore) {
                bestScore = knownCount
                bestActions = actions
                if (knownCount == actions.size && knownCount > 0) {
                    return actions
                }
            }
        }
        return bestActions
    }

    fun parseMultiStep(rawInput: String): List<JarvisAction> {
        val cleaned = stripWakeWord(rawInput).trim()
        if (cleaned.isEmpty()) return emptyList()

        // Split multi-step commands on Bengali & English conjunctions (including "ও")
        val rawSteps = cleaned
            .split(Regex("""\s+(?:এবং|ও|তারপর|এরপর|and then|then|and)\s+|,\s*""", RegexOption.IGNORE_CASE))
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
        rawStep: String,
        chromeContext: Boolean,
        youtubeContext: Boolean
    ): JarvisAction {
        // Layer 2: Correct common Bengali/English speech-typing typos before matching
        val step = correctTyposInPhrase(rawStep)
        val lower = step.lowercase().trim()

        // 1. System Navigation (Home, Back, Recent Apps)
        if (lower.matches(Regex(""".*(home screen|go home|হোম স্ক্রিন|হোমে যাও|হোম যাও|^home$).*"""))) {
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
            val name = rawStep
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
            val location = rawStep
                .replace(Regex("""(weather|ওয়েদার|ওয়েদার|আবহাওয়া|আবহাওয়া|search|সার্চ|দেখাও|বলো|জানাও|in|of|এর|কেমন)""", RegexOption.IGNORE_CASE), "")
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
            lower.contains("যাওয়ার রাস্তা") || lower.contains("ম্যাপে দেখাও") ||
            (lower.contains("maps") && !lower.endsWith("খোলো") && !lower.startsWith("open ") && !lower.startsWith("ওপেন "))) {
            val dest = rawStep
                .replace(Regex("""(navigate to|directions to|route to|open google maps|google maps|maps|যাওয়ার রাস্তা দেখাও|যাওয়ার রাস্তা|ম্যাপে দেখাও|দেখাও)""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (dest.isNotEmpty()) {
                return JarvisAction.MapsNavigation(dest)
            }
        }

        // 9. Direct App Launch (Checked BEFORE Image/YouTube/Google Search so "Photos খোলো" & "Google Drive খোলো" open apps)
        val hasSearchIntent = lower.contains("search") || lower.contains("সার্চ") || lower.contains("খোঁজো")
        val hasOpenIntent = lower.startsWith("open ") || lower.startsWith("launch ") || lower.startsWith("start ") ||
            lower.startsWith("ওপেন ") || lower.startsWith("খোলো ") ||
            lower.endsWith("খোলো") || lower.endsWith("ওপেন করো") || lower.endsWith("ওপেন") ||
            lower.endsWith("চালু করো") || lower.endsWith("অন করো")

        if (!hasSearchIntent && hasOpenIntent) {
            val appName = step
                .replace(Regex("""^(open|launch|start|ওপেন|খোলো|চালু করো|অন করো)\s+""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s*(অ্যাপটি|অ্যাপটা|অ্যাপ|app)?\s*(খোলো|ওপেন করো|ওপেন|চালু করো|অন করো)$""", RegexOption.IGNORE_CASE), "")
                .trim()
            if (appName.isNotEmpty()) {
                return JarvisAction.OpenApp(appName)
            }
        }

        // 10. Image Search (e.g., "Google-এ Virat Kohli-এর ছবি সার্চ করো")
        if (lower.contains("ছবি") || lower.contains("image") || lower.contains("photo") || lower.contains("picture")) {
            val query = cleanSearchQuery(rawStep)
            if (query.isNotEmpty()) {
                return JarvisAction.ImageSearch(query = query, openInChrome = true)
            }
        }

        // 11. YouTube Search
        if (youtubeContext || lower.contains("youtube") || lower.contains("ইউটিউব") || lower.contains("ভিডিও") || lower.contains("video")) {
            val query = cleanSearchQuery(rawStep)
            if (query.isNotEmpty()) {
                return JarvisAction.YouTubeSearch(query)
            }
        }

        // 12. Google Search
        if (hasSearchIntent || lower.contains("গুগল") || lower.contains("google")) {
            val query = cleanSearchQuery(rawStep)
            if (query.isNotEmpty()) {
                return JarvisAction.GoogleSearch(query = query, openInChrome = chromeContext)
            }
        }

        return JarvisAction.Unknown(rawStep)
    }

    private fun correctTyposInPhrase(phrase: String): String {
        val tokens = phrase.trim().split(Regex("""\s+"""))
        return tokens.joinToString(" ") { token ->
            if (token.isEmpty() || token.contains('-') || token.any { it.isDigit() || it in '০'..'৯' }) {
                token
            } else {
                val trimmed = token.trim(',', '.', '?', '!', '।')
                val corrected = correctSingleWord(trimmed)
                if (corrected != trimmed) {
                    token.replace(trimmed, corrected)
                } else {
                    token
                }
            }
        }
    }

    private fun correctSingleWord(word: String): String {
        val nw = normalizeBengali(word)
        if (nw.isEmpty()) return word

        exactAliasMap[nw]?.let { return it }

        if (nw.length < 3 || nw in protectedWords) return word

        val wordSkeleton = phoneticSkeleton(nw)
        var bestCanonical: String? = null
        var bestScore = 0.0

        for ((canonical, variants) in fuzzyDictionary) {
            for (variant in variants) {
                val nv = normalizeBengali(variant)
                if (nv.length < 3) continue

                val maxLen = maxOf(nw.length, nv.length)
                val rawSim = 1.0 - (levenshtein(nw, nv).toDouble() / maxLen.toDouble())

                val varSkeleton = phoneticSkeleton(nv)
                val skSim = if (wordSkeleton.length >= 3 && varSkeleton.length >= 3) {
                    val skMax = maxOf(wordSkeleton.length, varSkeleton.length)
                    1.0 - (levenshtein(wordSkeleton, varSkeleton).toDouble() / skMax.toDouble())
                } else {
                    0.0
                }

                if (rawSim >= 0.72 || (skSim >= 0.85 && rawSim >= 0.55)) {
                    val score = maxOf(rawSim, skSim)
                    if (score > bestScore) {
                        bestScore = score
                        bestCanonical = canonical
                    }
                }
            }
        }

        return bestCanonical ?: word
    }

    private fun normalizeBengali(text: String): String {
        val nfc = Normalizer.normalize(text.lowercase().trim(), Normalizer.Form.NFC)
        return nfc
            .replace("\u09A1\u09BC", "\u09DC")
            .replace("\u09A2\u09BC", "\u09DD")
            .replace("\u09AF\u09BC", "\u09DF")
    }

    private fun phoneticSkeleton(text: String): String {
        var s = normalizeBengali(text)
            .replace("\u09CD\u09AF", "") // strip ya-phala before mapping যা -> জ
        val stripChars = setOf('া', 'ি', 'ী', 'ু', 'ূ', 'ৃ', 'ে', 'ৈ', 'ো', 'ৌ', 'ঁ', '্')
        s = buildString {
            for (ch in s) {
                if (ch !in stripChars) append(ch)
            }
        }
        return s
            .replace('ঈ', 'ই')
            .replace('ঊ', 'উ')
            .replace('শ', 'স')
            .replace('ষ', 'স')
            .replace('ণ', 'ন')
            .replace('ৎ', 'ত')
            .replace("\u09DF", "ই")
            .replace('য', 'জ')
            .replace('ভ', 'ব')
            .replace('অ', 'ও')
            .replace('উ', 'ও')
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val curr = IntArray(b.length + 1)
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    prev[j] + 1,
                    curr[j - 1] + 1,
                    prev[j - 1] + cost
                )
            }
            prev = curr
        }
        return prev[b.length]
    }

    private fun normalizeMathWords(input: String): String {
        var text = convertBengaliDigits(input)

        val numberWords = listOf(
            "জিরো" to "0", "শূন্য" to "0",
            "ওয়ান" to "1", "এক" to "1",
            "টু" to "2", "দুই" to "2",
            "থ্রি" to "3", "তিন" to "3",
            "ফোর" to "4", "চার" to "4",
            "ফাইভ" to "5", "পাঁচ" to "5",
            "সিক্স" to "6", "ছয়" to "6",
            "সেভেন" to "7", "সাত" to "7",
            "এইট" to "8", "আট" to "8",
            "নাইন" to "9", "নয়" to "9",
            "টেন" to "10", "দশ" to "10"
        )

        val normText = normalizeBengali(text)
        text = normText

        for ((word, digit) in numberWords) {
            val normWord = normalizeBengali(word)
            text = text.replace(
                Regex("""(?<=^|[\s,।?!+\-*/×÷()])${Regex.escape(normWord)}(?=$|[\s,।?!+\-*/×÷()])"""),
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
            .replace(Regex("""(সার্চ করো|সার্চ|সারচ|খোঁজো|দেখাও|search for|search|find|show me|play)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""-এর\b|\sএর\b"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}
