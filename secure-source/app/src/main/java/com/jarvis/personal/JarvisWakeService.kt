package com.jarvis.personal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlin.concurrent.thread

class JarvisWakeService : Service() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var recording = false
    // Keep wake-word capture and command recognition from opening the mic together.
    @Volatile private var commandInProgress = false
    private var recorder: AudioRecord? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var spotter: KeywordSpotter? = null
    private var commandRecognizer: SpeechRecognizer? = null
    private var feedbackTts: TextToSpeech? = null
    @Volatile private var feedbackTtsReady = false
    @Volatile private var pendingFeedback: String? = null
    private val feedbackReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent?.getStringExtra(EXTRA_FEEDBACK).orEmpty()
            if (message.isNotBlank()) {
                updateNotification(message)
                commandInProgress = true
                if (feedbackTtsReady) speakFeedback(message) else pendingFeedback = message
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createChannel()
        val filter = IntentFilter(ACTION_FEEDBACK)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(feedbackReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(feedbackReceiver, filter)
        feedbackTts = TextToSpeech(this) { status ->
            main.post {
                if (status == TextToSpeech.SUCCESS) {
                    val engine = feedbackTts
                    if (engine != null) {
                        val languageResult = engine.setLanguage(Locale("hi", "IN"))
                        if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
                            languageResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                            engine.language = Locale.US
                        }
                        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {}
                            override fun onDone(utteranceId: String?) {
                                if (utteranceId == "jarvis_background_feedback") main.post { commandInProgress = false }
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                if (utteranceId == "jarvis_background_feedback") main.post { commandInProgress = false }
                            }
                            override fun onError(utteranceId: String?, errorCode: Int) {
                                if (utteranceId == "jarvis_background_feedback") main.post { commandInProgress = false }
                            }
                        })
                        feedbackTtsReady = true
                        pendingFeedback?.let {
                            pendingFeedback = null
                            speakFeedback(it)
                        }
                    }
                } else {
                    feedbackTtsReady = false
                    commandInProgress = false
                    pendingFeedback = null
                }
            }
        }
    }

    private fun speakFeedback(message: String) {
        val engine = feedbackTts ?: run { commandInProgress = false; return }
        val selectedLanguage = getSharedPreferences("jarvis_settings", MODE_PRIVATE)
            .getString("voice_language", "hi") ?: "hi"
        val selectedLocale = if (selectedLanguage == "en") Locale.US else Locale("hi", "IN")
        val languageResult = engine.setLanguage(selectedLocale)
        if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
            languageResult == TextToSpeech.LANG_NOT_SUPPORTED) engine.language = Locale.US
        val result = engine.speak(message.take(220), TextToSpeech.QUEUE_FLUSH, null, "jarvis_background_feedback")
        if (result == TextToSpeech.ERROR) commandInProgress = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            val notification = buildNotification("स्थानीय Wake Word पहचान चालू है")
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIFICATION_ID, notification)
            // Keep the CPU awake while the screen is off so the local keyword spotter
            // can continue reading microphone frames. This is released in onDestroy.
            if (cpuWakeLock?.isHeld != true) {
                val power = getSystemService(Context.POWER_SERVICE) as PowerManager
                cpuWakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:JarvisWakeWord").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            updateNotification("Wake Word सेवा शुरू नहीं हो सकी: " + (e.message ?: "Android अनुमति जाँचें"))
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) { running = true; thread(name = "JarvisWakeWord") { runSpotter() } }
        return START_STICKY
    }

    private fun runSpotter() {
        try {
            val dir = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
            val model = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = dir + "/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    decoder = dir + "/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    joiner = dir + "/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"),
                tokens = dir + "/tokens.txt", numThreads = 1, provider = "cpu", modelType = "zipformer2")
            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = model, keywordsFile = dir + "/keywords.txt",
                maxActivePaths = 4, keywordsScore = 2.0f, keywordsThreshold = 0.25f, numTrailingBlanks = 2)
            spotter = KeywordSpotter(assetManager = assets, config = config)
            while (running) {
                if (commandInProgress || commandRecognizer != null) { Thread.sleep(200); continue }
                val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (min <= 0) error("माइक्रोफोन उपलब्ध नहीं")
                val audio = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, 4096))
                recorder = audio
                val stream = spotter!!.createStream()
                try {
                    audio.startRecording()
                    recording = true
                    val buffer = ShortArray(1600)
                    while (running && recording) {
                        val count = audio.read(buffer, 0, buffer.size)
                        if (count > 0) {
                            val samples = FloatArray(count) { buffer[it] / 32768.0f }
                            stream.acceptWaveform(samples, sampleRate = SAMPLE_RATE)
                            while (spotter!!.isReady(stream)) {
                                spotter!!.decode(stream)
                                if (spotter!!.getResult(stream).keyword.isNotBlank()) {
                                    spotter!!.reset(stream)
                                    // Set this before AudioRecord is released to prevent a mic race.
                                    commandInProgress = true
                                    recording = false
                                    main.post { onWakeWordDetected() }
                                    break
                                }
                            }
                        }
                    }
                } finally {
                    try { stream.release() } catch (_: Exception) {}
                    try { if (audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio.stop() } catch (_: Exception) {}
                    try { audio.release() } catch (_: Exception) {}
                    if (recorder === audio) recorder = null
                    recording = false
                }
                if (running && commandRecognizer == null) Thread.sleep(250)
            }
        } catch (e: Exception) {
            main.post { updateNotification("Wake Word त्रुटि: " + (e.message ?: "मॉडल/माइक जाँचें")); stopSelf() }
        } finally { try { spotter?.release() } catch (_: Exception) {}; spotter = null }
    }

    private fun onWakeWordDetected() {
        if (!running || commandRecognizer != null) return
        updateNotification("Jarvis जाग गया — आवाज़ पहचान तैयार कर रहा हूँ…")
        // Copy and checksum the 20 MB bundled speech model off the main thread.
        // Doing this from MainActivity's button text previously caused visible freezes.
        main.postDelayed({
            thread(name = "JarvisPrepareCommandModel") {
                val modelFile = runCatching {
                    if (AksharEngine.available) ensureBundledAksharModel() else null
                }.getOrNull()
                main.post {
                    if (!running) { commandInProgress = false; return@post }
                    if (modelFile != null) startOfflineCommandCapture(modelFile)
                    else startSystemCommandCapture()
                }
            }
        }, 350L)
    }

    private fun ensureBundledAksharModel(): java.io.File? {
        val directory = java.io.File(filesDir, "voice-models/hinglish-stt")
        val model = java.io.File(directory, "akshar-lite-v4.cact")
        val expected = "9a7bdf9be822d66758a13ad0ec9ef90c6ec47a88a9be1aeb526ba9d3207eff6b"
        fun digest(file: java.io.File): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    md.update(buffer, 0, count)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        if (model.isFile && model.length() > 1_000_000L &&
            runCatching { digest(model) == expected }.getOrDefault(false)) return model
        if (!directory.exists() && !directory.mkdirs()) return null
        val temporary = java.io.File(directory, "akshar-lite-v4.cact.part")
        return try {
            temporary.delete()
            assets.open("akshar-lite-v4.cact").use { input ->
                java.io.FileOutputStream(temporary).use { output -> input.copyTo(output) }
            }
            if (temporary.length() <= 1_000_000L || digest(temporary) != expected) {
                temporary.delete()
                null
            } else {
                if (!temporary.renameTo(model)) {
                    temporary.copyTo(model, overwrite = true)
                    temporary.delete()
                }
                model.takeIf { it.isFile && it.length() > 1_000_000L }
            }
        } catch (_: Exception) {
            temporary.delete()
            null
        }
    }

    private fun startSystemCommandCapture() {
        if (!running || commandRecognizer != null) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("Wake Word सुन लिया, लेकिन फोन में Speech Recognition सेवा नहीं है।")
            commandInProgress = false
            return
        }
        try {
            val selectedLanguage = getSharedPreferences("jarvis_settings", Context.MODE_PRIVATE)
                .getString("voice_language", "hi") ?: "hi"
            val recognizer = if (Build.VERSION.SDK_INT >= 31 &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
                updateNotification("Jarvis जाग गया — अब आदेश बोलें (फोन का Offline Speech Engine)।")
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } else {
                updateNotification("Jarvis जाग गया — आदेश बोलें (फोन की Speech सेवा; इंटरनेट लग सकता है)।")
                SpeechRecognizer.createSpeechRecognizer(this)
            }
            commandRecognizer = recognizer
            commandInProgress = true
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() { updateNotification("आवाज़ सुन रहा हूँ…") }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { updateNotification("आदेश पहचान रहा हूँ…") }
                override fun onError(error: Int) {
                    releaseCommandRecognizer()
                    updateNotification("आदेश पहचान नहीं पाया ($error)। फिर 'Jarvis' बोलें।")
                }
                override fun onResults(results: Bundle?) {
                    val transcript = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    releaseCommandRecognizer()
                    if (transcript.isNotBlank()) {
                        sendBroadcast(Intent(ACTION_COMMAND).setPackage(packageName)
                            .putExtra(EXTRA_COMMAND, transcript))
                        showCommandNotification(transcript)
                    } else {
                        updateNotification("आदेश साफ़ नहीं मिला। फिर 'Jarvis' बोलकर कोशिश करें।")
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (partial.isNotBlank()) updateNotification("सुना: " + partial.take(90))
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val language = if (selectedLanguage == "en") "en-IN" else "hi-IN"
            val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            recognizer.startListening(request)
        } catch (e: Exception) {
            releaseCommandRecognizer()
            updateNotification("फोन की Speech सेवा शुरू नहीं हुई: " + (e.message ?: "अज्ञात त्रुटि"))
        }
    }

    private fun startOfflineCommandCapture(modelFile: java.io.File) {
        thread(name = "JarvisOfflineCommand") {
            var audio: AudioRecord? = null
            var transcript = ""
            var failure: String? = null
            try {
                if (!running) return@thread
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    error("माइक्रोफोन अनुमति बंद है")
                }
                val minBuffer = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuffer <= 0) error("माइक्रोफोन उपलब्ध नहीं")
                val input = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer * 2, 6400)
                )
                audio = input
                if (input.state != AudioRecord.STATE_INITIALIZED) error("माइक्रोफोन शुरू नहीं हुआ")
                input.startRecording()
                main.post { updateNotification("Offline मोड: Jarvis आपका आदेश सुन रहा है…") }

                val frame = ShortArray(1600)
                val preRoll = FloatArray(3200)
                var preCount = 0
                var preWrite = 0
                val captured = FloatArray(SAMPLE_RATE * 15)
                var capturedCount = 0
                var speechStarted = false
                var lastVoiceAt = 0L
                // Learn the room's quiet background level before deciding that speech began.
                // A fixed 0.009 RMS gate can miss a soft voice on a phone held farther away.
                var noiseFloor = 0.0015f
                val startedAt = System.currentTimeMillis()

                while (running && System.currentTimeMillis() - startedAt < 12000L) {
                    val count = input.read(frame, 0, frame.size)
                    if (count <= 0) {
                        if (count == AudioRecord.ERROR_INVALID_OPERATION || count == AudioRecord.ERROR_BAD_VALUE) {
                            error("माइक्रोफोन से आवाज़ नहीं मिल रही")
                        }
                        continue
                    }
                    var energy = 0.0
                    val chunk = FloatArray(count)
                    for (i in 0 until count) {
                        val sample = frame[i] / 32768.0f
                        chunk[i] = sample
                        energy += sample * sample
                    }
                    val rms = kotlin.math.sqrt(energy / count).toFloat()
                    val now = System.currentTimeMillis()
                    if (!speechStarted) {
                        for (sample in chunk) {
                            preRoll[preWrite] = sample
                            preWrite = (preWrite + 1) % preRoll.size
                            if (preCount < preRoll.size) preCount++
                        }
                        if (rms < 0.012f) {
                            noiseFloor = (noiseFloor * 0.92f + rms * 0.08f).coerceIn(0.0005f, 0.02f)
                        }
                        val speechGate = maxOf(0.0035f, noiseFloor * 2.2f)
                        if (rms >= speechGate) {
                            speechStarted = true
                            val oldest = (preWrite - preCount + preRoll.size) % preRoll.size
                            for (i in 0 until preCount) {
                                if (capturedCount < captured.size) captured[capturedCount++] = preRoll[(oldest + i) % preRoll.size]
                            }
                            lastVoiceAt = now
                            main.post { updateNotification("आवाज़ मिली — Offline पहचान रहा हूँ…") }
                        }
                    } else {
                        for (sample in chunk) {
                            if (capturedCount < captured.size) captured[capturedCount++] = sample
                        }
                        val continuationGate = maxOf(0.0030f, noiseFloor * 1.8f)
                        if (rms >= continuationGate) lastVoiceAt = now
                        if (now - lastVoiceAt >= 1800L || capturedCount >= captured.size) break
                    }
                }
                if (speechStarted && capturedCount >= SAMPLE_RATE / 3) {
                    val language = getSharedPreferences("jarvis_settings", MODE_PRIVATE)
                        .getString("voice_language", "hi") ?: "hi"
                    transcript = AksharEngine.transcribe(modelFile, captured.copyOf(capturedCount), language)
                } else {
                    error("आदेश सुनाई नहीं दिया। फिर Jarvis बोलें।")
                }
            } catch (e: Exception) {
                failure = e.message ?: "Offline आवाज़ पहचान में समस्या"
            } finally {
                try { if (audio?.recordingState == AudioRecord.RECORDSTATE_RECORDING) audio?.stop() } catch (_: Exception) {}
                try { audio?.release() } catch (_: Exception) {}
                commandInProgress = false
            }

            if (transcript.isNotBlank()) {
                sendBroadcast(Intent(ACTION_COMMAND).setPackage(packageName).putExtra(EXTRA_COMMAND, transcript))
                main.post { showCommandNotification(transcript) }
            } else {
                main.post { updateNotification(failure ?: "आदेश नहीं मिला। फिर 'Jarvis' कहें।") }
            }
        }
    }

    private fun releaseCommandRecognizer() {
        try { commandRecognizer?.cancel() } catch (_: Exception) {}
        try { commandRecognizer?.destroy() } catch (_: Exception) {}
        commandRecognizer = null
        commandInProgress = false
    }

    private fun showCommandNotification(command: String) {
        // Notification tap only opens the assistant; the broadcast already delivered
        // the command to the foreground Activity or the background AccessibilityService.
        val launch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(this, 1002, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID,
            buildNotification("Wake Word से आदेश मिला — Jarvis उसे चला रहा है।", pending))
    }

    private fun buildNotification(message: String, contentIntent: PendingIntent? = PendingIntent.getActivity(
        this, 1001, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)): Notification {
        val stop = Intent(this, JarvisWakeService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(this, 1003, stop,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Offline Jarvis")
            .setContentText(message).setContentIntent(contentIntent).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "बंद करें", stopPending).build()).build()
    }

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Jarvis Wake Word", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Wake Word चालू रहने पर माइक्रोफोन उपयोग की सूचना"
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(feedbackReceiver) } catch (_: Exception) {}
        running = false; recording = false; commandInProgress = false
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { cpuWakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        cpuWakeLock = null
        main.post { releaseCommandRecognizer() }
        try { spotter?.release() } catch (_: Exception) {}
        spotter = null; isRunning = false
        try { feedbackTts?.stop() } catch (_: Exception) {}
        try { feedbackTts?.shutdown() } catch (_: Exception) {}
        feedbackTts = null
        feedbackTtsReady = false
        pendingFeedback = null
        try { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) } catch (_: Exception) {}
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_COMMAND = "com.jarvis.personal.WAKE_COMMAND"
        const val EXTRA_COMMAND = "wake_command"
        const val ACTION_FEEDBACK = "com.jarvis.personal.WAKE_FEEDBACK"
        const val EXTRA_FEEDBACK = "wake_feedback"
        private const val ACTION_STOP = "com.jarvis.personal.STOP_WAKE"
        private const val CHANNEL_ID = "jarvis_wake_word"
        private const val NOTIFICATION_ID = 7301
        private const val SAMPLE_RATE = 16000
        @Volatile var isRunning: Boolean = false
            private set
    }
}