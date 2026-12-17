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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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
    private var spotter: KeywordSpotter? = null
    private var commandRecognizer: SpeechRecognizer? = null
    private val feedbackReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent?.getStringExtra(EXTRA_FEEDBACK).orEmpty()
            if (message.isNotBlank()) updateNotification(message)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createChannel()
        val filter = IntentFilter(ACTION_FEEDBACK)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(feedbackReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(feedbackReceiver, filter)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            val notification = buildNotification("स्थानीय Wake Word पहचान चालू है")
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIFICATION_ID, notification)
        } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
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
                val audio = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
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
        updateNotification("Jarvis सक्रिय हुआ — अब अपना आदेश बोलें")
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            commandInProgress = false
            updateNotification("Jarvis जाग गया, लेकिन फोन की Speech सेवा उपलब्ध नहीं है।")
            return
        }
        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            commandRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: android.os.Bundle?) { updateNotification("Jarvis सुन रहा है — आदेश बोलें") }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { updateNotification("आदेश पहचान रहा हूँ…") }
                override fun onError(error: Int) { releaseCommandRecognizer(); updateNotification("आदेश साफ़ नहीं मिला। फिर 'Jarvis' कहें।") }
                override fun onResults(results: android.os.Bundle?) {
                    val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    releaseCommandRecognizer()
                    if (words.isNotBlank()) {
                        sendBroadcast(Intent(ACTION_COMMAND).setPackage(packageName).putExtra(EXTRA_COMMAND, words))
                        showCommandNotification()
                    } else updateNotification("आदेश नहीं मिला। फिर 'Jarvis' कहें।")
                }
                override fun onPartialResults(partialResults: android.os.Bundle?) {}
                override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
            })
            val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            }
            recognizer.startListening(request)
        } catch (e: Exception) {
            releaseCommandRecognizer()
            commandInProgress = false
            updateNotification("Speech सेवा शुरू नहीं हुई: " + (e.message ?: "फिर कोशिश करें"))
        }
    }

    private fun releaseCommandRecognizer() {
        try { commandRecognizer?.cancel() } catch (_: Exception) {}
        try { commandRecognizer?.destroy() } catch (_: Exception) {}
        commandRecognizer = null
        commandInProgress = false
    }

    private fun showCommandNotification() {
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
        main.post { releaseCommandRecognizer() }
        try { spotter?.release() } catch (_: Exception) {}
        spotter = null; isRunning = false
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