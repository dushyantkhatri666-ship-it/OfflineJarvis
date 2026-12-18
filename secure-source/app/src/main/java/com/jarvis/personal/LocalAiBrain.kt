package com.jarvis.personal

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** One-time GGUF download and fully local Qwen inference. */
object LocalAiBrain {
    private const val MODEL_NAME = "Qwen2.5-0.5B-Instruct-Q3_K_S.gguf"
    private const val MODEL_URL = "https://huggingface.co/bartowski/Qwen2.5-0.5B-Instruct-GGUF/resolve/9a019c5233eea20db2c2cd48f9680fb0408e962d/Qwen2.5-0.5B-Instruct-Q3_K_S.gguf?download=true"
    private const val MODEL_SHA256 = "468787b643ef9081a75c6e7bd98da987f46583250248e0a0a7aca173308e8d34"
    private const val MIN_MODEL_BYTES = 300L * 1024L * 1024L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    @Volatile private var libraryLoaded = false
    @Volatile private var modelLoaded = false

    private fun modelFile(context: Context): File {
        val directory = File(context.applicationContext.filesDir, "ai-models")
        if (!directory.exists()) directory.mkdirs()
        return File(directory, MODEL_NAME)
    }

    fun isDownloaded(context: Context): Boolean {
        val file = modelFile(context)
        return file.isFile && file.length() >= MIN_MODEL_BYTES
    }

    fun download(context: Context, onProgress: (Int) -> Unit, onComplete: (Boolean, String) -> Unit) {
        if (busy.getAndSet(true)) {
            onComplete(false, "AI मॉडल का दूसरा काम पहले से चल रहा है।")
            return
        }
        thread(name = "JarvisModelDownload") {
            var connection: HttpURLConnection? = null
            val target = modelFile(context)
            val temporary = File(target.parentFile, "$MODEL_NAME.part")
            try {
                if (isDownloaded(context) && sha256(target) == MODEL_SHA256) {
                    mainHandler.post { onComplete(true, "AI मॉडल पहले से डाउनलोड और सत्यापित है।") }
                    return@thread
                }
                temporary.delete()
                connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 30000
                    readTimeout = 60000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "OfflineJarvis-Android")
                }
                connection.connect()
                val code = connection.responseCode
                if (code !in 200..299) error("डाउनलोड सर्वर ने HTTP $code दिया।")
                val total = connection.contentLengthLong
                var downloaded = 0L
                BufferedInputStream(connection.inputStream).use { input ->
                    FileOutputStream(temporary).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            downloaded += count
                            if (total > 0) {
                                val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                mainHandler.post { onProgress(percent) }
                            }
                        }
                        output.fd.sync()
                    }
                }
                if (temporary.length() < MIN_MODEL_BYTES) error("मॉडल अधूरा डाउनलोड हुआ। फिर कोशिश करें।")
                if (!sha256(temporary).equals(MODEL_SHA256, ignoreCase = true)) {
                    error("मॉडल checksum सही नहीं मिला; फाइल हटाई गई।")
                }
                if (target.exists()) target.delete()
                if (!temporary.renameTo(target)) error("मॉडल फाइल फोन में सेव नहीं हो पाई।")
                mainHandler.post { onProgress(100) }
                mainHandler.post { onComplete(true, "Qwen2.5 Local AI Brain डाउनलोड और checksum से सत्यापित हो गया। अब AI चैट ऑफलाइन चलेगी।") }
            } catch (e: Exception) {
                temporary.delete()
                mainHandler.post { onComplete(false, e.message ?: "मॉडल डाउनलोड नहीं हो पाया।") }
            } finally {
                connection?.disconnect()
                busy.set(false)
            }
        }
    }

    fun ask(context: Context, prompt: String, callback: (Boolean, String) -> Unit) {
        if (busy.getAndSet(true)) {
            callback(false, "AI पहले से जवाब बना रहा है।")
            return
        }
        thread(name = "JarvisLocalInference") {
            try {
                val file = modelFile(context)
                if (!file.isFile || file.length() < MIN_MODEL_BYTES) error("पहले Local AI मॉडल डाउनलोड करें।")
                if (!libraryLoaded) {
                    System.loadLibrary("jarvis-llama")
                    libraryLoaded = true
                }
                if (!modelLoaded) {
                    if (!nativeLoad(file.absolutePath)) error("फोन में AI मॉडल लोड नहीं हो पाया। RAM कम हो सकती है।")
                    modelLoaded = true
                }
                val chatPrompt = "<|im_start|>system\nतुम Jarvis हो। उपयोगकर्ता को सरल हिंदी या Hinglish में मदद करो। तथ्य न पता हों तो साफ बताओ।<|im_end|>\n" +
                    "<|im_start|>user\n" + prompt.take(2600) + "<|im_end|>\n<|im_start|>assistant\n"
                val answer = nativeGenerate(chatPrompt, 72).trim()
                if (answer.isBlank()) error("AI ने खाली जवाब दिया। छोटा सवाल पूछकर फिर कोशिश करें।")
                mainHandler.post { callback(true, answer.take(1800)) }
            } catch (e: Exception) {
                mainHandler.post { callback(false, e.message ?: "Local AI में त्रुटि हुई।") }
            } finally {
                // This phone has only 2 GB RAM. Release the 0.5B model after each answer
                // so it does not remain resident and slow down the rest of Android.
                if (modelLoaded && libraryLoaded) {
                    try { nativeUnload() } catch (_: Exception) {}
                    modelLoaded = false
                }
                busy.set(false)
            }
        }
    }

    fun unload() {
        if (modelLoaded && libraryLoaded) {
            try { nativeUnload() } catch (_: Exception) {}
            modelLoaded = false
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private external fun nativeLoad(modelPath: String): Boolean
    private external fun nativeGenerate(prompt: String, maxTokens: Int): String
    private external fun nativeUnload()
}
