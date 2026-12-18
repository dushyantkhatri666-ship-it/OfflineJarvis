package com.jarvis.personal

import org.json.JSONObject
import java.io.File

/**
 * Offline Hinglish speech recognition using AksharSTT Lite v4 and Cactus Needle 3.
 * The native engine is process-global, so loading and transcription are serialized.
 */
internal object AksharEngine {
    private val lock = Any()
    private var loadedFile: String? = null
    private var loadedModified: Long = 0L

    val available: Boolean by lazy {
        runCatching { System.loadLibrary("wmwhistle") }.isSuccess
    }

    @JvmStatic private external fun nativeLoad(model: ByteArray): String?
    @JvmStatic private external fun nativeTranscribe(
        pcm: FloatArray,
        language: String?,
        keywords: String?
    ): String

    fun warm(modelFile: File) = synchronized(lock) {
        check(available) { "इस फोन के लिए Akshar native engine उपलब्ध नहीं है" }
        val path = modelFile.canonicalPath
        val modified = modelFile.lastModified()
        if (loadedFile != path || loadedModified != modified) {
            require(modelFile.isFile && modelFile.length() > 1_000_000L) { "Akshar model file नहीं मिली या अधूरी है" }
            val error = nativeLoad(modelFile.readBytes())
            if (error != null) throw IllegalStateException(error)
            loadedFile = path
            loadedModified = modified
        }
    }

    fun transcribe(modelFile: File, pcm: FloatArray, language: String = "hi"): String = synchronized(lock) {
        check(available) { "इस फोन के लिए Akshar native engine उपलब्ध नहीं है" }
        require(pcm.isNotEmpty() && pcm.size <= 16000 * 30) { "Audio clip 30 seconds से छोटा होना चाहिए" }
        warm(modelFile)
        val response = JSONObject(nativeTranscribe(pcm, if (language == "en") "en" else "hi", null))
        val error = response.optString("error")
        if (error.isNotBlank()) throw IllegalStateException(error)
        response.optString("text").trim()
    }
}
