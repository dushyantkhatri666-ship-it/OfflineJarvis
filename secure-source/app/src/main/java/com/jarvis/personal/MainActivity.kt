package com.jarvis.personal

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.provider.Settings
import android.view.View
import android.widget.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import org.json.JSONObject
import kotlin.concurrent.thread

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private lateinit var log: TextView
    private lateinit var input: EditText
    private lateinit var tts: TextToSpeech
    private val prefs by lazy { getSharedPreferences("jarvis_settings", MODE_PRIVATE) }

    // The API key is intentionally kept only in memory. It is never written to
    // SharedPreferences, logs, or the screen-reading service.
    private var onlineApiKey: String = ""
    private val speechRequest = 7101

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 24, 20, 16)
        }
        val heading = TextView(this).apply {
            text = "OFFLINE JARVIS"
            textSize = 24f
        }
        input = EditText(this).apply {
            hint = "हिंदी में कमांड लिखें या बोलें…"
        }
        val row = LinearLayout(this)
        val speak = Button(this).apply {
            text = "🎙 बोलें"
            setOnClickListener { startVoice() }
        }
        val run = Button(this).apply {
            text = "चलाएँ"
            setOnClickListener { handle(input.text.toString()) }
        }
        row.addView(speak, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(run, LinearLayout.LayoutParams(0, -2, 1f))

        val access = Button(this).apply {
            text = "फोन कंट्रोल चालू करें"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Jarvis Phone Control")
                    .setMessage(
                        "फोन कंट्रोल के लिए Android Accessibility जरूरी है। " +
                        "इसे चालू करने पर Jarvis आपकी स्क्रीन का दिखाई देने वाला टेक्स्ट पढ़ " +
                        "और आपके कहने पर क्लिक/टाइप कर सकता है। पासवर्ड फ़ील्ड नहीं पढ़ेगा। " +
                        "स्क्रीन का टेक्स्ट अपने-आप इंटरनेट पर नहीं भेजा जाता।"
                    )
                    .setPositiveButton("Accessibility सेटिंग खोलें") { _, _ ->
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    .setNegativeButton("रद्द", null)
                    .show()
            }
        }
        val screen = Button(this).apply {
            text = "अभी की स्क्रीन पढ़ें"
            setOnClickListener {
                val value = JarvisAccessibilityService.readScreen()
                reply(
                    if (value.isBlank()) "स्क्रीन का टेक्स्ट नहीं मिला। Accessibility चालू करें या सुरक्षित स्क्रीन से बाहर आएँ।"
                    else value
                )
            }
        }
        val online = Button(this).apply {
            text = "Online AI सेटिंग"
            setOnClickListener { configureOnline() }
        }
        log = TextView(this).apply {
            textSize = 16f
            text = "नमस्ते! मैं Jarvis हूँ। Offline कमांड आज़माएँ।"
        }
        val scroll = ScrollView(this).apply { addView(log) }

        root.addView(heading)
        root.addView(input)
        root.addView(row)
        root.addView(access)
        root.addView(screen)
        root.addView(online)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts.setLanguage(Locale("hi", "IN"))
            if (result == TextToSpeech.LANG_MISSING_DATA ||
                result == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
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
            // Speech is handled by Android's installed recognition provider.
            startActivityForResult(intent, speechRequest)
        } catch (_: Exception) {
            reply("इस फोन में Speech Recognition सेवा उपलब्ध नहीं है।")
        }
    }

    @Deprecated("Legacy activity result API for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == speechRequest && resultCode == RESULT_OK) {
            val words = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull().orEmpty()
            input.setText(words)
            handle(words)
        }
    }

    private fun handle(raw: String) {
        val query = raw.trim()
        if (query.isEmpty()) return
        append("तुम: $query")
        val command = query.lowercase(Locale.ROOT)

        when {
            command.contains("व्हाट्सएप") || command.contains("whatsapp") ->
                openPackage("com.whatsapp")
            command.contains("यूट्यूब") || command.contains("youtube") ->
                openPackage("com.google.android.youtube")
            command.contains("क्रोम") || command.contains("chrome") ->
                openPackage("com.android.chrome")
            command.contains("सेटिंग") || command.contains("settings") ->
                startActivity(Intent(Settings.ACTION_SETTINGS))
            command.contains("वापस") || command == "back" ->
                act("back")
            command.contains("होम") || command == "home" ->
                act("home")
            command.contains("स्क्रीन पढ़") || command.contains("read screen") -> {
                val value = JarvisAccessibilityService.readScreen()
                reply(if (value.isBlank()) "स्क्रीन पढ़ने के लिए Accessibility चालू करें।" else value)
            }
            command.startsWith("क्लिक ") || command.startsWith("click ") -> {
                val target = query.substringAfter(' ').trim()
                reply(
                    if (JarvisAccessibilityService.clickText(target)) "$target पर क्लिक किया।"
                    else "$target नहीं मिला।"
                )
            }
            command.startsWith("लिखो ") || command.startsWith("type ") -> {
                val value = query.substringAfter(' ').trim()
                reply(
                    if (JarvisAccessibilityService.typeText(value)) "टेक्स्ट भर दिया।"
                    else "टेक्स्ट नहीं भर पाया। पासवर्ड फ़ील्ड में टाइप करना बंद है।"
                )
            }
            command.contains("स्क्रॉल नीचे") || command.contains("scroll down") ->
                reply(
                    if (JarvisAccessibilityService.scrollDown()) "नीचे स्क्रॉल किया।"
                    else "स्क्रॉल नहीं कर पाया।"
                )
            command.contains("क्या याद") ->
                reply("इस सुरक्षित संस्करण में निजी कमांड या बातचीत फोन में सेव नहीं की जाती।")
            else -> {
                val endpoint = prefs.getString("endpoint", "") ?: ""
                val model = prefs.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini"
                if (endpoint.isNotBlank() && onlineApiKey.isNotBlank()) {
                    confirmOnlineSend(endpoint, model, query)
                } else {
                    reply("यह कमांड Offline सेट में नहीं है। Online AI के लिए सेटिंग में HTTPS URL और API key डालें।")
                }
            }
        }
    }

    private fun openPackage(packageName: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            startActivity(launchIntent)
            reply("ऐप खोल रहा हूँ।")
        } else {
            reply("यह ऐप फोन में इंस्टॉल नहीं है।")
        }
    }

    private fun act(action: String) {
        reply(
            if (JarvisAccessibilityService.global(action)) "ठीक है।"
            else "पहले Jarvis Phone Control Accessibility चालू करें।"
        )
    }

    private fun configureOnline() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
        }
        val endpoint = EditText(this).apply {
            hint = "HTTPS Chat Completions URL"
            setText(prefs.getString("endpoint", "https://api.openai.com/v1/chat/completions"))
        }
        val key = EditText(this).apply {
            hint = "API key (इस बार टाइप करें; फोन में सेव नहीं होगी)"
            inputType = 129
        }
        val model = EditText(this).apply {
            hint = "Model name"
            setText(prefs.getString("model", "gpt-4o-mini"))
        }
        box.addView(endpoint)
        box.addView(key)
        box.addView(model)

        AlertDialog.Builder(this)
            .setTitle("Online AI")
            .setMessage(
                "API key केवल इस ऐप के खुले रहने तक मेमोरी में रहेगी। " +
                "हर ऑनलाइन सवाल भेजने से पहले पुष्टि माँगी जाएगी।"
            )
            .setView(box)
            .setPositiveButton("सेव करें") { _, _ ->
                val url = endpoint.text.toString().trim()
                val apiKey = key.text.toString().trim()
                val modelName = model.text.toString().trim()
                if (!url.startsWith("https://") || apiKey.isBlank() || modelName.isBlank()) {
                    reply("सही HTTPS URL, API key और model name भरें।")
                } else {
                    onlineApiKey = apiKey
                    prefs.edit()
                        .putString("endpoint", url)
                        .putString("model", modelName)
                        .apply()
                    reply("Online AI सेटिंग तैयार है। API key इस फोन में सेव नहीं हुई।")
                }
            }
            .setNegativeButton("रद्द", null)
            .show()
    }

    private fun confirmOnlineSend(endpoint: String, model: String, question: String) {
        AlertDialog.Builder(this)
            .setTitle("Online AI को सवाल भेजें?")
            .setMessage(
                "यह सवाल इंटरनेट के जरिए चुने गए AI सर्वर को भेजा जाएगा। " +
                "स्क्रीन की जानकारी अपने-आप शामिल नहीं होगी।\n\n" +
                question.take(500)
            )
            .setPositiveButton("भेजें") { _, _ ->
                askOnline(endpoint, model, onlineApiKey, question)
            }
            .setNegativeButton("रद्द", null)
            .show()
    }

    private fun askOnline(endpoint: String, model: String, key: String, question: String) {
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
                    setRequestProperty("Authorization", "Bearer $key")
                }
                val body = JSONObject()
                    .put("model", model)
                    .put(
                        "messages",
                        org.json.JSONArray().put(
                            JSONObject().put("role", "user").put("content", question)
                        )
                    )
                    .toString()
                connection.outputStream.use {
                    it.write(body.toByteArray(Charsets.UTF_8))
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw Exception("Server error $code")
                val answer = JSONObject(response)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                runOnUiThread { reply(answer) }
            } catch (_: Exception) {
                runOnUiThread { reply("Online AI से कनेक्शन नहीं हो पाया। URL, इंटरनेट और API key जाँचें।") }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun reply(message: String, speak: Boolean = true) {
        append("Jarvis: $message")
        if (speak) {
            tts.speak(message.take(1600), TextToSpeech.QUEUE_FLUSH, null, "jarvis_reply")
        }
    }

    private fun append(message: String) {
        log.append("\n\n$message")
    }

    override fun onDestroy() {
        onlineApiKey = ""
        tts.stop()
        tts.shutdown()
        super.onDestroy()
    }
}
