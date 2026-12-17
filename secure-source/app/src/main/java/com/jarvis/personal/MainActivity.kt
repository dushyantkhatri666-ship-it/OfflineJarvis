package com.jarvis.personal

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.provider.Settings
import android.view.Gravity
import android.widget.*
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
    private lateinit var tts: TextToSpeech
    private val prefs by lazy { getSharedPreferences("jarvis_settings", MODE_PRIVATE) }
    private var onlineApiKey = ""
    private val speechRequest = 7101
    private val history = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        loadHistory()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 20, 18, 14)
        }
        val heading = TextView(this).apply {
            text = "JARVIS  •  PERSONAL ASSISTANT"
            textSize = 21f
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 16)
        }
        input = EditText(this).apply {
            hint = "बोलें या कमांड लिखें…"
            textSize = 16f
            setSingleLine(false)
        }
        val row = LinearLayout(this)
        val speak = Button(this).apply {
            text = "🎙 बोलें"
            setOnClickListener { startVoice() }
        }
        val run = Button(this).apply {
            text = "भेजें"
            setOnClickListener {
                val command = input.text.toString()
                input.setText("")
                handle(command)
            }
        }
        row.addView(speak, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(run, LinearLayout.LayoutParams(0, -2, 1f))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        controls.addView(Button(this).apply {
            text = "फोन कंट्रोल अनुमति चालू करें"
            setOnClickListener { showAccessibilityInfo() }
        })
        controls.addView(Button(this).apply {
            text = "Online AI सेटिंग"
            setOnClickListener { configureOnline() }
        })
        controls.addView(Button(this).apply {
            text = "मेमोरी देखें"
            setOnClickListener { showMemory() }
        })
        controls.addView(Button(this).apply {
            text = "कमांड सहायता"
            setOnClickListener { showHelp() }
        })

        log = TextView(this).apply {
            textSize = 15f
            setPadding(4, 12, 4, 12)
            text = "नमस्ते! मैं Jarvis हूँ। आप मुझसे बोलकर या लिखकर बात कर सकते हैं।\n"
        }
        history.forEach { log.append("\n" + it) }
        val scroll = ScrollView(this).apply { addView(log) }

        root.addView(heading)
        root.addView(input)
        root.addView(row)
        root.addView(controls)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts.setLanguage(Locale("hi", "IN"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.US)
            }
        }
    }

    private fun startVoice() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Jarvis को कमांड दें")
            }
            startActivityForResult(intent, speechRequest)
        } catch (_: Exception) {
            reply("फोन में Speech Recognition सेवा उपलब्ध नहीं है।")
        }
    }

    @Deprecated("Legacy activity result API for Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == speechRequest && resultCode == RESULT_OK) {
            val words = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            input.setText(words)
            input.setSelection(input.text.length)
            handle(words)
        }
    }

    private fun handle(raw: String) {
        val query = raw.trim()
        if (query.isEmpty()) return
        append("तुम: " + query)
        val command = query.lowercase(Locale.ROOT).trim()

        when {
            command.startsWith("याद रखो ") || command.startsWith("याद रखना ") ||
                command.startsWith("remember ") || command.startsWith("मेरी पसंद ") -> {
                val fact = query.substringAfter(' ').trim()
                if (fact.isNotBlank()) {
                    val memories = prefs.getStringSet("memories", emptySet())?.toMutableSet() ?: mutableSetOf()
                    memories.add(fact.take(240))
                    prefs.edit().putStringSet("memories", memories).apply()
                    reply("ठीक है, यह बात फोन की लोकल मेमोरी में सेव कर ली।")
                } else reply("क्या याद रखना है, वह भी बताइए।")
            }
            command.contains("मुझे क्या याद") || command.contains("मेरी मेमोरी") ||
                command == "memory" || command == "show memory" -> showMemory()
            command.contains("मेमोरी साफ") || command == "clear memory" -> confirmClearMemory()
            command.contains("व्हाट्सएप") || command.contains("whatsapp") ||
                command.contains("यूट्यूब") || command.contains("youtube") ||
                command.contains("क्रोम") || command.contains("chrome") ||
                command.startsWith("खोलो ") || command.startsWith("open ") ||
                command.startsWith("ओपन ") || command.startsWith("चालू करो ") ||
                command.startsWith("जाओ ") -> openRequestedApp(query)
            command.contains("स्क्रीन पढ़") || command.contains("स्क्रीन पर क्या") ||
                command.contains("क्या दिख") || command.contains("read screen") -> {
                val value = JarvisAccessibilityService.readScreen()
                reply(if (value.isBlank()) "स्क्रीन नहीं पढ़ पाया। पहले फोन कंट्रोल की Accessibility अनुमति चालू करें।" else value)
            }
            command.startsWith("क्लिक ") || command.startsWith("दबाओ ") ||
                command.startsWith("click ") || command.startsWith("tap text ") -> {
                val target = query.substringAfter(' ').trim()
                reply(if (JarvisAccessibilityService.clickText(target)) target + " पर क्लिक कर दिया।" else target + " स्क्रीन पर नहीं मिला।")
            }
            command.startsWith("लिखो ") || command.startsWith("टाइप ") ||
                command.startsWith("type ") -> {
                val value = query.substringAfter(' ').trim()
                reply(if (JarvisAccessibilityService.typeText(value)) "टेक्स्ट भर दिया।" else "टेक्स्ट नहीं भर पाया। पहले सही इनपुट बॉक्स चुनें और Accessibility चालू रखें।")
            }
            command.contains("नीचे स्क्रॉल") || command.contains("scroll down") ||
                command.contains("नीचे जाओ") -> reply(if (JarvisAccessibilityService.scroll("down")) "नीचे स्क्रॉल किया।" else "स्क्रॉल नहीं हो पाया।")
            command.contains("ऊपर स्क्रॉल") || command.contains("scroll up") ||
                command.contains("ऊपर जाओ") -> reply(if (JarvisAccessibilityService.scroll("up")) "ऊपर स्क्रॉल किया।" else "स्क्रॉल नहीं हो पाया।")
            command.contains("वापस") || command == "back" -> globalAction("back")
            command.contains("होम स्क्रीन") || command == "home" || command == "होम" -> globalAction("home")
            command.contains("समय") || command == "time" -> {
                val time = SimpleDateFormat("hh:mm a", Locale("hi", "IN")).format(Date())
                reply("अभी समय है " + time)
            }
            command.contains("तुम कौन") || command.contains("तुम्हारा नाम") ||
                command == "hello" || command == "नमस्ते" || command == "हेलो" ->
                reply("मैं Jarvis हूँ। मैं ऐप खोल सकता हूँ, स्क्रीन पढ़ सकता हूँ और आपकी अनुमति से स्क्रीन पर क्लिक, टाइप और स्क्रॉल कर सकता हूँ।")
            else -> {
                val endpoint = prefs.getString("endpoint", "") ?: ""
                val model = prefs.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini"
                if (endpoint.isNotBlank() && onlineApiKey.isNotBlank()) {
                    confirmOnlineSend(endpoint, model, query)
                } else {
                    reply("यह सवाल Offline कमांड से हल नहीं हो पाया। सामान्य कमांड के लिए 'कमांड सहायता' दबाएँ। बातचीत वाले सवालों के लिए Online AI सेटअप करना होगा।")
                }
            }
        }
    }

    private fun openRequestedApp(query: String) {
        val cleaned = query.lowercase(Locale.ROOT)
            .removePrefix("खोलो").removePrefix("ओपन").removePrefix("open")
            .removePrefix("चालू करो").removePrefix("जाओ").trim()
            .replace("ऐप", "").replace("app", "").trim()
        val known = when {
            cleaned.contains("whatsapp") || cleaned.contains("व्हाट्सएप") -> "whatsapp"
            cleaned.contains("youtube") || cleaned.contains("यूट्यूब") -> "youtube"
            cleaned.contains("chrome") || cleaned.contains("क्रोम") -> "chrome"
            else -> cleaned
        }
        val launchIntent = packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).firstOrNull { info ->
            val label = info.loadLabel(packageManager).toString().lowercase(Locale.ROOT)
            val pkg = info.activityInfo.packageName.lowercase(Locale.ROOT)
            known.isNotBlank() && (label.contains(known) || pkg.contains(known))
        }?.let { info ->
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(info.activityInfo.packageName, info.activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchIntent != null) {
            try {
                startActivity(launchIntent)
                reply("ऐप खोल रहा हूँ।")
            } catch (_: Exception) { reply("यह ऐप नहीं खुल पाया।") }
        } else {
            reply("उस नाम का ऐप नहीं मिला। ऐप का वही नाम बोलें जो फोन की स्क्रीन पर दिखता है।")
        }
    }

    private fun globalAction(action: String) {
        reply(if (JarvisAccessibilityService.global(action)) "ठीक है।" else "पहले फोन कंट्रोल की Accessibility अनुमति चालू करें।")
    }

    private fun showAccessibilityInfo() {
        AlertDialog.Builder(this)
            .setTitle("फोन कंट्रोल अनुमति")
            .setMessage("Android Accessibility चालू करने पर Jarvis आपके कहने पर स्क्रीन का टेक्स्ट पढ़ सकता है, क्लिक/टाइप/स्क्रॉल कर सकता है और Back/Home कर सकता है। पासवर्ड बॉक्स को पढ़ना या उनमें टाइप करना बंद है। इसे केवल तभी चालू करें जब आप इस सुविधा का उपयोग करना चाहते हों।")
            .setPositiveButton("सेटिंग खोलें") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .setNegativeButton("रद्द", null).show()
    }

    private fun showMemory() {
        val memories = prefs.getStringSet("memories", emptySet())?.toList().orEmpty()
        val body = if (memories.isEmpty()) "अभी कोई सेव की हुई बात नहीं है।\nकहें: 'याद रखो मेरा पसंदीदा रंग नीला है'।"
        else memories.joinToString("\n") { "• " + it }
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
                "ऐप: 'WhatsApp खोलो', 'Chrome खोलो', 'खोलो Calculator'\n\n" +
                "स्क्रीन: 'स्क्रीन पढ़ो', 'क्लिक Search', 'लिखो नमस्ते'\n\n" +
                "नेविगेशन: 'वापस जाओ', 'होम स्क्रीन', 'नीचे स्क्रॉल', 'ऊपर स्क्रॉल'\n\n" +
                "मेमोरी: 'याद रखो मेरा पसंदीदा रंग नीला है', 'मुझे क्या याद है'\n\n" +
                "बातचीत: Online AI सेटिंग में अपना HTTPS API endpoint, model और API key भरें।"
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
            .setMessage("API key केवल ऐप की RAM में रहेगी, फोन में सेव नहीं होगी। हर सवाल भेजने से पहले पुष्टि होगी। API इस्तेमाल करने पर provider के शुल्क लागू हो सकते हैं।")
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

    private fun confirmOnlineSend(endpoint: String, model: String, question: String) {
        AlertDialog.Builder(this).setTitle("Online AI को सवाल भेजें?")
            .setMessage("यह सवाल इंटरनेट के जरिए AI सर्वर को भेजा जाएगा। स्क्रीन की जानकारी अपने-आप शामिल नहीं होगी।\n\n" + question.take(500))
            .setPositiveButton("भेजें") { _, _ -> askOnline(endpoint, model, onlineApiKey, question) }
            .setNegativeButton("रद्द", null).show()
    }

    private fun askOnline(endpoint: String, model: String, key: String, question: String) {
        reply("Online AI से जवाब ला रहा हूँ…", false)
        thread {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 15000; readTimeout = 30000; doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer " + key)
                }
                val memory = prefs.getStringSet("memories", emptySet())?.joinToString("; ").orEmpty()
                val systemText = "You are Jarvis, a concise helpful Hindi/Hinglish personal assistant. User's saved local notes: " + memory
                val messages = org.json.JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemText))
                    .put(JSONObject().put("role", "user").put("content", question))
                val body = JSONObject().put("model", model).put("messages", messages).toString()
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw Exception("HTTP " + code)
                val answer = JSONObject(response).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content")
                runOnUiThread { reply(answer) }
            } catch (_: Exception) {
                runOnUiThread { reply("Online AI से कनेक्शन नहीं हुआ। इंटरनेट, URL, API key और model जाँचें।") }
            } finally { connection?.disconnect() }
        }
    }

    private fun loadHistory() {
        val saved = prefs.getString("chat_history", "").orEmpty()
        if (saved.isNotBlank()) history.addAll(saved.split("\n").takeLast(40))
    }

    private fun append(message: String) {
        history.add(message.take(1200))
        while (history.size > 40) history.removeAt(0)
        prefs.edit().putString("chat_history", history.joinToString("\n")).apply()
        log.append("\n\n" + message)
    }

    private fun reply(message: String, speak: Boolean = true) {
        append("Jarvis: " + message)
        if (speak) tts.speak(message.take(1600), TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply")
    }

    override fun onDestroy() {
        onlineApiKey = ""
        tts.stop()
        tts.shutdown()
        super.onDestroy()
    }
}
