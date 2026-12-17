package com.jarvis.personal

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.graphics.PixelFormat
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen content is inspected only after an explicit command from the user.
    }
    override fun onInterrupt() {}
    override fun onServiceConnected() { instance = this }
    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun screenText(): String {
        val root = rootInActiveWindow ?: return ""
        val out = StringBuilder()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || out.length >= MAX_SCREEN_TEXT || node.isPassword) return
            val value = node.text?.toString()
            if (!value.isNullOrBlank()) out.append(value.take(180)).append(". ")
            for (i in 0 until node.childCount) {
                if (out.length >= MAX_SCREEN_TEXT) break
                walk(node.getChild(i))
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
                if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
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
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun scroll(direction: String): Boolean {
        val root = rootInActiveWindow ?: return false
        fun findScrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isScrollable) return node
            for (i in 0 until node.childCount) {
                val found = findScrollable(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        val node = findScrollable(root) ?: return false
        val action = if (direction == "up") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        return node.performAction(action)
    }

    companion object {
        private const val MAX_SCREEN_TEXT = 2400
        private const val MAX_TYPED_TEXT = 500
        @Volatile private var instance: JarvisAccessibilityService? = null
        fun readScreen(): String = instance?.screenText() ?: ""
        fun clickText(text: String): Boolean = instance?.click(text) ?: false
        fun typeText(text: String): Boolean = instance?.type(text) ?: false
        fun scroll(direction: String): Boolean = instance?.scroll(direction) ?: false
        fun global(action: String): Boolean {
            val service = instance ?: return false
            return when (action) {
                "back" -> service.performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> service.performGlobalAction(GLOBAL_ACTION_HOME)
                "notifications" -> service.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                "quick_settings" -> service.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                "recents" -> service.performGlobalAction(GLOBAL_ACTION_RECENTS)
                "power" -> service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                "lock" -> if (android.os.Build.VERSION.SDK_INT >= 28) service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) else false
                else -> false
            }
        }
    }
}
