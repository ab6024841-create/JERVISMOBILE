package com.jarvis.mobileai.automation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import com.jarvis.mobileai.utils.PermissionHelper
import java.text.Normalizer

class ContactsManager(private val context: Context) {

    data class ContactMatch(val name: String, val phoneNumber: String)

    private val kinshipAliases: Map<String, List<String>> = mapOf(
        "বাবা" to listOf("baba", "abba", "papa", "dad", "father"),
        "আব্বা" to listOf("abba", "baba", "dad", "father"),
        "পাপা" to listOf("papa", "baba", "dad"),
        "মা" to listOf("ma", "maa", "amma", "mummy", "mom", "mother"),
        "আম্মা" to listOf("amma", "ma", "maa", "mom", "mother"),
        "মাম্মি" to listOf("mummy", "mom", "ma", "maa"),
        "দাদা" to listOf("dada", "dadu", "brother", "grandpa"),
        "দাদু" to listOf("dadu", "dada", "grandpa"),
        "দিদি" to listOf("didi", "di", "sister"),
        "ভাই" to listOf("bhai", "bhaiya", "brother"),
        "ভাইয়া" to listOf("bhaiya", "bhai", "brother"),
        "বোন" to listOf("bon", "sister"),
        "কাকা" to listOf("kaka", "kaku", "uncle"),
        "কাকু" to listOf("kaku", "kaka", "uncle"),
        "কাকি" to listOf("kaki", "kakima", "aunt"),
        "কাকিমা" to listOf("kakima", "kaki", "aunt"),
        "মামা" to listOf("mama", "mamu", "uncle"),
        "মামি" to listOf("mami", "mamima", "aunt"),
        "জেঠু" to listOf("jethu", "jetha"),
        "জেঠি" to listOf("jethi", "jethima"),
        "মাসি" to listOf("masi", "mashi"),
        "মেসো" to listOf("meso", "mesho"),
        "পিসি" to listOf("pisi", "pishi"),
        "পিসে" to listOf("pise", "pishe"),
        "বন্ধু" to listOf("bondhu", "friend")
    )

    fun findContact(queryName: String): ContactMatch? {
        if (!PermissionHelper.hasContactsPermission(context)) return null

        val normalizedQuery = Normalizer.normalize(queryName.trim().lowercase(), Normalizer.Form.NFC)
        if (normalizedQuery.isEmpty()) return null

        val candidates = buildCandidateNames(normalizedQuery)
        val candidateSkeletons = candidates
            .map { phoneticSkeleton(it) }
            .filter { it.length >= 2 }
            .toSet()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        var wordBoundaryMatch: ContactMatch? = null
        var partialMatch: ContactMatch? = null
        var skeletonMatch: ContactMatch? = null

        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val rawName = cursor.getString(nameIdx) ?: continue
                val number = cursor.getString(numIdx) ?: continue
                val lowerName = Normalizer.normalize(rawName.trim().lowercase(), Normalizer.Form.NFC)
                val nameWords = lowerName.split(Regex("""\s+"""))

                // 1. Exact match against original, alias, or Bengali-to-English transliteration
                if (candidates.any { lowerName == it }) {
                    return ContactMatch(rawName, number)
                }

                // 2. Exact word match (e.g., "Baba" in "Baba Jio" or "Baba New")
                if (wordBoundaryMatch == null && candidates.any { cand -> nameWords.any { it == cand } }) {
                    wordBoundaryMatch = ContactMatch(rawName, number)
                }

                // 3. Partial substring match
                if (partialMatch == null && candidates.any { cand -> cand.length >= 2 && lowerName.contains(cand) }) {
                    partialMatch = ContactMatch(rawName, number)
                }

                // 4. Phonetic consonant skeleton match (handles spelling differences like "Ria" vs "Riya")
                if (skeletonMatch == null && candidateSkeletons.isNotEmpty()) {
                    val contactSkeleton = phoneticSkeleton(lowerName)
                    if (contactSkeleton in candidateSkeletons) {
                        skeletonMatch = ContactMatch(rawName, number)
                    }
                }
            }
        }

        return wordBoundaryMatch ?: partialMatch ?: skeletonMatch
    }

    private fun buildCandidateNames(query: String): List<String> {
        val result = linkedSetOf(query)

        kinshipAliases[query]?.forEach { result.add(it) }

        if (query.any { it in '\u0980'..'\u09FF' }) {
            val transliterated = transliterateBengaliToLatin(query)
            if (transliterated.isNotEmpty()) {
                result.add(transliterated)
                // Also add variant with 'o' instead of 'a' for Bengali vowel pronunciation
                result.add(transliterated.replace("a", "o"))
            }
        }

        return result.toList()
    }

    private fun transliterateBengaliToLatin(input: String): String {
        val independentVowels = mapOf(
            'অ' to "a", 'আ' to "a", 'ই' to "i", 'ঈ' to "i",
            'উ' to "u", 'ঊ' to "u", 'ঋ' to "ri", 'এ' to "e",
            'ঐ' to "oi", 'ও' to "o", 'ঔ' to "ou"
        )
        val vowelSigns = mapOf(
            'া' to "a", 'ি' to "i", 'ী' to "i", 'ু' to "u",
            'ূ' to "u", 'ৃ' to "ri", 'ে' to "e", 'ৈ' to "oi",
            'ো' to "o", 'ৌ' to "ou"
        )
        val consonants = mapOf(
            'ক' to "k", 'খ' to "kh", 'গ' to "g", 'ঘ' to "gh", 'ঙ' to "ng",
            'চ' to "ch", 'ছ' to "chh", 'জ' to "j", 'ঝ' to "jh", 'ঞ' to "n",
            'ট' to "t", 'ঠ' to "th", 'ড' to "d", 'ঢ' to "dh", 'ণ' to "n",
            'ত' to "t", 'থ' to "th", 'দ' to "d", 'ধ' to "dh", 'ন' to "n",
            'প' to "p", 'ফ' to "ph", 'ব' to "b", 'ভ' to "bh", 'ম' to "m",
            'য' to "j", 'র' to "r", 'ল' to "l", 'শ' to "sh", 'ষ' to "sh",
            'স' to "s", 'হ' to "h", '\u09DC' to "r", '\u09DD' to "rh", '\u09DF' to "y",
            'ৎ' to "t", 'ং' to "ng", 'ঃ' to "h", 'ঁ' to "n"
        )

        val sb = StringBuilder()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                ch in independentVowels -> {
                    sb.append(independentVowels[ch])
                    i++
                }
                ch in consonants -> {
                    sb.append(consonants[ch])
                    val next = input.getOrNull(i + 1)
                    when {
                        next == '্' -> {
                            // Hasanta suppresses inherent vowel
                            i += 2
                        }
                        next != null && next in vowelSigns -> {
                            sb.append(vowelSigns[next])
                            i += 2
                        }
                        else -> {
                            // Add inherent 'a' if not at the end of a word
                            if (next != null && !next.isWhitespace()) {
                                sb.append('a')
                            }
                            i++
                        }
                    }
                }
                ch in vowelSigns -> {
                    sb.append(vowelSigns[ch])
                    i++
                }
                ch == '্' -> i++
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString().trim()
    }

    private fun phoneticSkeleton(latin: String): String {
        return latin.lowercase()
            .replace("ph", "f")
            .replace("bh", "v")
            .replace("sh", "s")
            .replace("chh", "c")
            .replace("ch", "c")
            .replace("th", "t")
            .replace("dh", "d")
            .replace("kh", "k")
            .replace("gh", "g")
            .replace(Regex("""[aeiouy\s._-]"""), "")
    }

    /**
     * Must ONLY be called after SafetyGatekeeper has obtained explicit user confirmation.
     */
    fun placeCall(phoneNumber: String): Boolean {
        val sanitized = phoneNumber.replace(Regex("""[^0-9+*#]"""), "")
        val uri = Uri.parse("tel:$sanitized")
        return if (PermissionHelper.hasCallPermission(context)) {
            val callIntent = Intent(Intent.ACTION_CALL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(callIntent)
            true
        } else {
            val dialIntent = Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(dialIntent)
            false
        }
    }
}
