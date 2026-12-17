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
    private val wakeCommandReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val command = intent?.getStringExtra(JarvisWakeService.EXTRA_COMMAND).orEmpty()
            // MainActivity handles commands itself while it is visible. When another
            // app is foreground, execute the spoken app-launch request here.
            if (command.isNotBlank() && foregroundPackage != packageName) {
                launchAppFromVoice(command)
            }
        }
    }

    private fun launchAppFromVoice(raw: String) {
        fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")
        var wantedText = raw.lowercase(Locale.ROOT)
        val aliases = listOf(
            "व्हाट्सएप" to "whatsapp", "वॉट्सऐप" to "whatsapp", "व्हाट्स ऐप" to "whatsapp",
            "यूट्यूब म्यूजिक" to "youtube music", "यूट्यूब" to "youtube",
            "गूगल क्रोम" to "chrome", "क्रोम" to "chrome",
            "कैलकुलेटर" to "calculator", "गणक" to "calculator",
            "कैमरा" to "camera", "सेटिंग्स" to "settings", "सेटिंग" to "settings",
            "गैलरी" to "gallery", "फोटो" to "photos", "फाइल मैनेजर" to "file manager",
            "फाइल्स" to "files", "प्ले स्टोर" to "play store", "मैप्स" to "maps",
            "मैप" to "maps", "फोन" to "phone", "कॉन्टैक्ट्स" to "contacts",
            "संदेश" to "messages", "मैसेज" to "messages"
        )
        aliases.forEach { (spoken, canonical) -> wantedText = wantedText.replace(spoken, " $canonical ") }
        listOf("jarvis", "जार्विस", "खोल दो", "खोलो", "खोलना", "ओपन करो", "ओपन", "open",
            "launch", "start", "चालू करो", "चालू कर", "में जाओ", "पर जाओ", "जाओ", "ऐप", "app", "please")
            .forEach { wantedText = wantedText.replace(it, " ") }
        val wanted = norm(wantedText)
        if (wanted.isBlank() || wanted.contains("sabhiapp") || wanted.contains("सभीऐप")) return

        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0).distinctBy { it.activityInfo.packageName }
        val ranked = apps.mapNotNull { info ->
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
        }.sortedByDescending { it.first }
        val best = ranked.firstOrNull() ?: return
        try {
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(best.third.activityInfo.packageName, best.third.activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)
        } catch (_: Exception) { }
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen content is inspected only after an explicit command from the user.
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
