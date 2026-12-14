package com.jarvis.mobileai.brain

/**
 * Enforces explicit user confirmation before executing sensitive actions
 * such as placing phone calls or modifying critical settings.
 */
class SafetyGatekeeper {

    data class PendingConfirmation(
        val action: JarvisAction,
        val promptMessage: String,
        val onApproved: () -> Unit,
        val onRejected: () -> Unit
    )

    private var pending: PendingConfirmation? = null

    fun hasPendingConfirmation(): Boolean = pending != null

    fun requestConfirmation(
        action: JarvisAction,
        promptMessage: String,
        onApproved: () -> Unit,
        onRejected: () -> Unit
    ): String {
        pending = PendingConfirmation(action, promptMessage, onApproved, onRejected)
        return promptMessage
    }

    /**
     * Returns:
     *  true  -> user confirmed
     *  false -> user cancelled
     *  null  -> response unclear, ask again
     */
    fun handleVoiceReply(replyText: String): Boolean? {
        val current = pending ?: return null
        val lower = replyText.lowercase().trim()

        val yesKeywords = listOf(
            "হ্যাঁ", "হ্যা", "জি", "করো", "দাও", "ঠিক আছে",
            "yes", "yeah", "confirm", "ok", "okay", "sure", "do it"
        )
        val noKeywords = listOf(
            "না", "বাতিল", "থামো", "ক্যানসেল",
            "no", "nope", "cancel", "stop", "abort"
        )

        return when {
            yesKeywords.any { lower.contains(it) } -> {
                pending = null
                current.onApproved()
                true
            }
            noKeywords.any { lower.contains(it) } -> {
                pending = null
                current.onRejected()
                false
            }
            else -> null
        }
    }

    fun clear() {
        pending = null
    }
}
