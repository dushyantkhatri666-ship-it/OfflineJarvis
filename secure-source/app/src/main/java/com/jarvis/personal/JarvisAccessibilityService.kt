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
import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisAccessibilityService : AccessibilityService() {
    private var foregroundPackage: String = ""
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val learningStore by lazy { JarvisLearningStore(this) }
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
        val heard = raw.trim()
        if (heard.isBlank()) return false
        // Apply only explicit corrections taught by the user; never guess a rewrite.
        val command = learningStore.correctedCommand(heard) ?: heard
        val lower = command.lowercase(Locale.ROOT)

        if (isWebSearchRequest(lower)) {
            val term = extractWebSearchQuery(command)
            if (term.isBlank()) { feedback("क्या खोज करना है, बताइए।"); return true }
            return try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(term)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                feedback("इंटरनेट पर खोज खोल रहा हूँ: " + term)
                true
            } catch (_: Exception) {
                feedback("वेब ब्राउज़र नहीं खुल पाया।")
                false
            }
        }

        val request = parseAppRequest(command)
        if (request != null) {
            val asksYouTubeSearch = request.appName == "youtube" &&
                listOf("search", "सर्च", "खोज", "ढूंढ", "ढूँढ", "तलाश").any { lower.contains(it) }
            if (asksYouTubeSearch) {
                if (request.searchText.isBlank()) {
                    feedback("YouTube पर क्या खोजूँ? वीडियो या चैनल का नाम बताइए।")
                    return true
                }
                return try {
                    val url = "https://www.youtube.com/results?search_query=" + Uri.encode(request.searchText)
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    feedback("YouTube पर खोज रहा हूँ: " + request.searchText)
                    true
                } catch (_: Exception) {
                    feedback("YouTube Search नहीं खुल पाया।")
                    false
                }
            }
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packageManager.queryIntentActivities(launcher, 0).distinctBy { it.activityInfo.packageName }
            fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")
            val wantedKeys = AppKnowledge.appNameCandidates(request.appName).map { norm(it) }
            val match = apps.mapNotNull { info ->
                val label = info.loadLabel(packageManager).toString()
                val labelKey = norm(label)
                val packageKey = norm(info.activityInfo.packageName.substringAfterLast('.'))
                val exact = wantedKeys.any { it == labelKey || it == packageKey }
                val starts = wantedKeys.any { labelKey.startsWith(it) || packageKey.startsWith(it) }
                val contains = wantedKeys.any { labelKey.contains(it) || packageKey.contains(it) }
                val score = when {
                    exact -> 120
                    starts -> 100
                    contains -> 75
                    else -> 0
                }
                if (score > 0) Triple(score, label, info) else null
            }.maxByOrNull { it.first }
            if (match == null) {
                feedback("माँगा गया ऐप नहीं मिला।")
                return false
            }
            return try {
                val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(match.third.activityInfo.packageName, match.third.activityInfo.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
                feedback(if (request.searchText.isBlank()) match.second + " खोल रहा हूँ।"
                    else match.second + " खोलकर " + request.searchText + " खोजने की कोशिश करूँगा।")
                if (request.searchText.isNotBlank()) {
                    mainHandler.postDelayed({
                        if (request.appName == "filemanager") {
                            performFileFolderNavigation(request.searchText)
                        } else {
                            performInAppSearch(request.searchText, match.third.activityInfo.packageName)
                        }
                    }, 1800)
                }
                true
            } catch (_: Exception) {
                feedback("ऐप नहीं खुल पाया।")
                false
            }
        }

        when {
            lower.contains("वापस") || lower == "back" -> {
                feedback(if (performGlobalAction(GLOBAL_ACTION_BACK)) "वापस जा रहा हूँ।" else "Back नहीं कर पाया।")
            }
            lower.contains("होम स्क्रीन") || lower == "home" || lower == "होम" ->
                feedback(if (performGlobalAction(GLOBAL_ACTION_HOME)) "होम स्क्रीन खोल रहा हूँ।" else "Home नहीं खुल पाया।")
            lower.contains("स्क्रीन पढ़") || lower.contains("स्क्रीन पर क्या") ||
                lower.contains("क्या दिख") || lower.contains("read screen") -> {
                val visibleText = screenText()
                feedback(if (visibleText.isBlank()) "इस स्क्रीन का टेक्स्ट पढ़ नहीं पाया।"
                    else "स्क्रीन पर टेक्स्ट मिला। उसे सुरक्षित रूप से देखने के लिए Jarvis ऐप खोलें।")
            }
            lower.startsWith("क्लिक ") || lower.startsWith("दबाओ ") ||
                lower.startsWith("click ") || lower.startsWith("tap text ") -> {
                val target = when {
                    lower.startsWith("tap text ") -> command.substring("tap text ".length).trim()
                    lower.startsWith("click text ") -> command.substring("click text ".length).trim()
                    lower.startsWith("click ") -> command.substring("click ".length).trim()
                    else -> command.substringAfter(' ').trim()
                }
                feedback(if (target.isNotBlank() && click(target)) target + " पर क्लिक कर दिया।" else target + " स्क्रीन पर नहीं मिला।")
            }
            VoiceTextCommand.isCommand(command) -> {
                val value = VoiceTextCommand.extract(command)
                feedback(if (value.isNotBlank() && type(value)) "टेक्स्ट भर दिया।" else "टेक्स्ट नहीं भर पाया।")
            }
            lower.contains("नीचे स्क्रॉल") || lower.contains("scroll down") || lower.contains("नीचे जाओ") ->
                feedback(if (scroll("down")) "नीचे स्क्रॉल किया।" else "स्क्रॉल नहीं हो पाया।")
            lower.contains("ऊपर स्क्रॉल") || lower.contains("scroll up") || lower.contains("ऊपर जाओ") ->
                feedback(if (scroll("up")) "ऊपर स्क्रॉल किया।" else "स्क्रॉल नहीं हो पाया।")
            lower.contains("notification") || lower.contains("नोटिफिकेशन") || lower.contains("सूचना पैनल") ->
                feedback(if (performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)) "नोटिफिकेशन खोल रहा हूँ।" else "नोटिफिकेशन नहीं खुले।")
            lower.contains("quick settings") || lower.contains("क्विक सेटिंग") ->
                feedback(if (performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)) "क्विक सेटिंग खोल रहा हूँ।" else "क्विक सेटिंग नहीं खुली।")
            lower.contains("recent apps") || lower.contains("हाल के ऐप") ->
                feedback(if (performGlobalAction(GLOBAL_ACTION_RECENTS)) "हाल के ऐप खोल रहा हूँ।" else "Recent Apps नहीं खुले।")
            lower.contains("power menu") || lower.contains("पावर मेन्यू") ->
                feedback(if (performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)) "पावर मेन्यू खोल रहा हूँ।" else "पावर मेन्यू नहीं खुला।")
            lower.contains("lock screen") || lower.contains("फोन लॉक") ->
                feedback(if (Build.VERSION.SDK_INT >= 28 && performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)) "फोन लॉक कर रहा हूँ।" else "फोन लॉक नहीं कर पाया।")
            lower.contains("समय") || lower == "time" -> {
                val time = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(Date())
                feedback("अभी समय है " + time)
            }
            lower.startsWith("याद रखो ") || lower.startsWith("याद रखना ") || lower.startsWith("remember ") -> {
                val fact = command.substringAfter(' ').trim()
                if (fact.isNotBlank()) {
                    val prefs = getSharedPreferences("jarvis_settings", MODE_PRIVATE)
                    val memories = prefs.getStringSet("memories", emptySet())?.toMutableSet() ?: mutableSetOf()
                    memories.add(fact.take(240))
                    prefs.edit().putStringSet("memories", memories).apply()
                    feedback("यह बात लोकल मेमोरी में सेव कर ली।")
                } else feedback("क्या याद रखना है?")
            }
            else -> feedback("इस कमांड के लिए Jarvis ऐप खोलें। Online AI सवाल ऐप के अंदर चलेंगे।")
        }
        return true
    }

    private fun isWebSearchRequest(command: String): Boolean =
        listOf("internet par search", "internet me search", "web search",
            "google par search", "google me search", "गूगल पर सर्च", "गूगल में सर्च",
            "इंटरनेट पर सर्च", "इंटरनेट में सर्च", "नेट पर खोज", "वेब पर खोज")
            .any { command.contains(it) }

    private fun extractWebSearchQuery(raw: String): String {
        var value = raw
        listOf("internet par search karo", "internet me search karo", "web search karo",
            "google par search karo", "google me search karo", "गूगल पर सर्च करो",
            "गूगल में सर्च करो", "इंटरनेट पर सर्च करो", "इंटरनेट में सर्च करो",
            "नेट पर खोजो", "वेब पर खोजो").forEach {
            value = value.replace(it, " ", ignoreCase = true)
        }
        return value.replace(Regex("\\s+"), " ").trim()
    }

    private fun feedback(message: String) {
        sendBroadcast(Intent(JarvisWakeService.ACTION_FEEDBACK)
            .setPackage(packageName)
            .putExtra(JarvisWakeService.EXTRA_FEEDBACK, message.take(220)))
    }

    // Handles Hindi/Hinglish app-open plus in-app search requests.
    private fun parseAppRequest(raw: String): AppRequest? {
        val text = raw.lowercase(Locale.ROOT).trim()
        val hasAction = listOf(
            "खोल", "खोलो", "खोल दो", "kholo", "khol", "ओपन", "open", "launch", "start",
            "जाओ", "search", "सर्च", "खोज", "ढूंढ", "ढूँढ", "dhoondo", "dhundo", "talash", "तलाश"
        ).any { text.contains(it) }
        if (!hasAction) return null

        val appAliases = AppKnowledge.aliases.sortedByDescending { it.first.length }
        val matchedAlias = appAliases.firstOrNull { text.contains(it.first.lowercase(Locale.ROOT)) }
            ?: packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
            ).asSequence()
                .map { it.loadLabel(packageManager).toString().trim() }
                .filter { it.length >= 2 && text.contains(it.lowercase(Locale.ROOT)) }
                .maxByOrNull { it.length }
                ?.lowercase(Locale.ROOT)
                ?.let { it to it }
            ?: return null

        val app = matchedAlias.second
        val markerRegex = Regex(
            "(?:search|सर्च|खोज|ढूंढो|ढूँढो|खोजो|dhoondo|dhundo|talash|तलाश)\\s*(?:(?:for|karo|kar|करो|कर)\\s*)?",
            RegexOption.IGNORE_CASE
        )
        val marker = markerRegex.find(text)
        var searchText = if (marker != null) {
            text.substring(marker.range.last + 1)
        } else {
            ""
        }

        // Also support the reverse wording: "Tarak Mehta YouTube par search karo".
        if (searchText.isBlank() && marker != null) {
            searchText = text.substring(0, marker.range.first)
        }

        val removablePhrases = listOf(
            matchedAlias.first.lowercase(Locale.ROOT), app.lowercase(Locale.ROOT),
            "youtube", "यूट्यूब", "खोलकर", "खोल कर", "खोलो", "खोल दो", "खोलना",
            "kholo", "khol", "open", "launch", "start", "aur", "and", "usme", "us mein",
            "me", "mein", "mein jaakar", "mein jaake", "jaakar", "ja ke", "jaake", "par", "pe", "on", "in", "for", "to",
            "ke andar", "ke bheetar", "uske andar", "uske bheetar", "usme jaake",
            "में जाकर", "में जाके", "जाकर", "जाके", "के अंदर", "के भीतर", "उसके अंदर", "उसके भीतर",
            "उसमें", "उस मे", "उस पर", "इसमें", "इस मे", "में", "पर", "ऐप", "app",
            "please", "jarvis", "जार्विस"
        ).distinct()
        removablePhrases.sortedByDescending { it.length }.forEach { phrase ->
            searchText = searchText.replace(Regex("(?<![\\p{L}\\p{N}])" +
                Regex.escape(phrase) + "(?![\\p{L}\\p{N}])"), " ")
        }

        // Remove trailing actions that describe what to do after search results appear.
        searchText = searchText.replace(
            Regex("\\b(?:and\\s+)?(?:click|tap|open)\\s+(?:on\\s+)?(?:the\\s+)?(?:first|top)\\s+(?:video|result).*?$"),
            " "
        ).replace(
            Regex("\\b(?:aur\\s+)?(?:pahle|pehle|pehla|पहले|पहला)\\s+(?:video|वीडियो|result|नतीजे).*?$"),
            " "
        ).replace(
            Regex("\\b(?:click|tap|दबाओ|क्लिक)\\s+(?:the\\s+)?(?:first|पहले).*?$"),
            " "
        )
        searchText = searchText
            .replace(Regex("\\b(?:karo|kar|करो|कर)\\b"), " ")
            .replace(Regex("[,;:]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (app == "filemanager") {
            AppKnowledge.fileFolderFor(text)?.let { searchText = it }
        }
        return AppRequest(app, searchText)
    }

    private fun performInAppSearch(query: String, targetPackage: String, attempt: Int = 0) {
        if (query.isBlank() || attempt >= 12) return
        if (foregroundPackage != targetPackage) {
            mainHandler.postDelayed({ performInAppSearch(query, targetPackage, attempt + 1) }, 500)
            return
        }
        val root = rootInActiveWindow
        if (root == null) {
            mainHandler.postDelayed({ performInAppSearch(query, targetPackage, attempt + 1) }, 500)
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
        // Prefer the actual editable search field. Never click a generic "search"
        // control here: YouTube also exposes a separate voice-search microphone.
        val editField = find(root) { node ->
            if (!node.isEditable || node.isPassword) return@find false
            val label = (node.text?.toString().orEmpty() + " " +
                node.contentDescription?.toString().orEmpty() + " " +
                node.hintText?.toString().orEmpty() + " " +
                node.viewIdResourceName.orEmpty()).lowercase(Locale.ROOT)
            label.contains("search") || label.contains("खोज") || label.contains("सर्च") ||
                label.contains("search_edit_text")
        }
        if (editField != null) {
            enterSearchText(query)
        } else {
            val searchControl = find(root) { node ->
                val label = (node.text?.toString().orEmpty() + " " +
                    node.contentDescription?.toString().orEmpty() + " " +
                    node.hintText?.toString().orEmpty() + " " +
                    node.viewIdResourceName.orEmpty()).trim().lowercase(Locale.ROOT)
                val voiceControl = listOf("voice", "microphone", "mic", "आवाज़", "आवाज", "माइक")
                    .any { label.contains(it) }
                val exactSearch = label == "search" || label == "खोज" || label == "सर्च" ||
                    label.endsWith(":id/search") || label.endsWith(":id/menu_search")
                node.isClickable && !voiceControl && exactSearch
            }
            if (searchControl != null && searchControl.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                mainHandler.postDelayed({ enterSearchText(query) }, 700)
            } else {
                mainHandler.postDelayed({ performInAppSearch(query, targetPackage, attempt + 1) }, 500)
            }
        }
    }

    private fun performFileFolderNavigation(folder: String, attempt: Int = 0) {
        val segments = folder.split('/').filter { it.isNotBlank() }
        fun openLevel(index: Int, retries: Int) {
            if (index >= segments.size) {
                feedback(folder + " फ़ोल्डर खोल दिया।")
                return
            }
            if (retries >= 8) {
                feedback("इस File Manager स्क्रीन पर " + segments[index] + " फ़ोल्डर नहीं मिला।")
                return
            }
            val labels = AppKnowledge.fileFolderLabels(segments[index])
            if (labels.any { click(it) }) {
                mainHandler.postDelayed({ openLevel(index + 1, 0) }, 700)
            } else {
                if (retries == 0) {
                    click("Internal storage") || click("Phone storage") || click("आंतरिक संग्रहण")
                }
                mainHandler.postDelayed({ openLevel(index, retries + 1) }, 650)
            }
        }
        openLevel(0, attempt)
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
        val learnedIds = UiLearningMemory.learnedEditableIds(this, foregroundPackage)
        fun findLearnedEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val id = try { node.viewIdResourceName.orEmpty().substringAfterLast('/') } catch (_: Exception) { "" }
            if (id in learnedIds && node.isEditable && !node.isPassword) return node
            for (i in 0 until node.childCount) {
                val found = findLearnedEditable(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        fun isSearchField(node: AccessibilityNodeInfo): Boolean {
            val label = (node.text?.toString().orEmpty() + " " +
                node.contentDescription?.toString().orEmpty() + " " +
                node.hintText?.toString().orEmpty() + " " +
                node.viewIdResourceName.orEmpty()).lowercase(Locale.ROOT)
            return listOf("search", "youtube", "खोज", "सर्च").any { label.contains(it) }
        }
        fun findSearchEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || node.isPassword) return null
            if (node.isEditable && isSearchField(node)) return node
            for (i in 0 until node.childCount) {
                val found = findSearchEditable(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        fun countEditable(node: AccessibilityNodeInfo?): Int {
            if (node == null || node.isPassword) return 0
            var count = if (node.isEditable) 1 else 0
            for (i in 0 until node.childCount) count += countEditable(node.getChild(i))
            return count
        }
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val learned = findLearnedEditable(root)
        val searchField = findSearchEditable(root)
        // Never type into an arbitrary field when the screen has multiple inputs.
        val field = searchField
            ?: focused?.takeIf { it.isEditable && !it.isPassword && countEditable(root) == 1 }
            ?: learned?.takeIf { countEditable(root) == 1 }
            ?: findEditable(root)?.takeIf { countEditable(root) == 1 }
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
        if (attempt >= 8) {
            feedback("सर्च टेक्स्ट भर दिया है, लेकिन कीबोर्ड का Search बटन नहीं मिला।")
            return
        }

        fun findAction(root: AccessibilityNodeInfo?, keyboardOnly: Boolean): AccessibilityNodeInfo? {
            if (root == null) return null
            fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null || node.isPassword) return null
                val label = (node.text?.toString().orEmpty() + " " +
                    node.contentDescription?.toString().orEmpty() + " " +
                    node.hintText?.toString().orEmpty() + " " +
                    node.viewIdResourceName.orEmpty()).trim().lowercase(Locale.ROOT)
                val voiceControl = listOf(
                    "voice", "microphone", "mic", "voice_search", "search_with_voice",
                    "आवाज़", "आवाज", "माइक"
                ).any { label.contains(it) }
                val exactAction = label == "search" || label == "go" || label == "enter" ||
                    label == "खोज" || label == "खोजें" || label == "सर्च" ||
                    label.endsWith(":id/ime_action_search") ||
                    label.endsWith(":id/keyboard_search")
                val knownAppSearch = !keyboardOnly && (
                    label.contains("search_button") || label.contains("search_submit") ||
                        label.endsWith(":id/search") || label.endsWith(":id/menu_search")
                    )
                if (node.isClickable && !node.isEditable && !voiceControl &&
                    (exactAction || knownAppSearch)) return node
                for (i in 0 until node.childCount) {
                    val found = walk(node.getChild(i))
                    if (found != null) return found
                }
                return null
            }
            return walk(root)
        }

        // First target the keyboard's own Search/Go action. This is the same
        // action as pressing Enter and avoids confusing YouTube's mic icon
        // with its text-search control.
        val imeWindow = try {
            windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        } catch (_: Exception) { null }
        val imeRoot = try { imeWindow?.root } catch (_: Exception) { null }
        val imeAction = findAction(imeRoot, keyboardOnly = true)
        if (imeAction != null && imeAction.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            feedback("सर्च शुरू कर दिया।")
            return
        }

        // Some apps expose a separate, explicitly named text-search submit
        // button in their own window. Never click an unidentified button.
        val appAction = findAction(rootInActiveWindow, keyboardOnly = false)
        if (appAction != null && appAction.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            feedback("सर्च शुरू कर दिया।")
            return
        }

        // The IME can appear a little later after ACTION_SET_TEXT. Recheck it
        // instead of reporting failure immediately.
        mainHandler.postDelayed({ submitInAppSearch(query, attempt + 1) }, 350)
    }

    private fun beginDemoReplay(recipeId: String): Boolean {
        val recipe = JarvisDemoStore.get(this, recipeId) ?: return false
        val launch = packageManager.getLaunchIntentForPackage(recipe.packageName) ?: return false
        try {
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            feedback("सीखा हुआ तरीका शुरू कर रहा हूँ: " + recipe.name)
            mainHandler.postDelayed({ replayDemoStep(recipe, 0, 0) }, 1800)
            return true
        } catch (_: Exception) {
            feedback("उस ऐप को खोल नहीं पाया।")
            return false
        }
    }

    private fun replayDemoStep(recipe: JarvisDemoStore.Recipe, index: Int, retry: Int) {
        if (index >= recipe.steps.size) {
            feedback("सीखा हुआ तरीका पूरा हुआ। स्क्रीन पर परिणाम जाँच लें।")
            return
        }
        if (foregroundPackage != recipe.packageName) {
            if (retry >= 5) { feedback("ऐप बदल गया; सुरक्षा के लिए तरीका रोक दिया।"); return }
            mainHandler.postDelayed({ replayDemoStep(recipe, index, retry + 1) }, 500)
            return
        }
        val root = rootInActiveWindow
        if (root == null) {
            if (retry >= 5) { feedback("स्क्रीन नहीं पढ़ पाया; तरीका रोक दिया।"); return }
            mainHandler.postDelayed({ replayDemoStep(recipe, index, retry + 1) }, 500)
            return
        }
        val step = recipe.steps[index]
        val matches = mutableListOf<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || node.isPassword || matches.size > 1) return
            val id = try { node.viewIdResourceName.orEmpty().substringAfterLast('/') } catch (_: Exception) { "" }
            val cls = node.className?.toString()?.substringAfterLast('.').orEmpty()
            if (id == step.viewId && cls == step.className && node.isClickable) {
                val label = (node.text?.toString().orEmpty() + " " +
                    node.contentDescription?.toString().orEmpty()).lowercase(Locale.ROOT)
                val blocked = listOf("send", "delete", "remove", "pay", "payment", "purchase",
                    "buy", "transfer", "logout", "sign out", "submit", "call", "message", "share",
                    "भेजें", "मिटाएँ", "हटाएँ", "भुगतान", "खरीदें", "कॉल").any { label.contains(it) }
                if (!blocked) matches.add(node)
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        walk(root)
        if (matches.size != 1) {
            if (retry >= 3) {
                feedback("सीखे हुए बटन की पहचान नहीं हुई; गलत जगह क्लिक से बचने के लिए तरीका रोक दिया।")
                return
            }
            mainHandler.postDelayed({ replayDemoStep(recipe, index, retry + 1) }, 600)
            return
        }
        if (!matches[0].performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            feedback("बटन दब नहीं पाया; तरीका रोक दिया।")
            return
        }
        mainHandler.postDelayed({ replayDemoStep(recipe, index + 1, 0) }, 850)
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
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED && JarvisDemoStore.isRecording(this)) {
            val pkg = event.packageName?.toString().orEmpty()
            val homePackage = try {
                packageManager.resolveActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
                )?.activityInfo?.packageName.orEmpty()
            } catch (_: Exception) { "" }
            val isSystemSurface = pkg == homePackage || listOf(
                "systemui", "permissioncontroller", "inputmethod", "keyboard", "launcher", "settings"
            ).any { pkg.contains(it, ignoreCase = true) }
            val source = try { event.source } catch (_: Exception) { null }
            if (!isSystemSurface && source != null && !source.isPassword) {
                var clickable: AccessibilityNodeInfo? = source
                while (clickable != null && !clickable.isClickable) clickable = clickable.parent
                val node = clickable
                if (node != null && !node.isPassword) {
                    val id = try { node.viewIdResourceName.orEmpty() } catch (_: Exception) { "" }
                    val label = (event.text?.joinToString(" ").orEmpty() + " " +
                        event.contentDescription?.toString().orEmpty() + " " +
                        node.text?.toString().orEmpty() + " " +
                        node.contentDescription?.toString().orEmpty())
                    JarvisDemoStore.recordClick(this, pkg, id, node.className?.toString().orEmpty(), label)
                }
            }
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            val pkg = foregroundPackage
            if (pkg.isNotBlank() && pkg != packageName) {
                mainHandler.removeCallbacks(learnScreenRunnable)
                mainHandler.postDelayed(learnScreenRunnable, 450)
            }
        }
    }

    private val learnScreenRunnable = Runnable {
        val pkg = foregroundPackage
        val root = rootInActiveWindow
        if (pkg.isNotBlank() && pkg != packageName && root != null) {
            UiLearningMemory.observe(this, pkg, root)
        }
    }
    override fun onDestroy() {
        try { unregisterReceiver(wakeCommandReceiver) } catch (_: Exception) {}
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun screenText(): String {
        val root = rootInActiveWindow ?: return ""
        val out = StringBuilder()
        val currentLabel = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(foregroundPackage, 0)).toString()
        } catch (_: Exception) { foregroundPackage }
        out.append(AppKnowledge.screenContext(currentLabel)).append(". ")
        out.append(UiLearningMemory.describe(this, foregroundPackage)).append(". ")
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || out.length >= MAX_SCREEN_TEXT || node.isPassword) return
            val labels = listOf(
                node.text?.toString().orEmpty(),
                node.contentDescription?.toString().orEmpty(),
                node.hintText?.toString().orEmpty()
            ).map { it.trim() }.filter { it.isNotBlank() }.distinct()
            if (labels.isNotEmpty()) out.append(labels.joinToString(" / ").take(180)).append(". ")
            for (i in 0 until node.childCount) {
                if (out.length >= MAX_SCREEN_TEXT) break
                walk(node.getChild(i))
            }
        }
        walk(root)
        return out.toString().take(MAX_SCREEN_TEXT)
    }

    private fun tapNode(node: AccessibilityNodeInfo?): Boolean {
        if (node == null || Build.VERSION.SDK_INT < 24) return false
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 90))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun click(target: String): Boolean {
        if (target.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val wanted = target.trim().lowercase(Locale.ROOT)
        var success = false
        fun walk(node: AccessibilityNodeInfo?): Boolean {
            if (node == null || node.isPassword) return false
            val labels = listOf(
                node.text?.toString().orEmpty(),
                node.contentDescription?.toString().orEmpty(),
                node.hintText?.toString().orEmpty()
            ).map { it.lowercase(Locale.ROOT) }
            if (labels.any { it.contains(wanted) }) {
                var current: AccessibilityNodeInfo? = node
                while (current != null) {
                    if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    current = current.parent
                }
                if (tapNode(node)) return true
            }
            for (i in 0 until node.childCount) {
                if (walk(node.getChild(i))) return true
            }
            return false
        }
        success = walk(root)
        if (!success) {
            val normalizedTarget = wanted.replace(Regex("[^\\p{L}\\p{N}]"), "")
            val learnedIds = UiLearningMemory.learnedClickableIds(this, foregroundPackage)
            val candidate = learnedIds.firstOrNull { id ->
                val normalizedId = id.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")
                normalizedTarget.isNotBlank() && normalizedId.contains(normalizedTarget)
            }
            if (candidate != null) {
                fun findById(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                    if (node == null || node.isPassword) return null
                    val id = try { node.viewIdResourceName.orEmpty().substringAfterLast('/') } catch (_: Exception) { "" }
                    if (id == candidate) return node
                    for (i in 0 until node.childCount) {
                        val found = findById(node.getChild(i))
                        if (found != null) return found
                    }
                    return null
                }
                val node = findById(root)
                success = node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || tapNode(node)
            }
        }
        UiLearningMemory.noteAction(this, foregroundPackage, "click", success)
        return success
    }

    private fun type(value: String): Boolean {
        if (value.length > MAX_TYPED_TEXT) return false
        val root = rootInActiveWindow ?: return false
        fun findEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || node.isPassword) return null
            if (node.isEditable) return node
            for (i in 0 until node.childCount) {
                val found = findEditable(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        val learnedIds = UiLearningMemory.learnedEditableIds(this, foregroundPackage)
        fun findLearnedEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || node.isPassword) return null
            val id = try { node.viewIdResourceName.orEmpty().substringAfterLast('/') } catch (_: Exception) { "" }
            if (id in learnedIds && node.isEditable) return node
            for (i in 0 until node.childCount) {
                val found = findLearnedEditable(node.getChild(i))
                if (found != null) return found
            }
            return null
        }
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findLearnedEditable(root)
            ?: findEditable(root)
        if (node == null || node.isPassword) return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val success = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        UiLearningMemory.noteAction(this, foregroundPackage, "type", success)
        return success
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
        val success = node.performAction(action)
        UiLearningMemory.noteAction(this, foregroundPackage, "scroll", success)
        return success
    }

    companion object {
        private const val MAX_SCREEN_TEXT = 2400
        private const val MAX_TYPED_TEXT = 500
        @Volatile private var instance: JarvisAccessibilityService? = null
        fun executeCommand(raw: String): Boolean = instance?.executeVoiceCommand(raw) ?: false
        fun replayDemo(recipeId: String): Boolean = instance?.beginDemoReplay(recipeId) ?: false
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
