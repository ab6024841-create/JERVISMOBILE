package com.jarvis.mobileai.automation

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvis.mobileai.brain.NavType

/**
 * Privacy-First Accessibility Service:
 * Strictly sleeps when idle and ONLY inspects screen nodes during an explicitly
 * requested automation task (YouTube search or Calculator input).
 */
class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set
    }

    private sealed class AutomationTask {
        data class YouTubeSearchTask(val query: String, var stage: Int = 0) : AutomationTask()
        data class CalculatorTask(val expression: String) : AutomationTask()
    }

    private var activeTask: AutomationTask? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        instance = null
    }

    override fun onInterrupt() {
        activeTask = null
    }

    fun performSystemNavigation(navType: NavType) {
        when (navType) {
            NavType.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            NavType.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            NavType.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        }
    }

    fun queueYouTubeSearch(query: String) {
        activeTask = AutomationTask.YouTubeSearchTask(query)
        scheduleTaskTimeout()
        mainHandler.postDelayed({ attemptActiveTask() }, 1200)
    }

    fun queueCalculatorInput(expression: String) {
        activeTask = AutomationTask.CalculatorTask(expression)
        scheduleTaskTimeout()
        mainHandler.postDelayed({ attemptActiveTask() }, 1200)
    }

    private fun scheduleTaskTimeout() {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({ activeTask = null }, 8000)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Privacy guard: do nothing unless an explicit automation task is active
        if (activeTask == null) return
        attemptActiveTask()
    }

    private fun attemptActiveTask() {
        val root = rootInActiveWindow ?: return
        when (val task = activeTask) {
            is AutomationTask.YouTubeSearchTask -> handleYouTubeSearch(root, task)
            is AutomationTask.CalculatorTask -> handleCalculatorInput(root, task)
            null -> return
        }
    }

    private fun handleYouTubeSearch(root: AccessibilityNodeInfo, task: AutomationTask.YouTubeSearchTask) {
        val pkg = root.packageName?.toString() ?: return
        if (!pkg.contains("youtube", ignoreCase = true)) return

        if (task.stage == 0) {
            val searchBtn = findNodeByDescriptionOrText(root, listOf("Search", "সার্চ"))
            if (searchBtn != null) {
                clickNode(searchBtn)
                task.stage = 1
                mainHandler.postDelayed({ attemptActiveTask() }, 700)
            }
        } else if (task.stage == 1) {
            val editBox = findEditableNode(root)
            if (editBox != null) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, task.query)
                }
                editBox.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                task.stage = 2
                mainHandler.postDelayed({ attemptActiveTask() }, 650)
            }
        } else if (task.stage == 2) {
            var submitted = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val editBox = findEditableNode(root)
                if (editBox != null) {
                    submitted = editBox.performAction(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                    )
                }
            }
            if (!submitted) {
                val suggestion = findNodeByDescriptionOrText(root, listOf(task.query))
                if (suggestion != null) {
                    clickNode(suggestion)
                }
            }
            activeTask = null
        }
    }

    private fun handleCalculatorInput(root: AccessibilityNodeInfo, task: AutomationTask.CalculatorTask) {
        val pkg = root.packageName?.toString() ?: return
        if (!pkg.contains("calc", ignoreCase = true)) return

        activeTask = null

        val tokens = task.expression.map { ch ->
            when (ch) {
                '*' -> listOf("×", "multiply", "*")
                '/' -> listOf("÷", "divide", "/")
                '-' -> listOf("−", "minus", "-")
                '+' -> listOf("+", "plus")
                else -> listOf(ch.toString())
            }
        } + listOf(listOf("=", "equals"))

        tokens.forEachIndexed { idx, labels ->
            mainHandler.postDelayed({
                val currentRoot = rootInActiveWindow ?: return@postDelayed
                val btn = findNodeByDescriptionOrText(currentRoot, labels)
                if (btn != null) clickNode(btn)
            }, idx * 250L)
        }
    }

    private fun findEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable || node.className?.toString()?.contains("EditText") == true) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun findNodeByDescriptionOrText(
        node: AccessibilityNodeInfo,
        targets: List<String>
    ): AccessibilityNodeInfo? {
        val text = node.text?.toString()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.trim() ?: ""

        for (t in targets) {
            if (text.equals(t, ignoreCase = true) || desc.equals(t, ignoreCase = true) ||
                desc.contains(t, ignoreCase = true)
            ) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findNodeByDescriptionOrText(child, targets)
            if (found != null) return found
        }
        return null
    }

    private fun clickNode(node: AccessibilityNodeInfo) {
        var current: AccessibilityNodeInfo? = node
        while (current != null && !current.isClickable) {
            current = current.parent
        }
        current?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
}
