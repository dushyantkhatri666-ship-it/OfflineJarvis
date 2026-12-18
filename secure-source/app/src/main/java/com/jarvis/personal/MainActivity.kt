package com.jarvis.personal

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject
import kotlin.concurrent.thread

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private lateinit var log: TextView
    private lateinit var input: EditText
    private lateinit var statusText: TextView
    private lateinit var micButton: Button
    private lateinit var wakeButton: Button
    private var wakeReceiverRegistered = false
    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val command = intent?.getStringExtra(JarvisWakeService.EXTRA_COMMAND).orEmpty()
            if (command.isNotBlank()) { lastRecognizedText = command; input.setText(command); input.setSelection(input.text.length); handle(command) }
        }
    }
    private lateinit var tts: TextToSpeech
    private lateinit var voice: OfflineVoiceEngine
    private val prefs by lazy { getSharedPreferences("jarvis_settings", MODE_PRIVATE) }
    private var onlineApiKey = ""
    private val audioPermissionRequest = 8201
    private val history = mutableListOf<String>()
    private lateinit var learningStore: JarvisLearningStore
    private var lastRecognizedText: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        learningStore = JarvisLearningStore(this)
        tts = TextToSpeech(this, this)
        loadHistory()

        voice = OfflineVoiceEngine(
            this,
            onStatus = { message -> statusText.text = message },
            onRecognized = { words ->
                lastRecognizedText = words
                micButton.text = "🎙 बोलें"
                input.setText(words)
                input.setSelection(input.text.length)
                handle(words)
            }
        )

        voice.recognitionLanguage = prefs.getString("voice_language", "hi") ?: "hi"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 12)
        }
        val heading = TextView(this).apply {
            text = "JARVIS  •  PERSONAL ASSISTANT"
            textSize = 21f
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 12)
        }
        statusText = TextView(this).apply {
            text = if (voice.modelsReady()) "फोन की Voice Recognition तैयार है।" else "Offline Voice backup मॉडल डाउनलोड करें।"
            textSize = 13f
            setPadding(4, 4, 4, 8)
        }
        input = EditText(this).apply {
            hint = "हिंदी में बोलें या कमांड लिखें…"
            textSize = 16f
            minLines = 1
            maxLines = 3
        }

        val voiceRow = LinearLayout(this)
        micButton = Button(this).apply {
            text = "🎙 बोलें"
            setOnClickListener { toggleVoiceInput() }
        }
        val send = Button(this).apply {
            text = "भेजें"
            setOnClickListener {
                val command = input.text.toString()
                input.setText("")
                handle(command)
            }
        }
        val languageButton = Button(this).apply {
            text = if (voice.recognitionLanguage == "en") "भाषा: English" else "भाषा: हिंदी + Hinglish"
            setOnClickListener {
                voice.recognitionLanguage = if (voice.recognitionLanguage == "en") "hi" else "en"
                prefs.edit().putString("voice_language", voice.recognitionLanguage).apply()
                applyTtsLanguage()
                text = if (voice.recognitionLanguage == "en") "भाषा: English" else "भाषा: हिंदी + Hinglish"
            }
        }
        voiceRow.addView(micButton, LinearLayout.LayoutParams(0, -2, 1f))
        voiceRow.addView(send, LinearLayout.LayoutParams(0, -2, 1f))

        wakeButton = Button(this).apply {
            text = if (JarvisWakeService.isRunning) "🔴 Wake Word बंद करें" else "🟢 'Jarvis' Wake Word चालू करें"
            setOnClickListener { toggleWakeWord() }
        }
        val modelButton = Button(this).apply {
            text = "Offline Voice मॉडल डाउनलोड करें"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Offline Voice Backup")
                    .setMessage("यह डाउनलोड स्थानीय Hindi/Hinglish आवाज़ पहचान और Offline हिंदी बोलने की आवाज़ तैयार करता है। Wake Word के बाद Offline कमांड पहचानने के लिए ARM64 Akshar मॉडल भी जरूरी है। डाउनलोड के लिए इंटरनेट और पर्याप्त स्टोरेज चाहिए।")
                    .setPositiveButton("डाउनलोड करें") { _, _ -> voice.downloadModels() }
                    .setNegativeButton("अभी नहीं", null)
                    .show()
            }
        }
        val accessibility = Button(this).apply {
            text = "फोन कंट्रोल अनुमति चालू करें"
            setOnClickListener { showAccessibilityInfo() }
        }
        val online = Button(this).apply {
            text = "Online AI सेटिंग"
            setOnClickListener { configureOnline() }
        }
        val aiBrainButton = Button(this)
        aiBrainButton.apply {
            text = if (LocalAiBrain.isDownloaded(this@MainActivity)) "🧠 Local AI Brain तैयार है" else "🧠 Local AI Brain डाउनलोड करें (338 MB)"
            setOnClickListener {
                if (LocalAiBrain.isDownloaded(this@MainActivity)) {
                    reply("Local AI Brain डाउनलोड है। अब सामान्य सवाल हिंदी या Hinglish में पूछ सकते हैं। पहली बार मॉडल लोड होने में थोड़ा समय लगेगा।")
                } else {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("ऑफलाइन AI Brain डाउनलोड")
                        .setMessage("Qwen2.5 0.5B Instruct का छोटा Q3 मॉडल लगभग 338 MB है। यह एक बार डाउनलोड होगा; इसके बाद AI जवाब फोन पर ही बनाएगा। 2GB RAM में जवाब धीमे हो सकते हैं और दूसरी भारी ऐप बंद रखना बेहतर है।")
                        .setPositiveButton("डाउनलोड करें") { _, _ ->
                            aiBrainButton.text = "डाउनलोड हो रहा है…"
                            LocalAiBrain.download(
                                this@MainActivity,
                                { percent -> runOnUiThread { statusText.text = "AI मॉडल डाउनलोड: $percent%" } },
                                { ok, message ->
                                    runOnUiThread {
                                        aiBrainButton.text = if (ok) "🧠 Local AI Brain तैयार है" else "🧠 AI Brain फिर डाउनलोड करें"
                                        statusText.text = message
                                        reply(message)
                                    }
                                }
                            )
                        }
                        .setNegativeButton("रद्द", null)
                        .show()
                }
            }
        }
        val memory = Button(this).apply {
            text = "मेमोरी देखें"
            setOnClickListener { showMemory() }
        }
        val training = Button(this).apply {
            text = "गलत सुनने पर Jarvis को सुधार सिखाएँ"
            setOnClickListener { showCorrectionDialog() }
        }
        val uiLearning = Button(this).apply {
            text = "सीखे हुए ऐप स्क्रीन देखें"
            setOnClickListener { showUiLearning() }
        }
        val demoLearning = Button(this).apply {
            text = "मुझे करके सिखाओ (Demo Training)"
            setOnClickListener { showDemoTraining() }
        }
        val help = Button(this).apply {
            text = "कमांड सहायता"
            setOnClickListener { showHelp() }
        }

        log = TextView(this).apply {
            textSize = 15f
            setPadding(4, 12, 4, 12)
            text = "नमस्ते! मैं Jarvis हूँ। हिंदी में बोलें या लिखें।\n"
        }
        history.forEach { log.append("\n" + it) }
        val scroll = ScrollView(this).apply { addView(log) }

        root.addView(heading)
        root.addView(statusText)
        root.addView(input)
        root.addView(voiceRow)
        root.addView(languageButton)
        root.addView(wakeButton)
        root.addView(modelButton)
        root.addView(accessibility)
        root.addView(online)
        root.addView(aiBrainButton)
        root.addView(memory)
        root.addView(training)
        root.addView(uiLearning)
        root.addView(demoLearning)
        root.addView(help)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun applyTtsLanguage() {
        if (!::tts.isInitialized) return
        val selected = if (::voice.isInitialized && voice.recognitionLanguage == "en") Locale.US else Locale("hi", "IN")
        val result = tts.setLanguage(selected)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.language = Locale.US
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) applyTtsLanguage()
    }

    private fun toggleVoiceInput() {
        if (voice.isListening()) {
            micButton.text = "🎙 बोलें"
            voice.stopListening()
            return
        }
        if (!voice.modelsReady()) {
            AlertDialog.Builder(this)
                .setTitle("Voice Recognition उपलब्ध नहीं")
                .setMessage("फोन की Speech Recognition उपलब्ध नहीं है। Offline Backup मॉडल डाउनलोड करें (लगभग 42 MB)।")
                .setPositiveButton("डाउनलोड करें") { _, _ -> voice.downloadModels() }
                .setNegativeButton("रद्द", null)
                .show()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), audioPermissionRequest)
            return
        }
        micButton.text = "⏹ सुनना बंद"
        voice.startListening()
    }

    @Deprecated("Legacy permission callback for broad Android compatibility")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 8202) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) requestNotificationAndStartWakeWord()
            else reply("Wake Word के लिए Microphone अनुमति जरूरी है।")
            return
        }
        if (requestCode == 8203) { startWakeWordService(); return }
        if (requestCode == audioPermissionRequest) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                micButton.text = "⏹ सुनना बंद"
                voice.startListening()
            } else {
                reply("हिंदी में आपकी आवाज़ सुनने के लिए Microphone अनुमति चाहिए।")
            }
        }
    }

    private fun toggleWakeWord() {
        if (JarvisWakeService.isRunning) {
            stopService(Intent(this, JarvisWakeService::class.java))
            wakeButton.text = "🟢 'Jarvis' Wake Word चालू करें"
            statusText.text = "Wake Word बंद है।"
        } else if (!voice.hasOfflineCommandModel()) {
            AlertDialog.Builder(this)
                .setTitle("Offline Voice मॉडल चाहिए")
                .setMessage("Wake Word के बाद बिना इंटरनेट कमांड सुनने के लिए पहले Offline Voice मॉडल डाउनलोड करें।")
                .setPositiveButton("मॉडल डाउनलोड करें") { _, _ -> voice.downloadModels() }
                .setNegativeButton("रद्द", null)
                .show()
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 8202)
        } else requestNotificationAndStartWakeWord()
    }

    private fun requestNotificationAndStartWakeWord() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 8203)
        } else startWakeWordService()
    }

    private fun startWakeWordService() {
        try {
            val intent = Intent(this, JarvisWakeService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            wakeButton.text = "🔴 Wake Word बंद करें"
            statusText.text = "Wake Word सेवा शुरू हो रही है…"
        } catch (e: Exception) { reply("Wake Word शुरू नहीं हुआ: " + (e.message ?: "Android अनुमति नहीं मिली")) }
    }

    override fun onResume() {
        super.onResume()
        if (!wakeReceiverRegistered) {
            val filter = IntentFilter(JarvisWakeService.ACTION_COMMAND)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(wakeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(wakeReceiver, filter)
            wakeReceiverRegistered = true
        }
        if (::wakeButton.isInitialized) wakeButton.text =
            if (JarvisWakeService.isRunning) "🔴 Wake Word बंद करें" else "🟢 'Jarvis' Wake Word चालू करें"
        val pending = intent?.getStringExtra(JarvisWakeService.EXTRA_COMMAND).orEmpty()
        if (pending.isNotBlank()) { intent.removeExtra(JarvisWakeService.EXTRA_COMMAND); input.setText(pending); handle(pending) }
    }

    override fun onPause() {
        // In background, let AccessibilityService handle the wake command.
        // Keeping both receivers active would execute the same command twice.
        if (wakeReceiverRegistered) {
            try { unregisterReceiver(wakeReceiver) } catch (_: Exception) {}
            wakeReceiverRegistered = false
        }
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val pending = intent?.getStringExtra(JarvisWakeService.EXTRA_COMMAND).orEmpty()
        if (pending.isNotBlank() && ::input.isInitialized) {
            input.setText(pending)
            intent?.removeExtra(JarvisWakeService.EXTRA_COMMAND)
            handle(pending)
        }
    }

    private fun handle(raw: String) {
        val heard = raw.trim()
        if (heard.isEmpty()) return
        val query = learningStore.correctedCommand(heard) ?: heard
        if (query != heard) append("सीखा हुआ सुधार लागू किया: " + query)
        append("तुम: " + heard)
        // Save only clearly stated personal facts (name/preferences). Recent chat history
        // is persisted separately; passwords, OTPs and payment credentials are not captured.
        val automaticFact = extractPersonalFact(query)
        if (automaticFact != null) {
            saveMemoryFact(automaticFact)
            reply("मैंने यह बात अपनी लोकल मेमोरी में याद रख ली: " + automaticFact)
            return
        }
        val command = query.lowercase(Locale.ROOT).trim()

        when {
            command.startsWith("याद रखो ") || command.startsWith("याद रखना ") ||
                command.startsWith("remember ") || command.startsWith("मेरी पसंद ") -> {
                val fact = when {
                    command.startsWith("याद रखो ") -> query.removePrefix("याद रखो ").trim()
                    command.startsWith("याद रखना ") -> query.removePrefix("याद रखना ").trim()
                    command.startsWith("remember ") -> query.substringAfter(' ').trim()
                    command.startsWith("मेरी पसंद ") -> query.removePrefix("मेरी पसंद ").trim()
                    else -> ""
                }
                if (fact.isNotBlank()) {
                    saveMemoryFact(fact)
                    reply("ठीक है, यह बात फोन की लोकल मेमोरी में सेव कर ली।")
                } else reply("क्या याद रखना है, वह भी बताइए।")
            }
            command.contains("मुझे क्या याद") || command.contains("मेरी मेमोरी") ||
                command == "memory" || command == "show memory" -> showMemory()
            command.contains("मेमोरी साफ") || command == "clear memory" -> confirmClearMemory()
            command.contains("सभी ऐप") || command.contains("ऐप की सूची") ||
                command == "show apps" || command == "list apps" || command == "apps" -> showInstalledApps()
            isYouTubeSearchRequest(command) -> {
                val term = extractYouTubeSearchQuery(query)
                if (term.isBlank()) {
                    reply("YouTube पर क्या खोजूँ? वीडियो या चैनल का नाम बताइए।")
                } else try {
                    val url = "https://www.youtube.com/results?search_query=" + Uri.encode(term)
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    reply("YouTube पर खोज रहा हूँ: " + term)
                } catch (_: Exception) {
                    reply("YouTube Search नहीं खुल पाया।")
                }
            }
            isWebSearchRequest(command) -> {
                val term = extractWebSearchQuery(query)
                if (term.isBlank()) reply("क्या खोज करना है, वह बताइए।")
                else try {
                    val url = "https://www.google.com/search?q=" + Uri.encode(term)
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    reply("इंटरनेट पर खोज खोल रहा हूँ: " + term)
                } catch (_: Exception) {
                    reply("वेब ब्राउज़र नहीं खुल पाया।")
                }
            }
            isInAppSearchRequest(command) -> {
                val accepted = JarvisAccessibilityService.executeCommand(query)
                val searchText = extractRequestedSearch(query)
                reply(
                    if (accepted) "ऐप खोल रहा हूँ और उसमें “" + searchText + "” सर्च करने की कोशिश करूँगा।"
                    else "यह कमांड चलाने के लिए Jarvis की Phone Control Accessibility सेवा चालू होनी चाहिए।"
                )
            }
            isAppLaunchRequest(command) -> openRequestedApp(query)
            command.contains("स्क्रीन समझाओ") || command.contains("screen explain") ||
                command.contains("इस स्क्रीन का सार") -> {
                val screen = JarvisAccessibilityService.readScreen()
                if (screen.isBlank()) {
                    reply("स्क्रीन नहीं पढ़ पाया। Accessibility चालू रखें और ऐसी स्क्रीन खोलें जिसे Android पढ़ने देता है।")
                } else {
                    val endpoint = prefs.getString("endpoint", "") ?: ""
                    val model = prefs.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini"
                    if (endpoint.isNotBlank() && onlineApiKey.isNotBlank()) {
                        confirmOnlineScreenSend(endpoint, model, query, screen)
                    } else if (LocalAiBrain.isDownloaded(this)) {
                        askLocalAi("इस फोन स्क्रीन को हिंदी में समझाओ। मुख्य जानकारी और उपलब्ध विकल्प बताओ:\n" + screen)
                    } else {
                        reply(screen + "\n\nस्क्रीन का सार AI से समझने के लिए पहले Local AI Brain डाउनलोड करें।")
                    }
                }
            }
            command.contains("स्क्रीन पढ़") || command.contains("स्क्रीन पर क्या") ||
                command.contains("क्या दिख") || command.contains("read screen") -> {
                val value = JarvisAccessibilityService.readScreen()
                reply(if (value.isBlank()) "स्क्रीन नहीं पढ़ पाया। पहले फोन कंट्रोल की Accessibility अनुमति चालू करें।" else value)
            }
            command.startsWith("क्लिक ") || command.startsWith("दबाओ ") ||
                command.startsWith("click ") || command.startsWith("tap text ") -> {
                val target = when {
                    query.startsWith("tap text ", ignoreCase = true) -> query.substring("tap text ".length).trim()
                    query.startsWith("click text ", ignoreCase = true) -> query.substring("click text ".length).trim()
                    query.startsWith("click ", ignoreCase = true) -> query.substring("click ".length).trim()
                    else -> query.substringAfter(' ').trim()
                }
                reply(if (target.isNotBlank() && JarvisAccessibilityService.clickText(target)) target + " पर क्लिक कर दिया।" else target + " स्क्रीन पर नहीं मिला।")
            }
            VoiceTextCommand.isCommand(query) -> {
                val value = VoiceTextCommand.extract(query)
                if (value.isBlank()) {
                    reply("क्या टेक्स्ट लिखना है, वह बताइए।")
                } else {
                    reply(if (JarvisAccessibilityService.typeText(value)) "टेक्स्ट भर दिया।"
                        else "टेक्स्ट नहीं भर पाया। पहले जिस बॉक्स में लिखना है उसे चुनें और Accessibility चालू रखें।")
                }
            }
            command.contains("नीचे स्क्रॉल") || command.contains("scroll down") ||
                command.contains("नीचे जाओ") -> reply(if (JarvisAccessibilityService.scroll("down")) "नीचे स्क्रॉल किया।" else "स्क्रॉल नहीं हो पाया।")
            command.contains("ऊपर स्क्रॉल") || command.contains("scroll up") ||
                command.contains("ऊपर जाओ") -> reply(if (JarvisAccessibilityService.scroll("up")) "ऊपर स्क्रॉल किया।" else "स्क्रॉल नहीं हो पाया।")
            command.contains("वापस") || command == "back" -> globalAction("back")
            command.contains("notification") || command.contains("नोटिफिकेशन") || command.contains("सूचना पैनल") -> globalAction("notifications")
            command.contains("quick settings") || command.contains("क्विक सेटिंग") -> globalAction("quick_settings")
            command.contains("recent apps") || command.contains("हाल के ऐप") -> globalAction("recents")
            command.contains("power menu") || command.contains("पावर मेन्यू") -> globalAction("power")
            command.contains("lock screen") || command.contains("फोन लॉक") -> globalAction("lock")
            command.contains("होम स्क्रीन") || command == "home" || command == "होम" -> globalAction("home")
            command.contains("समय") || command == "time" -> {
                val time = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(Date())
                reply("अभी समय है " + time)
            }
            command.contains("तुम कौन") || command.contains("तुम्हारा नाम") ||
                command == "hello" || command == "नमस्ते" || command == "हेलो" ->
                reply("मैं Jarvis हूँ। मैं हिंदी कमांड समझ सकता हूँ, ऐप खोल सकता हूँ और आपकी अनुमति से स्क्रीन पर काम कर सकता हूँ।")
            else -> {
                val endpoint = prefs.getString("endpoint", "") ?: ""
                val model = prefs.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini"
                if (LocalAiBrain.isDownloaded(this)) {
                    askLocalAi(query)
                } else {
                    reply("इस सवाल का जवाब देने के लिए पहले ऊपर वाला Local AI Brain डाउनलोड करें। डाउनलोड के बाद बिना API key और बिना इंटरनेट सामान्य AI बातचीत चलेगी।")
                }
            }
        }
    }

    private fun askLocalAi(question: String) {
        val memories = prefs.getStringSet("memories", emptySet())?.toList()?.take(60)?.joinToString("\n").orEmpty()
        val context = history.dropLast(1).takeLast(16).joinToString("\n").take(3000)
        val prompt = buildString {
            append("तुम Jarvis हो, उपयोगकर्ता के निजी फोन पर चलने वाले सहायक। हमेशा सरल हिंदी या Hinglish में जवाब दो, जब तक उपयोगकर्ता English न माँगे। जवाब छोटे, स्पष्ट और उपयोगी रखो। जो जानकारी निश्चित न हो उसे सच बताकर अनुमान मत लगाओ। फोन पर कोई कार्रवाई करने का दावा मत करो जब तक ऐप ने वास्तव में कार्रवाई न की हो।\n")
            if (memories.isNotBlank()) append("\nउपयोगकर्ता की सेव की हुई यादें:\n").append(memories)
            if (context.isNotBlank()) append("\nहाल की बातचीत:\n").append(context)
            append("\nवर्तमान सवाल: ").append(question.take(1600))
        }
        reply("सोच रहा हूँ…", false)
        LocalAiBrain.ask(this, prompt) { ok, answer ->
            runOnUiThread {
                if (ok) reply(answer) else reply("Local AI Brain जवाब नहीं दे पाया: " + answer)
            }
        }
    }

    private fun isYouTubeSearchRequest(command: String): Boolean {
        val hasYouTube = command.contains("youtube") || command.contains("यूट्यूब")
        val hasSearch = listOf("search", "सर्च", "खोज", "ढूंढ", "ढूँढ", "तलाश").any { command.contains(it) }
        return hasYouTube && hasSearch
    }

    private fun extractYouTubeSearchQuery(raw: String): String {
        var value = raw
        val removable = listOf(
            "youtube", "यूट्यूब", "search for", "search", "सर्च करो", "सर्च", "खोजो", "खोज",
            "ढूंढो", "ढूँढो", "तलाश करो", "तलाश", "please", "jarvis", "जार्विस",
            "open", "खोलकर", "खोल कर", "खोलो", "खोल दो", "जाओ", "जाकर", "जाके",
            "aur", "and", "और", "उसमें", "उस मे", "उस पर", "में जाकर", "में जाके",
            "पर", "पे", "में", "मे", "for", "on", "in", "to", "karo", "kar", "करो", "कर"
        )
        removable.sortedByDescending { it.length }.forEach { phrase ->
            value = value.replace(
                Regex("(?<![\\\\p{L}\\\\p{N}])" + Regex.escape(phrase) + "(?![\\\\p{L}\\\\p{N}])", RegexOption.IGNORE_CASE),
                " "
            )
        }
        return value.replace(Regex("[,;:]+"), " ").replace(Regex("\\\\s+"), " ").trim()
    }

    private fun isWebSearchRequest(command: String): Boolean {
        return listOf(
            "internet par search", "internet me search", "web search",
            "google par search", "google me search", "गूगल पर सर्च",
            "गूगल में सर्च", "इंटरनेट पर सर्च", "इंटरनेट में सर्च",
            "नेट पर खोज", "वेब पर खोज", "internet पर search"
        ).any { command.contains(it) }
    }

    private fun extractWebSearchQuery(raw: String): String {
        var value = raw
        listOf(
            "internet par search karo", "internet me search karo", "web search karo",
            "google par search karo", "google me search karo", "गूगल पर सर्च करो",
            "गूगल में सर्च करो", "इंटरनेट पर सर्च करो", "इंटरनेट में सर्च करो",
            "नेट पर खोजो", "वेब पर खोजो", "internet पर search"
        ).forEach { value = value.replace(it, " ", ignoreCase = true) }
        return value.replace(Regex("\\s+"), " ").trim()
    }

    private fun isInAppSearchRequest(command: String): Boolean {
        val hasSearch = listOf("search", "सर्च", "खोज", "ढूंढ", "ढूँढ", "dhoondo", "dhundo", "तलाश", "talash").any { command.contains(it) }
        val hasKnownApp = listOf(
            "youtube", "यूट्यूब", "whatsapp", "व्हाट्सएप", "chrome", "क्रोम",
            "play store", "प्ले स्टोर", "camera", "कैमरा", "gallery", "गैलरी",
            "settings", "सेटिंग", "इंस्टाग्राम", "इंस्टा", "instagram",
            "फेसबुक", "facebook", "टेलीग्राम", "telegram", "जीमेल", "gmail",
            "स्पॉटिफाई", "spotify", "स्नैपचैट", "snapchat", "अमेज़न", "amazon",
            "फ्लिपकार्ट", "flipkart", "फोनपे", "phonepe", "पेटीएम", "paytm",
            "गूगल मैप्स", "मैप्स", "maps"
        ).any { command.contains(it) } || installedLauncherApps().any { info ->
            val label = info.loadLabel(packageManager).toString().lowercase(Locale.ROOT).trim()
            label.length >= 2 && command.contains(label)
        }
        return hasSearch && hasKnownApp
    }

    private fun extractRequestedSearch(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        val markers = listOf("search for", "search", "सर्च", "खोज", "ढूंढो", "ढूँढो")
        val marker = markers.mapNotNull { token ->
            val index = lower.indexOf(token)
            if (index >= 0) index to token else null
        }.minByOrNull { it.first } ?: return raw
        val before = lower.substring(0, marker.first)
        val after = lower.substring(marker.first + marker.second.length)
            .replace("करो", " ").replace("कर", " ").trim()
        var candidate = if (after.isNotBlank()) after else before
        installedLauncherApps().forEach { info ->
            val label = info.loadLabel(packageManager).toString().trim()
            if (label.length >= 2) candidate = candidate.replace(label, " ", ignoreCase = true)
        }
        return candidate
            .replace("youtube", " ").replace("यूट्यूब", " ")
            .replace("खोलकर", " ").replace("खोल कर", " ").replace("खोलो", " ")
            .replace("ओपन", " ").replace("open", " ")
            .replace("उसमें", " ").replace("उस मे", " ")
            .replace("में", " ").replace("पर", " ")
            .replace("jarvis", " ").replace("जार्विस", " ")
            .replace(Regex("\\s+"), " ").trim()
    }

    private fun isAppLaunchRequest(command: String): Boolean {
        val launchWords = listOf(
            "खोलो", "खोल दो", "खोलना", "ओपन", "open", "launch", "start",
            "चालू करो", "चालू कर", "में जाओ", "पर जाओ"
        )
        val exactAlias = AppKnowledge.aliases.any { command.trim() == it.first }
        val exactInstalledLabel = installedLauncherApps().any {
            it.loadLabel(packageManager).toString().trim().equals(command.trim(), ignoreCase = true)
        }
        return launchWords.any { command.contains(it) } ||
            command.startsWith("जाओ ") || exactAlias || exactInstalledLabel
    }

    private fun installedLauncherApps(): List<android.content.pm.ResolveInfo> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(query, 0)
            .distinctBy { it.activityInfo.packageName }
            .sortedBy { it.loadLabel(packageManager).toString().lowercase(Locale.ROOT) }
    }

    private fun showInstalledApps() {
        val apps = installedLauncherApps()
        if (apps.isEmpty()) {
            reply("फोन के लॉन्च होने वाले ऐप नहीं मिल पाए।")
            return
        }
        val labels = apps.map { it.loadLabel(packageManager).toString() }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("फोन में उपलब्ध ऐप (${labels.size})")
            .setItems(labels) { _, which ->
                launchResolvedApp(apps[which], labels[which])
            }
            .setNegativeButton("बंद", null)
            .show()
    }

    private fun openRequestedApp(query: String) {
        fun normalize(value: String): String = value.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]"), "")

        var wantedText = query.lowercase(Locale.ROOT)
        listOf(
            "खोल दो", "खोलो", "खोलना", "ओपन करो", "ओपन", "open", "launch", "start",
            "चालू करो", "चालू कर", "में जाओ", "पर जाओ", "जाओ", "ऐप", "please"
        ).forEach { wantedText = wantedText.replace(it, " ") }

        val aliases = AppKnowledge.aliases
        aliases.forEach { (spoken, canonical) ->
            wantedText = wantedText.replace(spoken, " $canonical ")
        }
        wantedText = wantedText.replace(Regex("\\bapp\\b"), " ")
        val wanted = normalize(wantedText)
        if (wanted.isBlank()) {
            reply("कौन-सा ऐप खोलना है? ऐप का नाम बोलें।")
            return
        }

        val apps = installedLauncherApps()
        val ranked = apps.mapNotNull { info ->
            val label = info.loadLabel(packageManager).toString()
            val labelKey = normalize(label)
            val packageKey = normalize(info.activityInfo.packageName.substringAfterLast('.'))
            val score = when {
                labelKey == wanted -> 120
                packageKey == wanted -> 115
                labelKey.startsWith(wanted) -> 100
                labelKey.contains(wanted) -> 90
                wanted.contains(labelKey) && labelKey.length >= 4 -> 82
                packageKey.contains(wanted) -> 75
                wanted.contains(packageKey) && packageKey.length >= 5 -> 65
                else -> 0
            }
            if (score == 0) null else Triple(score, label, info)
        }.sortedByDescending { it.first }

        val best = ranked.firstOrNull()
        if (best == null) {
            reply("“$wantedText” नाम का लॉन्च होने वाला ऐप नहीं मिला। “सभी ऐप दिखाओ” बोलकर सूची देख सकते हैं।")
            return
        }
        val sameScore = ranked.filter { it.first == best.first }
        if (sameScore.size > 1) {
            val options = sameScore.map { it.second }.distinct()
            AlertDialog.Builder(this)
                .setTitle("कौन-सा ऐप खोलना है?")
                .setItems(options.toTypedArray()) { _, which ->
                    val selected = sameScore.first { it.second == options[which] }.third
                    launchResolvedApp(selected, options[which])
                }
                .setNegativeButton("रद्द", null)
                .show()
            return
        }
        launchResolvedApp(best.third, best.second)
    }

    private fun launchResolvedApp(info: android.content.pm.ResolveInfo, label: String) {
        try {
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(info.activityInfo.packageName, info.activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            reply("$label ऐप खोल रहा हूँ।")
        } catch (_: Exception) {
            reply("$label ऐप नहीं खुल पाया। हो सकता है ऐप disabled हो या Android ने उसे रोक दिया हो।")
        }
    }

    private fun globalAction(action: String) {
        reply(if (JarvisAccessibilityService.global(action)) "ठीक है।" else "पहले फोन कंट्रोल की Accessibility अनुमति चालू करें।")
    }

    private fun showAccessibilityInfo() {
        AlertDialog.Builder(this)
            .setTitle("फोन कंट्रोल अनुमति")
            .setMessage("Android Accessibility चालू करने पर Jarvis आपके कहने पर स्क्रीन का टेक्स्ट पढ़ सकता है, क्लिक/टाइप/स्क्रॉल कर सकता है और Back/Home कर सकता है। पासवर्ड बॉक्स को पढ़ना या उनमें टाइप करना बंद है।")
            .setPositiveButton("सेटिंग खोलें") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .setNegativeButton("रद्द", null).show()
    }

    private fun showCorrectionDialog() {
        val heard = lastRecognizedText.trim()
        if (heard.isBlank()) {
            reply("पहले Jarvis से कुछ बुलवाएँ। फिर यहाँ उसका सही वाक्य सिखा सकते हैं।")
            return
        }
        val corrected = EditText(this).apply {
            setText(heard)
            setSelection(text.length)
            hint = "तुमने वास्तव में क्या कहा था?"
            minLines = 1
            maxLines = 3
        }
        AlertDialog.Builder(this)
            .setTitle("Jarvis ने गलत सुना?")
            .setMessage("Jarvis ने यह सुना:\n$heard\n\nइसे सही करके सिखाओ। अगली बार यही वाक्य मिलने पर सुधार लागू होगा।")
            .setView(corrected)
            .setPositiveButton("सुधार सहेजें") { _, _ ->
                val value = corrected.text.toString().trim()
                if (learningStore.saveCorrection(heard, value)) {
                    reply("सुधार सेव कर लिया। अगली बार यही वाक्य सुनने पर इसे लागू करूँगा।")
                } else {
                    reply("सुधार सेव नहीं हुआ। सही वाक्य अलग और खाली न हो, यह जाँचें।")
                }
            }
            .setNeutralButton("सीखे हुए सुधार देखें") { _, _ -> showLearnedCorrections() }
            .setNegativeButton("रद्द", null)
            .show()
    }

    private fun showLearnedCorrections() {
        val items = learningStore.recentCorrections(50)
        val message = if (items.isEmpty()) "अभी कोई सुधार सेव नहीं है।"
        else items.joinToString("\n\n") { "सुना: ${it.heardText}\nसही: ${it.correctedText}" }
        AlertDialog.Builder(this)
            .setTitle("Jarvis के सीखे हुए सुधार")
            .setMessage(message)
            .setPositiveButton("ठीक है", null)
            .setNegativeButton("सुधार हटाएँ") { _, _ ->
                if (items.isNotEmpty()) {
                    val labels = items.map { it.heardText + " → " + it.correctedText }.toTypedArray()
                    AlertDialog.Builder(this)
                        .setTitle("कौन-सा सुधार हटाना है?")
                        .setItems(labels) { _, which ->
                            learningStore.deleteCorrection(items[which].heardText)
                            showLearnedCorrections()
                        }.setNegativeButton("रद्द", null).show()
                }
            }.show()
    }

    private fun showUiLearning() {
        val learned = UiLearningMemory.learnedApps(this)
        val message = if (learned.isEmpty()) {
            "अभी किसी दूसरे ऐप का स्क्रीन लेआउट नहीं सीखा है। Phone Control Accessibility चालू करके दूसरे ऐप इस्तेमाल करें; Jarvis उनके सुरक्षित UI ढाँचे को अपने-आप सीखेगा।"
        } else {
            "Jarvis ने ये ऐप स्क्रीन लेआउट सीखे हैं। वह स्क्रीन का निजी टेक्स्ट, चैट, पासवर्ड या टाइप किया हुआ डेटा सेव नहीं करता।\n\n" +
                learned.joinToString("\n\n") {
                    it.packageName + "\nस्क्रीन: " + it.screenCount +
                        " • क्लिक योग्य IDs: " + it.clickableIds +
                        " • लिखने वाले फ़ील्ड: " + it.editableIds
                }
        }
        AlertDialog.Builder(this)
            .setTitle("Jarvis की UI Learning")
            .setMessage(message)
            .setPositiveButton("ठीक है", null)
            .setNeutralButton("सीख मिटाएँ") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("सीखी हुई स्क्रीन मिटाएँ?")
                    .setMessage("सभी ऐप के सेव किए UI ढाँचे हट जाएँगे। Voice corrections और personal memory नहीं मिटेंगे।")
                    .setPositiveButton("मिटाएँ") { _, _ ->
                        UiLearningMemory.clear(this)
                        reply("सीखे हुए ऐप स्क्रीन लेआउट मिटा दिए।")
                    }
                    .setNegativeButton("रद्द", null)
                    .show()
            }
            .show()
    }

    private fun showDemoTraining() {
        val options = arrayOf(
            if (JarvisDemoStore.isRecording(this)) "रिकॉर्डिंग बंद करके तरीका सेव करें" else "नया तरीका सिखाएँ",
            "सीखे हुए तरीके चलाएँ",
            "सभी Demo तरीके मिटाएँ"
        )
        AlertDialog.Builder(this).setTitle("Jarvis को फोन चलाना सिखाएँ")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> if (JarvisDemoStore.isRecording(this)) {
                        val recipe = JarvisDemoStore.stop(this)
                        if (recipe == null) reply("कम से कम 2 सुरक्षित बटन क्लिक रिकॉर्ड नहीं हुए। दोबारा कोशिश करें।")
                        else reply("तरीका " + recipe.name + " सेव हुआ। " + recipe.steps.size + " सुरक्षित क्लिक स्टेप सीखे।")
                    } else {
                        val nameInput = EditText(this).apply { hint = "जैसे: YouTube में Search खोलना"; maxLines = 1 }
                        AlertDialog.Builder(this).setTitle("इस तरीके का नाम")
                            .setMessage("रिकॉर्डिंग शुरू करने के बाद लक्ष्य ऐप में सामान्य तरीके से बटन दबाओ। Jarvis केवल सुरक्षित बटन के resource IDs और view प्रकार रखेगा; स्क्रीन टेक्स्ट, टाइप किए शब्द, पासवर्ड या स्क्रीनशॉट नहीं। अधिकतम 15 क्लिक स्टेप।")
                            .setView(nameInput)
                            .setPositiveButton("रिकॉर्डिंग शुरू") { _, _ ->
                                val name = nameInput.text.toString().trim()
                                if (name.isBlank()) reply("पहले तरीके का नाम लिखो।")
                                else { JarvisDemoStore.start(this, name); reply("Demo recording चालू है। अब लक्ष्य ऐप में जाकर तरीका करके दिखाओ। पूरा होने पर Jarvis खोलकर इसी बटन से रिकॉर्डिंग बंद करो।") }
                            }.setNegativeButton("रद्द", null).show()
                    }
                    1 -> showDemoRecipes()
                    2 -> AlertDialog.Builder(this).setTitle("सभी सिखाए तरीके मिटाएँ?")
                        .setMessage("सिर्फ Demo click recipes मिटेंगी। Voice corrections और personal memory सुरक्षित रहेंगी।")
                        .setPositiveButton("मिटाएँ") { _, _ -> JarvisDemoStore.clear(this); reply("सभी Demo तरीके मिटा दिए।") }
                        .setNegativeButton("रद्द", null).show()
                }
            }.setNegativeButton("बंद", null).show()
    }

    private fun showDemoRecipes() {
        val recipes = JarvisDemoStore.recipes(this)
        if (recipes.isEmpty()) { reply("अभी कोई Demo तरीका सेव नहीं है। पहले नया तरीका सिखाएँ।"); return }
        val labels = recipes.map { it.name + " • " + it.packageName.substringAfterLast(".") + " • " + it.steps.size + " स्टेप" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("कौन-सा तरीका चलाना है?")
            .setItems(labels) { _, which ->
                val recipe = recipes[which]
                AlertDialog.Builder(this).setTitle(recipe.name)
                    .setMessage("Jarvis लक्ष्य ऐप खोलेगा और केवल रिकॉर्ड किए सुरक्षित, uniquely matched बटन दबाएगा। स्क्रीन बदलने या बटन स्पष्ट न मिलने पर रुक जाएगा। टेक्स्ट टाइप करना, भेजना, भुगतान या delete करना रिकॉर्ड/रीप्ले नहीं होगा।")
                    .setPositiveButton("चलाएँ") { _, _ ->
                        if (!JarvisAccessibilityService.replayDemo(recipe.id)) reply("Phone Control Accessibility चालू नहीं है या ऐप उपलब्ध नहीं है। पहले अनुमति चालू करें।")
                    }.setNegativeButton("रद्द", null).show()
            }.setNegativeButton("बंद", null).show()
    }
    private fun saveMemoryFact(fact: String) {
        val value = fact.trim().take(240)
        if (value.isBlank()) return
        val memories = prefs.getStringSet("memories", emptySet())?.toMutableSet() ?: mutableSetOf()
        memories.add(value)
        while (memories.size > 60) memories.remove(memories.first())
        prefs.edit().putStringSet("memories", memories.toSet()).apply()
    }

    private fun extractPersonalFact(raw: String): String? {
        val value = raw.trim()
        val patterns = listOf(
            Regex("^(?:मेरा नाम|my name is)\\s+(.+)$", RegexOption.IGNORE_CASE) to "नाम",
            Regex("^मुझे\\s+(.+?)\\s+(?:पसंद है|अच्छा लगता है)$") to "पसंद",
            Regex("^(?:i like|i love)\\s+(.+)$", RegexOption.IGNORE_CASE) to "पसंद",
            Regex("^(?:मेरा पसंदीदा|मेरी पसंदीदा)\\s+(.+)$") to "पसंदीदा"
        )
        for ((pattern, label) in patterns) {
            val match = pattern.matchEntire(value) ?: continue
            val detail = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (detail.isNotBlank() && !detail.contains(Regex("\\b(?:password|passcode|otp|pin)\\b", RegexOption.IGNORE_CASE))) {
                return "$label: " + detail.take(180)
            }
        }
        return null
    }

    private fun showMemory() {
        val memories = prefs.getStringSet("memories", emptySet())?.toList().orEmpty().sorted()
        val body = if (memories.isEmpty()) "अभी कोई सेव की हुई बात नहीं है।\nकहें: 'याद रखो मेरा पसंदीदा रंग नीला है' या 'मुझे क्रिकेट पसंद है'।"
        else memories.joinToString("\n") { "• " + it } +
            "\n\nहाल की बातचीत भी फोन में सेव रहती है।"
        AlertDialog.Builder(this).setTitle("Jarvis की लोकल मेमोरी")
            .setMessage(body).setPositiveButton("ठीक है", null)
            .setNeutralButton("मेमोरी साफ करें") { _, _ -> confirmClearMemory() }.show()
    }

    private fun confirmClearMemory() {
        AlertDialog.Builder(this).setTitle("मेमोरी साफ करें?")
            .setMessage("सेव की गई सभी बातें इस फोन से मिट जाएँगी।")
            .setPositiveButton("साफ करें") { _, _ ->
                prefs.edit().remove("memories").apply()
                reply("लोकल मेमोरी साफ कर दी।")
            }.setNegativeButton("रद्द", null).show()
    }

    private fun showHelp() {
        AlertDialog.Builder(this).setTitle("Jarvis कमांड")
            .setMessage(
                "Voice: भाषा बटन से हिंदी + Hinglish या English चुनें। APK में शामिल Akshar मॉडल से हिंदी/Hinglish आदेश Offline पहचाने जा सकते हैं। पहली बार ऐप मॉडल को अपने निजी storage में कॉपी करेगा; फोन पर अलग डाउनलोड की जरूरत नहीं है।\n\n" +
                "ऐप: 'WhatsApp खोलो', 'Chrome खोलो', 'Calculator खोलो', 'सभी ऐप दिखाओ'\n\n" +
                "ऐप में खोज: 'YouTube खोलकर उसमें तारक मेहता सर्च करो' — Accessibility चालू होनी चाहिए। दूसरे installed apps के नाम भी आज़मा सकते हैं।\n\n" +
                "इंटरनेट खोज: 'इंटरनेट पर सर्च करो राजस्थान की खबरें' — ब्राउज़र में Google Search खुलेगा।\n\n" +
                "स्क्रीन: 'स्क्रीन पढ़ो', 'स्क्रीन समझाओ', 'क्लिक Search', 'लिखो नमस्ते'। स्क्रीन समझाने के लिए भेजने से पहले अनुमति माँगी जाएगी।\n" +
                "UI Learning: Accessibility चालू रहने पर Jarvis ऐप के स्क्रीन लेआउट और सुरक्षित बटन/फ़ील्ड IDs सीखता है। 'सीखे हुए ऐप स्क्रीन देखें' में प्रगति देख या मिटा सकते हैं।\n\n" +
                "नेविगेशन: 'वापस जाओ', 'होम स्क्रीन', 'नीचे स्क्रॉल', 'ऊपर स्क्रॉल'\n\n" +
                "मेमोरी: 'याद रखो मेरा पसंदीदा रंग नीला है', 'मुझे क्या याद है'\n\n" +
                "Wake Word: 'Jarvis' चालू करें। माइक्रोफोन की स्थायी सूचना दिखेगी; Android/बैटरी सेटिंग इसे रोक सकती हैं।\n\n" +
                "बातचीत: Online AI सेटिंग में HTTPS API endpoint, model और API key भरें। इंटरनेट और API शुल्क लागू हो सकते हैं।\n\n" +
                "Voice credits: AksharSTT Lite v4 (Apache 2.0); Piper Pratham Hindi (CC BY-NC-SA 4.0); Vosk Hindi fallback (Apache 2.0)."
            ).setPositiveButton("ठीक है", null).show()
    }

    private fun configureOnline() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 8, 20, 8) }
        val endpoint = EditText(this).apply {
            hint = "HTTPS Chat Completions URL"
            setText(prefs.getString("endpoint", "https://api.openai.com/v1/chat/completions"))
        }
        val key = EditText(this).apply { hint = "API key (ऐप बंद होने पर हटेगी)"; inputType = 129 }
        val model = EditText(this).apply { hint = "Model name"; setText(prefs.getString("model", "gpt-4o-mini")) }
        box.addView(endpoint); box.addView(key); box.addView(model)
        AlertDialog.Builder(this).setTitle("Online AI सेटिंग")
            .setMessage("API key केवल ऐप की RAM में रहेगी, फोन में सेव नहीं होगी। हर सवाल भेजने से पहले पुष्टि होगी। API शुल्क लागू हो सकते हैं।")
            .setView(box)
            .setPositiveButton("सेव करें") { _, _ ->
                val url = endpoint.text.toString().trim()
                val apiKey = key.text.toString().trim()
                val modelName = model.text.toString().trim()
                if (!url.startsWith("https://") || apiKey.isBlank() || modelName.isBlank()) {
                    reply("सही HTTPS URL, API key और model name भरें।")
                } else {
                    onlineApiKey = apiKey
                    prefs.edit().putString("endpoint", url).putString("model", modelName).apply()
                    reply("Online AI सेटिंग तैयार है।")
                }
            }.setNegativeButton("रद्द", null).show()
    }

    private fun confirmOnlineScreenSend(
        endpoint: String, model: String, question: String, screenText: String
    ) {
        AlertDialog.Builder(this).setTitle("स्क्रीन की जानकारी AI को भेजें?")
            .setMessage(
                "Jarvis स्क्रीन का पढ़ा हुआ टेक्स्ट, हाल की बातचीत के कुछ संदेश और सेव की हुई लोकल मेमोरी Online AI को भेजेगा। इसमें निजी जानकारी हो सकती है। Password fields शामिल नहीं किए गए हैं।\n\n" +
                    screenText.take(1000)
            )
            .setPositiveButton("भेजें") { _, _ ->
                askOnline(endpoint, model, onlineApiKey, question + "\n\nVisible screen text:\n" + screenText.take(2400))
            }
            .setNegativeButton("रद्द", null).show()
    }

    private fun confirmOnlineSend(endpoint: String, model: String, question: String) {
        AlertDialog.Builder(this).setTitle("Online AI को सवाल भेजें?")
            .setMessage("यह सवाल, हाल की बातचीत के कुछ संदेश और आपकी सेव की हुई लोकल मेमोरी इंटरनेट के जरिए AI सर्वर को भेजे जा सकते हैं ताकि जवाब में संदर्भ रहे। स्क्रीन की जानकारी अपने-आप शामिल नहीं होगी।\n\nसवाल: " + question.take(500))
            .setPositiveButton("भेजें") { _, _ -> askOnline(endpoint, model, onlineApiKey, question) }
            .setNegativeButton("रद्द", null).show()
    }

    private fun askOnline(endpoint: String, model: String, key: String, question: String) {
        // Include recent saved conversation turns so follow-up questions have context.
        // The latest user question is already appended by handle(); do not duplicate it.
        val previousConversation = history.dropLast(1).takeLast(16).toList()
        reply("Online AI से जवाब ला रहा हूँ…", false)
        thread {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 30000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer " + key)
                }
                val memory = prefs.getStringSet("memories", emptySet())?.joinToString("; ").orEmpty()
                val systemText = "You are Jarvis, a concise helpful personal assistant. Reply in the same language as the user (Hindi, English, or Hinglish). User's saved local notes: " + memory
                val messages = org.json.JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemText))
                previousConversation.forEach { line ->
                    when {
                        line.startsWith("तुम: ") -> messages.put(
                            JSONObject().put("role", "user").put("content", line.removePrefix("तुम: ").take(1200))
                        )
                        line.startsWith("Jarvis: ") -> messages.put(
                            JSONObject().put("role", "assistant").put("content", line.removePrefix("Jarvis: ").take(1200))
                        )
                    }
                }
                messages.put(JSONObject().put("role", "user").put("content", question))
                val body = JSONObject().put("model", model).put("messages", messages).toString()
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) error("HTTP $code")
                val answer = JSONObject(response).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content")
                runOnUiThread { reply(answer) }
            } catch (_: Exception) {
                runOnUiThread { reply("Online AI से कनेक्शन नहीं हुआ। इंटरनेट, URL, API key और model जाँचें।") }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun loadHistory() {
        val saved = prefs.getString("chat_history", "").orEmpty()
        if (saved.isNotBlank()) history.addAll(saved.split("\n").takeLast(80))
    }

    private fun append(message: String) {
        history.add(message.take(1200))
        while (history.size > 80) history.removeAt(0)
        prefs.edit().putString("chat_history", history.joinToString("\n")).apply()
        log.append("\n\n" + message)
    }

    private fun reply(message: String, speak: Boolean = true) {
        append("Jarvis: " + message)
        if (speak) {
            // Prefer the downloaded offline Hindi voice; use Android TTS as a fallback.
            if (::voice.isInitialized && voice.recognitionLanguage != "en" && voice.hasOfflineTts()) {
                voice.speak(message.take(500))
            } else {
                tts.speak(message.take(500), TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply")
            }
        }
    }

    override fun onDestroy() {
        if (wakeReceiverRegistered) {
            try { unregisterReceiver(wakeReceiver) } catch (_: Exception) {}
            wakeReceiverRegistered = false
        }
        onlineApiKey = ""
        LocalAiBrain.unload()
        if (::voice.isInitialized) voice.release()
        if (::tts.isInitialized) {
            tts.stop()
            tts.shutdown()
        }
        super.onDestroy()
    }
}
