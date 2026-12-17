package com.jarvis.personal

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import java.util.Locale
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisAccessibilityService : AccessibilityService() {
    private var foregroundPackage: String = ""
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val wakeCommandReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val command = intent?.getStringExtra(JarvisWakeService.EXTRA_COMMAND).orEmpty()
            // The foreground Activity handles its own broadcast; this path handles commands
            // while Jarvis is in the background.
            if (command.isNotBlank() && foregroundPackage != packageName) {
                executeVoiceCommand(command)
            }
        }
    }

    private data class AppRequest(val appName: String, val searchText: String)

    private fun executeVoiceCommand(raw: String): Boolean {
        val request = parseAppRequest(raw) ?: return false
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0).distinctBy { it.activityInfo.packageName }
        fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")
        val wanted = norm(request.appName)
        val match = apps.mapNotNull { info ->
            val label = info.loadLabel(packageManager).toString()
            val labelKey = norm(label)
            val packageKey = norm(info.activityInfo.packageName.substringAfterLast('.'))
            val score = when {
                labelKey == wanted || packageKey == wanted -> 120
                labelKey.startsWith(wanted) -> 100
                labelKey.contains(wanted) -> 90
                packageKey.contains(wanted) -> 75
                else -> 0
            }
            if (score > 0) Triple(score, label, info) else null
        }.maxByOrNull { it.first } ?: return false
        try {
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(match.third.activityInfo.packageName, match.third.activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)
            if (request.searchText.isNotBlank()) {
                mainHandler.postDelayed({ performInAppSearch(request.searchText) }, 1800)
            }
            return true
        } catch (_: Exception) { return false }
    }

    private fun parseAppRequest(raw: String): AppRequest? {
        val text = raw.lowercase(Locale.ROOT)
        val appAliases = listOf(
            "यूट्यूब म्यूजिक" to "youtubemusic", "youtube music" to "youtubemusic",
            "यूट्यूब" to "youtube", "youtube" to "youtube",
            "व्हाट्सएप" to "whatsapp", "वॉट्सऐप" to "whatsapp", "whatsapp" to "whatsapp",
            "गूगल क्रोम" to "chrome", "क्रोम" to "chrome", "chrome" to "chrome",
            "प्ले स्टोर" to "playstore", "play store" to "playstore",
            "कैमरा" to "camera", "camera" to "camera",
            "गैलरी" to "gallery", "gallery" to "gallery",
            "सेटिंग्स" to "settings", "सेटिंग" to "settings", "settings" to "settings"
        )
        val matchedAlias = appAliases.firstOrNull { text.contains(it.first) }
            ?: packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
            ).asSequence()
                .map { it.loadLabel(packageManager).toString().trim() }
                .filter { it.length >= 2 && text.contains(it.lowercase(Locale.ROOT)) }
                .maxByOrNull { it.length }
                ?.let { it to it }
            ?: return null
        val app = matchedAlias.second

        val suffixMarkers = listOf("search for", "find", "search", "सर्च", "खोज")
        val prefixMarkers = listOf("search karo", "search kar", "सर्च करो", "सर्च कर",
            "खोज करो", "खोज कर", "ढूंढो", "ढूँढो", "खोजो")
        var searchText = ""
        val prefixMatch = prefixMarkers.mapNotNull { marker ->
            val index = text.indexOf(marker)
            if (index >= 0) Triple(index, marker.length, marker) else null
        }.minByOrNull { it.first }
        if (prefixMatch != null) {
            searchText = text.substring(0, prefixMatch.first)
        } else {
            val suffixMatch = suffixMarkers.mapNotNull { marker ->
                val index = text.indexOf(marker)
                if (index >= 0) Triple(index, marker.length, marker) else null
            }.minByOrNull { it.first }
            if (suffixMatch != null) {
                searchText = text.substring(suffixMatch.first + suffixMatch.second)
                // If "search" is the last word, the requested title usually comes before it.
                if (searchText.isBlank() && suffixMatch.third == "search") {
                    searchText = text.substring(0, suffixMatch.first)
                }
            }
        }

        val removable = listOf(
            matchedAlias.first, "खोलकर", "खोल कर", "खोलो", "खोल दो", "खोलना",
            "उसमें", "उस मे", "उस पर", "में", "पर", "ऐप", "app", "करो", "कर",
            "please", "jarvis", "जार्विस", "youtube", "search", "सर्च", "खोज"
        )
        removable.forEach { word -> searchText = searchText.replace(word, " ") }
        searchText = searchText.replace(Regex("\\s+"), " ").trim()
        return AppRequest(app, searchText)
    }

    private fun performInAppSearch(query: String, attempt: Int = 0) {
        if (query.isBlank() || attempt >= 12) return
        val root = rootInActiveWindow
        if (root == null) {
            mainHandler.postDelayed({ performInAppSearch(query, attempt + 1) }, 500)
            return
        }
        fun find(node: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            if (node == null) return null
            if (predicate(node)) return node
            for (i in 0 until node.childCount) {
                val found = find(node.getChild(i), predicate)
                if (found != null) return found
            }
            return null
        }
        val searchLabels = listOf("search", "खोज", "सर्च", "ढूंढ")
        val searchControl = find(root) { node ->
            val label = (node.text?.toString().orEmpty() + " " +
                node.contentDescription?.toString().orEmpty() + " " +
                node.hintText?.toString().orEmpty()).lowercase(Locale.ROOT)
            node.isClickable && searchLabels.any { label.contains(it) }
        }
        if (searchControl != null && searchControl.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            mainHandler.postDelayed({ enterSearchText(query) }, 700)
        } else {
            enterSearchText(query, attempt)
        }
    }

    private fun enterSearchText(query: String, attempt: Int = 0) {
        if (attempt >= 12) return
        val root = rootInActiveWindow
        if (root == null) {
            mainHandler.postDelayed({ enterSearchText(query, attempt + 1) }, 500)
            return
        }
        fun findEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isEditable && !node.isPassword) return node
            for (i in 0 until node.childCount) {
                val found = findEditable(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findEditable(root)
        if (field == null) {
            mainHandler.postDelayed({ enterSearchText(query, attempt + 1) }, 500)
            return
        }
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query.take(160))
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            mainHandler.postDelayed({ enterSearchText(query, attempt + 1) }, 500)
            return
        }
        mainHandler.postDelayed({ submitInAppSearch(query) }, 800)
    }

    private fun submitInAppSearch(query: String, attempt: Int = 0) {
        if (attempt >= 8) return
        val root = rootInActiveWindow ?: run {
            mainHandler.postDelayed({ submitInAppSearch(query, attempt + 1) }, 400)
            return
        }
        fun findButton(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val label = (node.text?.toString().orEmpty() + " " +
                node.contentDescription?.toString().orEmpty() + " " +
                node.hintText?.toString().orEmpty()).lowercase(Locale.ROOT)
            if (node.isClickable && listOf("search", "खोजें", "सर्च").any { label.contains(it) }) return node
            for (i in 0 until node.childCount) {
                val found = findButton(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        val button = findButton(root)
        if (button != null && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        mainHandler.postDelayed({ submitInAppSearch(query, attempt + 1) }, 400)
    }

    override fun onInterrupt() {}
    override fun onServiceConnected() {
        instance = this
        val filter = IntentFilter(JarvisWakeService.ACTION_COMMAND)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(wakeCommandReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(wakeCommandReceiver, filter)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.packageName?.toString()?.let { foregroundPackage = it }
    }
    override fun onDestroy() {
        try { unregisterReceiver(wakeCommandReceiver) } catch (_: Exception) {}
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
        fun executeCommand(raw: String): Boolean = instance?.executeVoiceCommand(raw) ?: false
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
