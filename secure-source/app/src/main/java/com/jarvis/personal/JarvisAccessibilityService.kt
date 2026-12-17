package com.jarvis.personal

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * This service is only queried when the user explicitly invokes a phone-control
 * command from the Jarvis app. It does not collect events or send screen data
 * to a server.
 */
class JarvisAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Deliberately do not inspect, store, or forward accessibility events.
    }

    override fun onInterrupt() {}

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun screenText(): String {
        val root = rootInActiveWindow ?: return ""
        val out = StringBuilder()

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || out.length >= MAX_SCREEN_TEXT) return

            // Never read the contents of password fields.
            if (node.isPassword) return

            val text = node.text?.toString()
            if (!text.isNullOrBlank()) {
                out.append(text.take(180)).append(". ")
            }

            for (index in 0 until node.childCount) {
                if (out.length >= MAX_SCREEN_TEXT) break
                walk(node.getChild(index))
            }
        }

        walk(root)
        return out.toString().take(MAX_SCREEN_TEXT)
    }

    private fun click(target: String): Boolean {
        if (target.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val nodes = root.findAccessibilityNodeInfosByText(target.take(80))
        for (node in nodes) {
            var current: AccessibilityNodeInfo? = node
            while (current != null) {
                if (current.isClickable) {
                    return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = current.parent
            }
        }
        return false
    }

    private fun type(value: String): Boolean {
        if (value.length > MAX_TYPED_TEXT) return false
        val root = rootInActiveWindow ?: return false
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (node.isPassword) return false
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                value
            )
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun scroll(): Boolean {
        val root = rootInActiveWindow ?: return false

        fun findScrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isScrollable) return node
            for (index in 0 until node.childCount) {
                val found = findScrollable(node.getChild(index))
                if (found != null) return found
            }
            return null
        }

        return findScrollable(root)?.performAction(
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        ) ?: false
    }

    companion object {
        private const val MAX_SCREEN_TEXT = 1600
        private const val MAX_TYPED_TEXT = 500
        @Volatile private var instance: JarvisAccessibilityService? = null

        fun readScreen(): String = instance?.screenText() ?: ""
        fun clickText(text: String): Boolean = instance?.click(text) ?: false
        fun typeText(text: String): Boolean = instance?.type(text) ?: false
        fun scrollDown(): Boolean = instance?.scroll() ?: false

        fun global(action: String): Boolean {
            val service = instance ?: return false
            return when (action) {
                "back" -> service.performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> service.performGlobalAction(GLOBAL_ACTION_HOME)
                else -> false
            }
        }
    }
}
