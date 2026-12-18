package com.jarvis.personal

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.speech.RecognitionListener as AndroidRecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.media.AudioRecord
import android.media.MediaRecorder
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
import java.security.MessageDigest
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
    private val aksharRoot = File(modelsRoot, "hinglish-stt")
    private val aksharModelFile = File(aksharRoot, "akshar-lite-v4.cact")

    @Volatile private var voskModel: Model? = null
    @Volatile private var recognizer: Recognizer? = null
    @Volatile private var speechService: SpeechService? = null
    @Volatile private var systemRecognizer: SpeechRecognizer? = null
    @Volatile private var tts: OfflineTts? = null
    @Volatile private var listening = false
    @Volatile private var audioRecorder: AudioRecord? = null
    @Volatile private var stopAksharRequested = false
    @Volatile private var aksharRecordingThread: Thread? = null
    @Volatile private var phonemizerReady = false
    @Volatile var recognitionLanguage: String = "hi"

    fun hasOfflineTts(): Boolean = locateTtsFiles() != null
    fun hasOfflineCommandModel(): Boolean = AksharEngine.available && locateAksharModel() != null

    fun modelsReady(): Boolean = SpeechRecognizer.isRecognitionAvailable(app) ||
        (AksharEngine.available && locateAksharModel() != null) || locateVoskModel() != null
    fun isListening(): Boolean = listening

    fun downloadModels() {
        if (!busy.compareAndSet(false, true)) {
            status("मॉडल डाउनलोड पहले से चल रहा है…")
            return
        }
        worker.execute {
            var sttReady = false
            var ttsReady = locateTtsFiles() != null
            var sttError: String? = null
            var ttsError: String? = null
            try {
                if (!modelsRoot.exists() && !modelsRoot.mkdirs()) error("फोन में मॉडल रखने की जगह नहीं बन पाई")
                // Speech recognition is the first priority. A TTS download failure must
                // never prevent the speech model from being installed.
                if (AksharEngine.available) {
                    try {
                        status("पहले Hinglish पहचान मॉडल डाउनलोड हो रहा है (लगभग 20 MB)…")
                        aksharRoot.mkdirs()
                        if (locateAksharModel() == null ||
                            runCatching { sha256(aksharModelFile) != AKSHAR_LITE_SHA256 }.getOrDefault(true)) {
                            aksharModelFile.delete()
                            downloadFile(AKSHAR_LITE_URL, aksharModelFile, "Akshar Hinglish मॉडल")
                        }
                        if (sha256(aksharModelFile) != AKSHAR_LITE_SHA256) {
                            aksharModelFile.delete()
                            error("Akshar मॉडल की checksum जाँच असफल हुई")
                        }
                        sttReady = true
                        status("Hinglish पहचान मॉडल तैयार। अब हिंदी बोलने वाला मॉडल डाउनलोड कर रहा हूँ…")
                    } catch (e: Exception) {
                        sttError = e.message ?: "Akshar मॉडल डाउनलोड नहीं हुआ"
                        status("Akshar मॉडल नहीं मिला; Hindi fallback आज़मा रहा हूँ…")
                    }
                }

                // Hindi Vosk is a fallback for devices where the native Akshar runtime
                // or its model is unavailable. It is not required when Akshar is ready.
                if (!sttReady && locateVoskModel() == null) {
                    try {
                        status("हिंदी पहचान backup मॉडल डाउनलोड हो रहा है…")
                        val archive = File(modelsRoot, "vosk-hindi-small.zip")
                        downloadFile(VOSK_HINDI_URL, archive, "हिंदी पहचान मॉडल")
                        if (sttRoot.exists()) sttRoot.deleteRecursively()
                        sttRoot.mkdirs()
                        extractZip(archive, sttRoot)
                        archive.delete()
                        sttReady = locateVoskModel() != null
                        if (!sttReady) error("हिंदी मॉडल की फाइलें ZIP में नहीं मिलीं")
                    } catch (e: Exception) {
                        sttError = listOfNotNull(sttError, e.message).joinToString("; ")
                    }
                } else if (locateVoskModel() != null) {
                    sttReady = true
                }

                // TTS is optional. Install it after STT so a large/slow voice archive
                // cannot block the essential microphone recognition model.
                if (!ttsReady) {
                    try {
                        status("अब हिंदी में जवाब बोलने वाला मॉडल डाउनलोड हो रहा है…")
                        val archive = File(modelsRoot, "hindi-tts-int8.tar.bz2")
                        downloadFile(HINDI_TTS_URL, archive, "हिंदी बोलने वाला मॉडल")
                        if (ttsRoot.exists()) ttsRoot.deleteRecursively()
                        ttsRoot.mkdirs()
                        extractTarBz2(archive, ttsRoot)
                        archive.delete()
                        ttsReady = locateTtsFiles() != null
                        if (!ttsReady) error("हिंदी TTS मॉडल की ONNX/token फाइलें नहीं मिलीं")
                    } catch (e: Exception) {
                        ttsError = e.message ?: "हिंदी बोलने वाला मॉडल डाउनलोड नहीं हुआ"
                    }
                }

                when {
                    sttReady && ttsReady -> status("दोनों Offline मॉडल तैयार हैं। अब Jarvis बिना इंटरनेट सुन और बोल सकता है।")
                    sttReady -> status("आवाज़ पहचान तैयार है। हिंदी Offline आवाज़ अभी तैयार नहीं: ${ttsError ?: "बाद में TTS डाउनलोड करें"}")
                    else -> status("आवाज़ पहचान मॉडल तैयार नहीं हुआ: ${sttError ?: "इंटरनेट/स्टोरेज जाँचें"}")
                }
            } catch (e: Exception) {
                status("मॉडल सेटअप में समस्या: ${e.message ?: "नेटवर्क/स्टोरेज जाँचें"}")
            } finally {
                busy.set(false)
            }
        }
    }

    fun startListening() {
        if (listening) return
        listening = true
        main.post {
            try {
                // Prefer the downloaded on-device Hindi/Hinglish model when available.
                // This keeps mixed-language recognition working without internet.
                if ((AksharEngine.available && locateAksharModel() != null) || locateVoskModel() != null) {
                    startOfflineListening()
                    return@post
                }
                // Otherwise use Android's installed speech service (commonly Google Speech Services).
                // It can use its optimized online/on-device recognizer instead of running
                // the heavy local model on a low-memory phone.
                if (SpeechRecognizer.isRecognitionAvailable(app)) {
                    val onDeviceAvailable = Build.VERSION.SDK_INT >= 31 &&
                        SpeechRecognizer.isOnDeviceRecognitionAvailable(app)
                    val service = if (onDeviceAvailable) {
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
                    } else {
                        SpeechRecognizer.createSpeechRecognizer(app)
                    }
                    systemRecognizer = service
                    service.setRecognitionListener(object : AndroidRecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            status("मैं सुन रहा हूँ… बोलना बंद करें।")
                        }
                        override fun onBeginningOfSpeech() {
                            status("आवाज़ सुन रहा हूँ…")
                        }
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {
                            status("आवाज़ मिल गई… पहचान रहा हूँ।")
                        }
                        override fun onError(error: Int) {
                            listening = false
                            destroySystemRecognizer()
                            when (error) {
                                SpeechRecognizer.ERROR_NETWORK,
                                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                                SpeechRecognizer.ERROR_SERVER,
                                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                                    status("फोन की Voice सेवा उपलब्ध नहीं; Offline backup शुरू कर रहा हूँ…")
                                    startOfflineListening()
                                }
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                                SpeechRecognizer.ERROR_NO_MATCH -> {
                                    if ((AksharEngine.available && locateAksharModel() != null) || locateVoskModel() != null) {
                                        status("फोन ने आवाज़ साफ़ नहीं पहचानी; Offline मॉडल से फिर कोशिश कर रहा हूँ…")
                                        startOfflineListening()
                                    } else {
                                        status("आवाज़ साफ़ नहीं मिली। फोन के पास से थोड़ा साफ़ बोलें और दोबारा कोशिश करें।")
                                    }
                                }
                                else -> status("Voice सेवा में समस्या ($error)। दोबारा कोशिश करें।")
                            }
                        }
                        override fun onResults(results: Bundle?) {
                            val words = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()?.trim().orEmpty()
                            listening = false
                            destroySystemRecognizer()
                            if (words.isNotBlank()) main.post { onRecognized(words) }
                            else if ((AksharEngine.available && locateAksharModel() != null) || locateVoskModel() != null) {
                                status("खाली परिणाम मिला; Offline मॉडल से दोबारा पहचान रहा हूँ…")
                                startOfflineListening()
                            } else status("आवाज़ साफ़ नहीं मिली। फोन के पास से साफ़ बोलकर दोबारा कोशिश करें।")
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            val words = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull().orEmpty()
                            if (words.isNotBlank()) status("सुना: " + words.take(90))
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                    val selectedLocale = if (recognitionLanguage == "en") "en-IN" else "hi-IN"
                    val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, selectedLocale)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, selectedLocale)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDeviceAvailable)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                    }
                    service.startListening(request)
                    status(if (onDeviceAvailable) "फोन की On-device Voice Recognition शुरू हो रही है…" else "फोन की Voice Recognition शुरू हो रही है…")
                } else {
                    listening = false
                    startOfflineListening()
                }
            } catch (e: Exception) {
                listening = false
                destroySystemRecognizer()
                status("फोन की Voice सेवा नहीं चली; Offline backup शुरू कर रहा हूँ…")
                startOfflineListening()
            }
        }
    }

    private fun startOfflineListening() {
        worker.execute {
            try {
                releaseTts()
                if (AksharEngine.available) {
                    val modelFile = locateAksharModel() ?: error("पहले Akshar Hinglish मॉडल डाउनलोड करें")
                    status("Offline Akshar engine तैयार हो रहा है…")
                    AksharEngine.warm(modelFile)
                    startAksharRecorder(modelFile)
                } else {
                    val dir = locateVoskModel() ?: error("पहले हिंदी मॉडल डाउनलोड करें")
                    status("Offline हिंदी आवाज़ पहचान शुरू हो रही है…")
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
                            if (parsePartial(hypothesis).isNotBlank()) scheduleAfterSilence(2000L)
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
                            status("Offline आवाज़ पहचान में समस्या: ${exception?.message ?: "माइक जाँचें"}")
                            worker.execute { cleanupRecognizer() }
                        }
                        override fun onTimeout() {
                            status("कुछ सुनाई नहीं दिया। दोबारा माइक दबाएँ।")
                            worker.execute { cleanupRecognizer() }
                        }
                    })
                    status("Offline मोड: बोलना बंद करें, 2 सेकंड बाद कमांड भेजूँगा।")
                }
            } catch (e: Exception) {
                listening = false
                try { audioRecorder?.release() } catch (_: Exception) {}
                audioRecorder = null
                stopAksharRequested = false
                cleanupRecognizer()
                status("आवाज़ पहचान शुरू नहीं हुई: ${e.message ?: "त्रुटि"}")
            }
        }
    }

    private fun destroySystemRecognizer() {
        val current = systemRecognizer
        systemRecognizer = null
        try { current?.destroy() } catch (_: Exception) {}
    }

    fun stopListening() {
        if (systemRecognizer != null) {
            main.post {
                try { systemRecognizer?.stopListening() } catch (_: Exception) {
                    listening = false
                    destroySystemRecognizer()
                    status("सुनना बंद कर दिया।")
                }
            }
            return
        }
        if (audioRecorder != null) {
            stopAksharRequested = true
            try { audioRecorder?.stop() } catch (_: Exception) {}
            return
        }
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

    private fun startAksharRecorder(modelFile: File) {
        val sampleRate = 16000
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) error("फोन का Microphone format उपलब्ध नहीं है")
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer * 2, 6400)
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            error("Microphone शुरू नहीं हो पाया")
        }
        stopAksharRequested = false
        audioRecorder = recorder
        recorder.startRecording()
        listening = true
        status("मैं सुन रहा हूँ… बोलना बंद करें, 2 सेकंड की चुप्पी पर कमांड भेज दूँगा।")
        aksharRecordingThread = Thread({
            recordAkshar(modelFile, recorder)
        }, "Jarvis-Akshar-Mic").also { it.start() }
    }

    private fun recordAkshar(modelFile: File, recorder: AudioRecord) {
        val frame = ShortArray(1600) // 100 ms at 16 kHz
        val preRoll = FloatArray(6400)
        var preRollCount = 0
        var preRollWrite = 0
        val captured = FloatArray(16000 * 30)
        var capturedCount = 0
        var speechStarted = false
        var lastVoiceAt = 0L
        var noiseFloor = 0.0015f
        val sessionStartedAt = System.currentTimeMillis()
        var transcript = ""
        var failure: String? = null
        try {
            while (listening && !stopAksharRequested) {
                val count = recorder.read(frame, 0, frame.size)
                if (count <= 0) {
                    if (stopAksharRequested) break
                    if (count == AudioRecord.ERROR_INVALID_OPERATION || count == AudioRecord.ERROR_BAD_VALUE) {
                        error("Microphone से audio पढ़ना बंद हो गया")
                    }
                    continue
                }
                val chunk = FloatArray(count)
                var energy = 0.0
                for (i in 0 until count) {
                    val value = frame[i] / 32768.0f
                    chunk[i] = value
                    energy += value * value
                }
                val rms = kotlin.math.sqrt(energy / count).toFloat()
                val now = System.currentTimeMillis()
                if (!speechStarted) {
                    for (value in chunk) {
                        preRoll[preRollWrite] = value
                        preRollWrite = (preRollWrite + 1) % preRoll.size
                        if (preRollCount < preRoll.size) preRollCount++
                    }
                    if (rms < 0.012f) {
                        noiseFloor = (noiseFloor * 0.92f + rms * 0.08f).coerceIn(0.0005f, 0.02f)
                    }
                    val speechGate = maxOf(0.0035f, noiseFloor * 2.2f)
                    if (rms >= speechGate) {
                        speechStarted = true
                        val oldest = (preRollWrite - preRollCount + preRoll.size) % preRoll.size
                        for (i in 0 until preRollCount) {
                            if (capturedCount < captured.size) {
                                captured[capturedCount++] = preRoll[(oldest + i) % preRoll.size]
                            }
                        }
                        preRollCount = 0
                        lastVoiceAt = now
                        status("आवाज़ मिली… सुन रहा हूँ।")
                    }
                    if (!speechStarted && now - sessionStartedAt >= 12000L) break
                } else {
                    for (value in chunk) {
                        if (capturedCount < captured.size) captured[capturedCount++] = value
                    }
                    val continuationGate = maxOf(0.0030f, noiseFloor * 1.8f)
                    if (rms >= continuationGate) lastVoiceAt = now
                    if (now - lastVoiceAt >= 2200L) break
                    if (capturedCount >= captured.size) break
                }
            }
            if (capturedCount > 0) {
                status("Akshar आपकी बात समझ रहा है…")
                transcript = AksharEngine.transcribe(modelFile, captured.copyOf(capturedCount), recognitionLanguage)
            }
        } catch (e: Exception) {
            failure = e.message ?: "आवाज़ पहचान में समस्या"
        } finally {
            try { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() } catch (_: Exception) {}
            recorder.release()
            if (audioRecorder === recorder) audioRecorder = null
            aksharRecordingThread = null
            listening = false
            stopAksharRequested = false
        }
        if (failure != null) {
            status("Akshar आवाज़ पहचान नहीं पाया: $failure")
        } else if (transcript.isNotBlank()) {
            main.post { onRecognized(transcript) }
        } else {
            status("कुछ साफ़ सुनाई नहीं दिया। दोबारा माइक दबाकर बोलें।")
        }
    }

    /**
     * Prefer the model bundled inside the APK. The first launch copies it to private
     * app storage because the native Akshar engine consumes a filesystem path.
     */
    private fun locateAksharModel(): File? {
        if (aksharModelFile.isFile && aksharModelFile.length() > 1_000_000L &&
            runCatching { sha256(aksharModelFile) == AKSHAR_LITE_SHA256 }.getOrDefault(false)) {
            return aksharModelFile
        }
        return try {
            aksharRoot.mkdirs()
            val temporary = File(aksharRoot, "akshar-lite-v4.cact.part")
            temporary.delete()
            app.assets.open("akshar-lite-v4.cact").use { input ->
                FileOutputStream(temporary).use { output -> input.copyTo(output) }
            }
            if (temporary.length() <= 1_000_000L || sha256(temporary) != AKSHAR_LITE_SHA256) {
                temporary.delete()
                return null
            }
            if (!temporary.renameTo(aksharModelFile)) {
                temporary.copyTo(aksharModelFile, overwrite = true)
                temporary.delete()
            }
            aksharModelFile.takeIf { it.isFile && it.length() > 1_000_000L }
        } catch (_: Exception) {
            null
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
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
        main.post { destroySystemRecognizer() }
        stopAksharRequested = true
        try { audioRecorder?.stop() } catch (_: Exception) {}
        worker.execute {
            stopRecognizerImmediately()
            releaseTts()
        }
        worker.shutdown()
    }

    companion object {
        private const val AKSHAR_LITE_URL = "https://huggingface.co/byteknotlabs/AksharSTT-Lite-V4/resolve/7f879b2/akshar-lite-v4.cact"
        private const val AKSHAR_LITE_SHA256 = "9a7bdf9be822d66758a13ad0ec9ef90c6ec47a88a9be1aeb526ba9d3207eff6b"
        private const val VOSK_HINDI_URL = "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip"
        private const val HINDI_TTS_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-hi_IN-pratham-medium-int8.tar.bz2"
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
            connectTimeout = 30000
            readTimeout = 180000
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
                    var lastReportedMb = 0L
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
                        } else {
                            val downloadedMb = done / (1024L * 1024L)
                            if (downloadedMb > lastReportedMb) {
                                lastReportedMb = downloadedMb
                                status("$label डाउनलोड: $downloadedMb MB")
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
