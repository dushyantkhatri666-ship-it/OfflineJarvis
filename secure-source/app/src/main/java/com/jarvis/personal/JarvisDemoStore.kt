package com.jarvis.personal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * User-initiated demonstration recipes.
 * Stores only app package, resource IDs and view classes; never text, screenshots,
 * typed values, passwords, messages or coordinates.
 */
object JarvisDemoStore {
    private const val PREFS = "jarvis_demo_learning"
    private const val KEY_ACTIVE = "active"
    private const val KEY_NAME = "active_name"
    private const val KEY_PACKAGE = "active_package"
    private const val KEY_STEPS = "active_steps"
    private const val KEY_RECIPES = "recipes"
    private const val MAX_STEPS = 15
    private const val MAX_RECIPES = 20
    private val blockedWords = listOf(
        "password", "passcode", "pin", "otp", "delete", "remove", "send",
        "submit", "pay", "purchase", "buy", "transfer", "logout", "signout",
        "checkout", "call", "message", "share"
    )

    data class Recipe(val id: String, val name: String, val packageName: String, val steps: List<Step>)
    data class Step(val viewId: String, val className: String)

    fun start(context: Context, name: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ACTIVE, true)
            .putString(KEY_NAME, name.trim().take(50))
            .remove(KEY_PACKAGE)
            .putString(KEY_STEPS, "[]")
            .apply()
    }

    fun isRecording(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ACTIVE, false)

    fun recordClick(context: Context, packageName: String, viewId: String, className: String, label: String): Boolean {
        if (!isRecording(context) || packageName.isBlank() || packageName == context.packageName) return false
        if (viewId.isBlank() || viewId.length > 100 || className.isBlank()) return false
        val id = viewId.substringAfterLast('/').lowercase()
        val safeLabel = label.lowercase()
        if (blockedWords.any { id.contains(it) || safeLabel.contains(it) }) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val currentPackage = prefs.getString(KEY_PACKAGE, null)
        if (currentPackage != null && currentPackage != packageName) return false
        val steps = try { JSONArray(prefs.getString(KEY_STEPS, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        if (steps.length() >= MAX_STEPS) return false
        val safeClass = className.substringAfterLast('.').take(60)
        val last = if (steps.length() > 0) steps.optJSONObject(steps.length() - 1) else null
        if (last != null && last.optString("id") == id && last.optString("class") == safeClass) return false
        steps.put(JSONObject().put("id", id).put("class", safeClass))
        prefs.edit().putString(KEY_PACKAGE, packageName).putString(KEY_STEPS, steps.toString()).apply()
        return true
    }

    fun stop(context: Context): Recipe? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val name = prefs.getString(KEY_NAME, null).orEmpty()
        val packageName = prefs.getString(KEY_PACKAGE, null).orEmpty()
        val stepsJson = try { JSONArray(prefs.getString(KEY_STEPS, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        prefs.edit().putBoolean(KEY_ACTIVE, false).apply()
        if (name.isBlank() || packageName.isBlank() || stepsJson.length() < 2) return null
        val steps = (0 until stepsJson.length()).mapNotNull { i ->
            val item = stepsJson.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optString("id")
            val cls = item.optString("class")
            if (id.isBlank() || cls.isBlank()) null else Step(id, cls)
        }
        if (steps.size < 2) return null
        val recipe = Recipe(System.currentTimeMillis().toString(), name, packageName, steps)
        val all = try { JSONArray(prefs.getString(KEY_RECIPES, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val updated = JSONArray().put(JSONObject()
            .put("id", recipe.id).put("name", recipe.name).put("package", recipe.packageName)
            .put("steps", JSONArray().apply { recipe.steps.forEach { put(JSONObject().put("id", it.viewId).put("class", it.className)) } }))
        for (i in 0 until minOf(all.length(), MAX_RECIPES - 1)) updated.put(all.getJSONObject(i))
        prefs.edit().putString(KEY_RECIPES, updated.toString()).apply()
        return recipe
    }

    fun recipes(context: Context): List<Recipe> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val all = try { JSONArray(prefs.getString(KEY_RECIPES, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        return (0 until all.length()).mapNotNull { i ->
            val item = all.optJSONObject(i) ?: return@mapNotNull null
            val arr = item.optJSONArray("steps") ?: JSONArray()
            val steps = (0 until arr.length()).mapNotNull { j ->
                val step = arr.optJSONObject(j) ?: return@mapNotNull null
                val id = step.optString("id")
                val cls = step.optString("class")
                if (id.isBlank() || cls.isBlank()) null else Step(id, cls)
            }
            if (steps.size < 2) null else Recipe(item.optString("id"), item.optString("name"), item.optString("package"), steps)
        }
    }

    fun get(context: Context, id: String): Recipe? = recipes(context).firstOrNull { it.id == id }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
