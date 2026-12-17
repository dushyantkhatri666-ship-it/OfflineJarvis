package com.jarvis.personal

import android.content.Context
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

class OfflineVoiceEngine(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onRecognized: (String) -> Unit
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val modelsRoot = File(app.filesDir, "voice-models")
    private val ttsRoot = File(modelsRoot, "hindi-tts")
    private val sttRoot = File(modelsRoot, "hindi-stt")

    @Volatile private var voskModel: Model? = null
    @Volatile private var recognizer: Recognizer? = null
    @Volatile private var speechService: SpeechService? = null
    @Volatile private var tts: OfflineTts? = null
    @Volatile private var listening = false
    @Volatile private var phonemizerReady = false

    fun modelsReady(): Boolean = locateTtsFiles() != null && locateVoskModel() != null
    fun isListening(): Boolean = listening

    fun downloadModels() {
        if (!busy.compareAndSet(false, true)) {
            status("मॉडल डाउनलोड पहले से चल रहा है…")
            return
        }
        worker.execute {
            try {
                modelsRoot.mkdirs()
                status("हिंदी आवाज़ मॉडल डाउनलोड हो रहा है…")
                if (locateTtsFiles() == null) {
                    val archive = File(modelsRoot, "hindi-tts-int8.tar.bz2")
                    downloadFile(
                        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-hi_IN-pratham-medium-int8.tar.bz2",
                        archive,
                        "हिंदी बोलने वाला मॉडल"
                    )
                    if (ttsRoot.exists()) ttsRoot.deleteRecursively()
                    ttsRoot.mkdirs()
                    extractTarBz2(archive, ttsRoot)
                    archive.delete()
                    if (locateTtsFiles() == null) error("हिंदी TTS मॉडल की फाइलें नहीं मिलीं")
                }

                status("हिंदी आवाज़ पहचान मॉडल डाउनलोड हो रहा है…")
                if (locateVoskModel() == null) {
                    val archive = File(modelsRoot, "vosk-hindi-small.zip")
                    downloadFile(
                        "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip",
                        archive,
                        "हिंदी सुनने वाला मॉडल"
                    )
                    if (sttRoot.exists()) sttRoot.deleteRecursively()
                    sttRoot.mkdirs()
                    extractZip(archive, sttRoot)
                    archive.delete()
                    if (locateVoskModel() == null) error("हिंदी STT मॉडल की फाइलें नहीं मिलीं")
                }
                status("दोनों हिंदी मॉडल तैयार हैं। अब बेसिक आवाज़ पहचान और बोलना Offline चलेगा।")
            } catch (e: Exception) {
                status("मॉडल डाउनलोड नहीं हुआ: ${e.message ?: "नेटवर्क/स्टोरेज की समस्या"}")
            } finally {
                busy.set(false)
            }
        }
    }

    fun startListening() {
        if (listening) return
        worker.execute {
            try {
                releaseTts()
                val dir = locateVoskModel() ?: error("पहले हिंदी मॉडल डाउनलोड करें")
                status("हिंदी आवाज़ पहचान शुरू हो रही है…")
                val model = Model(dir.absolutePath)
                val rec = Recognizer(model, 16000.0f)
                val service = SpeechService(rec, 16000.0f)
                voskModel = model
                recognizer = rec
                speechService = service
                listening = true
                val utteranceDelivered = AtomicBoolean(false)
                val completedSegments = StringBuilder()
                var pauseRunnable: Runnable? = null

                fun scheduleAfterSilence(delayMs: Long) {
                    pauseRunnable?.let { main.removeCallbacks(it) }
                    val task = Runnable {
                        val finalText = completedSegments.toString().trim()
                        if (finalText.isNotBlank() && utteranceDelivered.compareAndSet(false, true)) {
                            // Stop and release the native recognizer off the UI thread.
                            worker.execute {
                                try { service.stop() } catch (_: Exception) {}
                                cleanupRecognizer()
                            }
                            onRecognized(finalText)
                        }
                    }
                    pauseRunnable = task
                    main.postDelayed(task, delayMs)
                }

                service.startListening(object : RecognitionListener {
                    override fun onPartialResult(hypothesis: String?) {
                        val partial = parsePartial(hypothesis)
                        if (partial.isNotBlank()) {
                            // A new word arrived: restart the 2-second silence window.
                            scheduleAfterSilence(2000L)
                        }
                    }
                    override fun onResult(hypothesis: String?) {
                        val segment = parseText(hypothesis)
                        if (segment.isNotBlank()) {
                            if (completedSegments.isNotEmpty()) completedSegments.append(" ")
                            completedSegments.append(segment)
                            scheduleAfterSilence(2000L)
                        }
                    }
                    override fun onFinalResult(hypothesis: String?) {
                        val segment = parseText(hypothesis)
                        if (segment.isNotBlank() && !utteranceDelivered.get()) {
                            if (completedSegments.isNotEmpty()) completedSegments.append(" ")
                            completedSegments.append(segment)
                        }
                        scheduleAfterSilence(2000L)
                    }
                    override fun onError(exception: Exception?) {
                        status("आवाज़ पहचान में समस्या: ${exception?.message ?: "माइक जाँचें"}")
                        worker.execute { cleanupRecognizer() }
                    }
                    override fun onTimeout() {
                        status("कुछ सुनाई नहीं दिया। दोबारा बोलने के लिए माइक दबाएँ।")
                        worker.execute { cleanupRecognizer() }
                    }
                })
                status("मैं सुन रहा हूँ… बोलना बंद करें, थोड़ी चुप्पी पर बात अपने आप भेज दूँगा।")
            } catch (e: Exception) {
                listening = false
                cleanupRecognizer()
                status("हिंदी सुनने वाला मॉडल शुरू नहीं हुआ: ${e.message ?: "त्रुटि"}")
            }
        }
    }

    fun stopListening() {
        worker.execute {
            try { speechService?.stop() } catch (_: Exception) {}
            cleanupRecognizer()
            status("सुनना बंद कर दिया।")
        }
    }

    fun speak(text: String) {
        val clean = text.trim().take(1200)
        if (clean.isBlank()) return
        worker.execute {
            try {
                stopRecognizerImmediately()
                val files = locateTtsFiles() ?: error("पहले हिंदी आवाज़ मॉडल डाउनलोड करें")
                val engine = tts ?: createTts(files).also { tts = it }
                val lang = engine.lang().ifBlank { "hi" }
                if (!phonemizerReady) {
                    piperPhonemizeInitialize(app)
                    phonemizerReady = true
                }
                val phonemes = piperPhonemizeText(clean, lang)
                    ?: error("हिंदी टेक्स्ट को आवाज़ में नहीं बदल पाया")
                val codes = try {
                    Array(phonemes.numSentences) { index -> phonemes.getPhonemes(index) }
                } finally {
                    phonemes.close()
                }
                val generation = GenerationConfig(sid = 0, speed = 1.0f, phonemeCodepoints = codes)
                val sampleRate = engine.sampleRate()
                val minBuffer = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT
                ).coerceAtLeast(sampleRate / 2)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuffer * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                try {
                    track.play()
                    engine.generateWithConfigAndCallback("", generation) { samples ->
                        if (samples.isNotEmpty()) {
                            track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                        }
                        1
                    }
                    track.stop()
                } finally {
                    track.release()
                }
            } catch (e: Exception) {
                status("Offline हिंदी आवाज़ नहीं चल पाई: ${e.message ?: "त्रुटि"}")
            }
        }
    }

    private fun createTts(files: Pair<File, File>): OfflineTts {
        val vits = OfflineTtsVitsModelConfig(
            model = files.first.absolutePath,
            tokens = files.second.absolutePath
        )
        val modelConfig = OfflineTtsModelConfig(vits = vits, numThreads = 1, debug = false)
        return OfflineTts(config = OfflineTtsConfig(model = modelConfig))
    }

    private fun stopRecognizerImmediately() {
        try { speechService?.stop() } catch (_: Exception) {}
        cleanupRecognizer()
    }

    private fun cleanupRecognizer() {
        listening = false
        try { speechService?.shutdown() } catch (_: Exception) {}
        speechService = null
        try { recognizer?.close() } catch (_: Exception) {}
        recognizer = null
        try { voskModel?.close() } catch (_: Exception) {}
        voskModel = null
    }

    private fun releaseTts() {
        try { tts?.release() } catch (_: Exception) {}
        tts = null
    }

    fun release() {
        worker.execute {
            stopRecognizerImmediately()
            releaseTts()
        }
        worker.shutdown()
    }

    private fun locateTtsFiles(): Pair<File, File>? {
        if (!ttsRoot.exists()) return null
        val model = ttsRoot.walkTopDown().firstOrNull { it.isFile && it.extension.equals("onnx", true) } ?: return null
        val tokens = File(model.parentFile, "tokens.txt")
        return if (tokens.isFile && model.length() > 1_000_000) Pair(model, tokens) else null
    }

    private fun locateVoskModel(): File? {
        if (!sttRoot.exists()) return null
        return sttRoot.walkTopDown().firstOrNull {
            it.isDirectory && File(it, "am").isDirectory && File(it, "conf").isDirectory
        }
    }

    private fun downloadFile(url: String, destination: File, label: String) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 90000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "OfflineJarvis-Android")
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) error("$label डाउनलोड HTTP ${connection.responseCode}")
            val total = connection.contentLengthLong
            val temp = File(destination.parentFile, destination.name + ".part")
            temp.delete()
            connection.inputStream.use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPercent = -1
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                        done += count
                        if (total > 0) {
                            val percent = ((done * 100) / total).toInt()
                            if (percent != lastPercent && percent % 5 == 0) {
                                lastPercent = percent
                                status("$label डाउनलोड: $percent%")
                            }
                        }
                    }
                    output.fd.sync()
                }
            }
            if (!temp.renameTo(destination)) {
                temp.copyTo(destination, overwrite = true)
                temp.delete()
            }
            if (destination.length() < 100_000) error("$label फाइल अधूरी है")
        } finally {
            connection.disconnect()
        }
    }

    private fun extractZip(archive: File, destination: File) {
        val root = destination.canonicalFile
        ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
            var entry = zip.nextEntry
            val buffer = ByteArray(64 * 1024)
            while (entry != null) {
                val out = File(root, entry.name).canonicalFile
                if (!out.path.startsWith(root.path + File.separator) && out != root) error("ZIP में असुरक्षित path मिला")
                if (entry.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { output ->
                        while (true) {
                            val n = zip.read(buffer)
                            if (n == -1) break
                            if (n > 0) output.write(buffer, 0, n)
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    private fun extractTarBz2(archive: File, destination: File) {
        val root = destination.canonicalFile
        TarArchiveInputStream(
            BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive)))
        ).use { tar ->
            var entry = tar.nextTarEntry
            val buffer = ByteArray(64 * 1024)
            while (entry != null) {
                val name = entry.name.replace('\\', '/')
                if (!name.startsWith("/") && !name.split('/').contains("..") &&
                    !name.contains("/espeak-ng-data/") && !name.endsWith("/espeak-ng-data")
                ) {
                    val out = File(root, name).canonicalFile
                    if (!out.path.startsWith(root.path + File.separator) && out != root) error("TAR में असुरक्षित path मिला")
                    if (entry.isDirectory) out.mkdirs() else if (entry.isFile) {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { output ->
                            while (true) {
                                val n = tar.read(buffer)
                                if (n == -1) break
                                if (n > 0) output.write(buffer, 0, n)
                            }
                        }
                    }
                }
                entry = tar.nextTarEntry
            }
        }
    }

    private fun parseText(json: String?): String {
        if (json.isNullOrBlank()) return ""
        return try { JSONObject(json).optString("text", "").trim() } catch (_: Exception) { "" }
    }

    private fun parsePartial(json: String?): String {
        if (json.isNullOrBlank()) return ""
        return try { JSONObject(json).optString("partial", "").trim() } catch (_: Exception) { "" }
    }

    private fun status(message: String) {
        main.post { onStatus(message) }
    }
}
