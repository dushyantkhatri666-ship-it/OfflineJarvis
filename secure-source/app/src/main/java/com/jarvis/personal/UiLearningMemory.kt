package com.jarvis.personal

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Learns UI structure only; never stores visible text, messages, passwords or typed values. */
object UiLearningMemory {
    private const val PREFS = "jarvis_ui_learning"
    private const val KEY_APPS = "learned_apps"
    private const val MAX_APPS = 60
    private const val MAX_SCREENS_PER_APP = 12
    private const val MAX_NODES = 100

    fun observe(context: Context, packageName: String, root: AccessibilityNodeInfo) {
        if (packageName.isBlank() || packageName == context.packageName) return
        try {
            val nodes = JSONArray()
            val signatureParts = ArrayList<String>()
            fun walk(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || nodes.length() >= MAX_NODES || depth > 12 || node.isPassword) return
                val className = node.className?.toString()?.substringAfterLast(".") ?: "View"
                val rawId = try { node.viewIdResourceName.orEmpty().substringAfterLast("/") } catch (_: Exception) { "" }
                val safeId = rawId.take(80).filter { it.isLetterOrDigit() || it == '_' }
                val rect = Rect()
                node.getBoundsInScreen(rect)
                nodes.put(JSONObject()
                    .put("class", className.take(50)).put("id", safeId)
                    .put("click", node.isClickable).put("edit", node.isEditable)
                    .put("scroll", node.isScrollable).put("check", node.isCheckable)
                    .put("depth", depth).put("x", (rect.centerX() / 40).coerceIn(0, 30))
                    .put("y", (rect.centerY() / 40).coerceIn(0, 60)))
                signatureParts.add(className + "|" + safeId + "|" + node.isClickable + "|" + node.isEditable + "|" + node.isScrollable)
                for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
            }
            walk(root, 0)
            if (nodes.length() == 0) return
            val signature = sha256(signatureParts.joinToString(";"))
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val all = try { JSONObject(prefs.getString(KEY_APPS, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
            val app = all.optJSONObject(packageName) ?: JSONObject()
            val screens = app.optJSONArray("screens") ?: JSONArray()
            val known = (0 until screens.length()).any { screens.optJSONObject(it)?.optString("signature") == signature }
            if (!known) {
                val updated = JSONArray()
                updated.put(JSONObject().put("signature", signature).put("learnedAt", System.currentTimeMillis()).put("nodes", nodes))
                for (i in 0 until minOf(screens.length(), MAX_SCREENS_PER_APP - 1)) screens.optJSONObject(i)?.let { updated.put(it) }
                app.put("screens", updated)
            }
            app.put("lastSeen", System.currentTimeMillis())
            app.put("screenCount", app.optInt("screenCount", 0) + if (known) 0 else 1)
            all.put(packageName, app)
            if (all.length() > MAX_APPS) {
                val oldest = all.keys().asSequence().toList().minByOrNull { all.optJSONObject(it)?.optLong("lastSeen", 0L) ?: 0L }
                if (oldest != null && oldest != packageName) all.remove(oldest)
            }
            prefs.edit().putString(KEY_APPS, all.toString()).apply()
        } catch (_: Exception) { }
    }

    fun noteAction(context: Context, packageName: String, action: String, success: Boolean) {
        if (packageName.isBlank() || packageName == context.packageName) return
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val all = JSONObject(prefs.getString(KEY_APPS, "{}") ?: "{}")
            val app = all.optJSONObject(packageName) ?: JSONObject()
            val actions = app.optJSONObject("actions") ?: JSONObject()
            val stats = actions.optJSONObject(action) ?: JSONObject()
            val key = if (success) "success" else "failed"
            stats.put(key, stats.optInt(key, 0) + 1)
            actions.put(action, stats)
            app.put("actions", actions).put("lastSeen", System.currentTimeMillis())
            all.put(packageName, app)
            prefs.edit().putString(KEY_APPS, all.toString()).apply()
        } catch (_: Exception) { }
    }

    fun learnedEditableIds(context: Context, packageName: String): Set<String> {
        return try {
            val all = JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_APPS, "{}") ?: "{}")
            val screens = all.optJSONObject(packageName)?.optJSONArray("screens") ?: return emptySet()
            val ids = LinkedHashSet<String>()
            for (i in 0 until screens.length()) {
                val nodes = screens.optJSONObject(i)?.optJSONArray("nodes") ?: continue
                for (j in 0 until nodes.length()) {
                    val node = nodes.optJSONObject(j) ?: continue
                    val id = node.optString("id")
                    if (node.optBoolean("edit") && id.isNotBlank()) ids.add(id)
                }
            }
            ids
        } catch (_: Exception) { emptySet() }
    }

    fun learnedClickableIds(context: Context, packageName: String): Set<String> {
        return try {
            val all = JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_APPS, "{}") ?: "{}")
            val screens = all.optJSONObject(packageName)?.optJSONArray("screens") ?: return emptySet()
            val ids = LinkedHashSet<String>()
            for (i in 0 until screens.length()) {
                val nodes = screens.optJSONObject(i)?.optJSONArray("nodes") ?: continue
                for (j in 0 until nodes.length()) {
                    val node = nodes.optJSONObject(j) ?: continue
                    val id = node.optString("id")
                    if (node.optBoolean("click") && id.isNotBlank()) ids.add(id)
                }
            }
            ids
        } catch (_: Exception) { emptySet() }
    }

    data class LearnedApp(
        val packageName: String,
        val screenCount: Int,
        val clickableIds: Int,
        val editableIds: Int,
        val lastSeen: Long
    )

    /** Lists only package names and UI structure counts; no screen text is retained. */
    fun learnedApps(context: Context): List<LearnedApp> {
        return try {
            val all = JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_APPS, "{}") ?: "{}")
            all.keys().asSequence().mapNotNull { packageName ->
                val app = all.optJSONObject(packageName) ?: return@mapNotNull null
                val screens = app.optJSONArray("screens") ?: JSONArray()
                val clickIds = LinkedHashSet<String>()
                val editIds = LinkedHashSet<String>()
                for (i in 0 until screens.length()) {
                    val nodes = screens.optJSONObject(i)?.optJSONArray("nodes") ?: continue
                    for (j in 0 until nodes.length()) {
                        val node = nodes.optJSONObject(j) ?: continue
                        val id = node.optString("id")
                        if (id.isNotBlank() && node.optBoolean("click")) clickIds.add(id)
                        if (id.isNotBlank() && node.optBoolean("edit")) editIds.add(id)
                    }
                }
                LearnedApp(packageName, screens.length(), clickIds.size, editIds.size, app.optLong("lastSeen", 0L))
            }.sortedByDescending { it.lastSeen }.toList()
        } catch (_: Exception) { emptyList() }
    }

    fun describe(context: Context, packageName: String): String {
        return try {
            val all = JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_APPS, "{}") ?: "{}")
            val app = all.optJSONObject(packageName)
            if (app == null) "इस ऐप का layout अभी सीख रहा हूँ"
            else {
                val count = app.optJSONArray("screens")?.length() ?: 0
                "इस ऐप के " + count + " अलग स्क्रीन लेआउट लोकल रूप से सीखे हैं"
            }
        } catch (_: Exception) { "लोकल UI learning उपलब्ध है" }
    }

    fun clear(context: Context) { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_APPS).apply() }

    private fun sha256(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}