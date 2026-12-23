package com.ozel.geminiasistan

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

enum class AssistantState {
    IDLE,
    LISTENING_WAKE,
    LISTENING_CMD,
    THINKING,
    SPEAKING,
    ERROR
}

object ServiceBus {
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _state = MutableStateFlow(AssistantState.IDLE)
    val state: StateFlow<AssistantState> = _state.asStateFlow()

    private val _statusText = MutableStateFlow("Başlatmak için küreye dokun")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()

    private val _micLevel = MutableStateFlow(0)
    val micLevel: StateFlow<Int> = _micLevel.asStateFlow()

    private val _chats = MutableStateFlow<List<ChatEntry>>(emptyList())
    val chats: StateFlow<List<ChatEntry>> = _chats.asStateFlow()

    fun update(running: Boolean, state: AssistantState, status: String) {
        _isRunning.value = running
        _state.value = state
        _statusText.value = status
    }

    fun setPartial(text: String) {
        _partialText.value = text
    }

    fun setMicLevel(level: Int) {
        _micLevel.value = level.coerceIn(0, 100)
    }

    fun setChats(list: List<ChatEntry>) {
        _chats.value = list
    }

    fun addChat(context: Context, userText: String, replyText: String) {
        val next = (_chats.value + ChatEntry(userText, replyText)).takeLast(80)
        _chats.value = next
        ChatStore.save(context, next)
    }

    fun clearChats(context: Context) {
        _chats.value = emptyList()
        ChatStore.clear(context)
    }
}

class WakeWordService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_START = "com.ozel.geminiasistan.ACTION_START"
        const val ACTION_STOP = "com.ozel.geminiasistan.ACTION_STOP"
        const val ACTION_RELOAD = "com.ozel.geminiasistan.ACTION_RELOAD"
        const val ACTION_TRIGGER_NOW = "com.ozel.geminiasistan.ACTION_TRIGGER_NOW"
        const val ACTION_STOP_SPEAKING = "com.ozel.geminiasistan.ACTION_STOP_SPEAKING"

        private const val CHANNEL_ID = "ozel_gemini_v2_channel"
        private const val NOTIF_ID = 2001
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_SHORTS = 4000
        private const val CMD_MAX_DURATION_MS = 16_000L
        private const val WAKE_LOCK_RENEW_MS = 25 * 60 * 1000L
        private const val RESET_HISTORY_1 = "yeni sohbet"
        private const val RESET_HISTORY_2 = "sohbeti sıfırla"
    }

    private enum class ListenMode { WAKE, COMMAND }

    private val running = AtomicBoolean(false)
    private val reloadRequested = AtomicBoolean(false)
    private val triggerNowRequested = AtomicBoolean(false)
    private val isSpeaking = AtomicBoolean(false)
    private val ttsReady = AtomicBoolean(false)
    private val suppressMicUntilMs = AtomicLong(0L)

    private var workerThread: Thread? = null
    private var tts: TextToSpeech? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastWakeLockMs = 0L

    @Volatile
    private var currentConfig: AssistantConfig = AssistantConfig(
        apiKey = "",
        modelName = AppPrefs.DEFAULT_MODEL,
        systemPrompt = AppPrefs.DEFAULT_SYSTEM_PROMPT,
        wakeWordsRaw = AppPrefs.DEFAULT_WAKE_WORDS,
        exitWordsRaw = AppPrefs.DEFAULT_EXIT_WORDS,
        useBeep = false,
        vibrateOnWake = true,
        speechRate = 1.0f,
        cmdStartTimeoutSec = 7,
        wakeMode = WakeMode.API_CHAT
    )

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        tts = TextToSpeech(this, this)
        if (ServiceBus.chats.value.isEmpty()) {
            ServiceBus.setChats(ChatStore.load(this))
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val engine = tts ?: return
            val res = engine.setLanguage(AppPrefs.TR_LOCALE)
            ttsReady.set(res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED)
            engine.setSpeechRate(currentConfig.speechRate)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeaking.set(true)
                }

                override fun onDone(utteranceId: String?) {
                    suppressMicUntilMs.set(SystemClock.elapsedRealtime() + 260L)
                    isSpeaking.set(false)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    suppressMicUntilMs.set(SystemClock.elapsedRealtime() + 200L)
                    isSpeaking.set(false)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    suppressMicUntilMs.set(SystemClock.elapsedRealtime() + 200L)
                    isSpeaking.set(false)
                }
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAssistant()
                return START_NOT_STICKY
            }
            ACTION_STOP_SPEAKING -> {
                isSpeaking.set(false)
                tts?.stop()
                return START_STICKY
            }
            ACTION_RELOAD -> {
                currentConfig = AppPrefs.load(this)
                tts?.setSpeechRate(currentConfig.speechRate)
                reloadRequested.set(true)
                return START_STICKY
            }
            ACTION_TRIGGER_NOW -> {
                if (running.get()) {
                    isSpeaking.set(false)
                    tts?.stop()
                    triggerNowRequested.set(true)
                    return START_STICKY
                }
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ServiceBus.update(false, AssistantState.ERROR, "Mikrofon izni verilmedi.")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!ModelDownloader.isModelReady(this)) {
            ServiceBus.update(false, AssistantState.ERROR, "Önce Türkçe ses modelini indir.")
            stopSelf()
            return START_NOT_STICKY
        }

        currentConfig = AppPrefs.load(this)
        tts?.setSpeechRate(currentConfig.speechRate)

        if (!startForegroundSafely("Çevrimdışı model yükleniyor...")) {
            ServiceBus.update(false, AssistantState.ERROR, "Arka plan servisi başlatılamadı.")
            stopSelf()
            return START_NOT_STICKY
        }

        if (running.compareAndSet(false, true)) {
            acquireWakeLock()
            workerThread = Thread(::runLoop, "VoskWakeWorker").apply { start() }
        } else {
            reloadRequested.set(true)
        }

        return START_STICKY
    }

    private fun startForegroundSafely(contentText: String): Boolean {
        return try {
            val notif = buildNotification(contentText)
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notif, serviceType)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val askIntent = Intent(this, WakeWordService::class.java).apply { action = ACTION_TRIGGER_NOW }
        val askPending = PendingIntent.getService(
            this,
            2,
            askIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, WakeWordService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sparkles)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.action_ask_now), askPending)
            .addAction(0, getString(R.string.action_stop), stopPending)
            .build()
    }

    private fun updateStatus(state: AssistantState, text: String) {
        ServiceBus.update(running.get(), state, text)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (wakeLock == null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OzelGemini::WakeLock")
                .apply { setReferenceCounted(false) }
        }
        wakeLock?.acquire(60 * 60 * 1000L)
        lastWakeLockMs = SystemClock.elapsedRealtime()
    }

    private fun maybeRenewWakeLock() {
        if (SystemClock.elapsedRealtime() - lastWakeLockMs >= WAKE_LOCK_RENEW_MS) {
            acquireWakeLock()
        }
    }

    private fun buildWakeGrammar(config: AssistantConfig): String {
        val items = (config.wakeWords + config.exitWords + listOf(RESET_HISTORY_1, RESET_HISTORY_2, "[unk]"))
            .map { AppPrefs.normalizeTr(it) }
            .filter { it.isNotBlank() }
            .distinct()
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        return arr.toString()
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            throw IllegalStateException("Mikrofon tampon boyutu alınamadı.")
        }
        val bufSize = maxOf(minBuf * 2, CHUNK_SHORTS * 4)

        val primary = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufSize
        )
        if (primary.state == AudioRecord.STATE_INITIALIZED) return primary
        primary.release()

        val fallback = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufSize
        )
        if (fallback.state == AudioRecord.STATE_INITIALIZED) return fallback
        fallback.release()
        throw IllegalStateException("Mikrofon başlatılamadı (başka bir uygulama kullanıyor olabilir).")
    }

    private fun computeLevel(buffer: ShortArray, count: Int): Int {
        if (count <= 0) return 0
        var sum = 0.0
        for (i in 0 until count) {
            val v = buffer[i].toDouble()
            sum += v * v
        }
        val rms = sqrt(sum / count)
        return ((rms / 3200.0) * 100.0).toInt().coerceIn(0, 100)
    }

    private fun runLoop() {
        var model: Model? = null
        var wakeRec: Recognizer? = null
        var cmdRec: Recognizer? = null
        var recorder: AudioRecord? = null

        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            updateStatus(AssistantState.LISTENING_WAKE, "Çevrimdışı model yükleniyor...")

            model = Model(ModelDownloader.getModelDir(this).absolutePath)
            var activeConfig = currentConfig
            wakeRec = Recognizer(model, SAMPLE_RATE.toFloat(), buildWakeGrammar(activeConfig))
            cmdRec = Recognizer(model, SAMPLE_RATE.toFloat())

            recorder = createAudioRecord()
            recorder.startRecording()

            val readBuf = ShortArray(CHUNK_SHORTS)
            var mode = ListenMode.WAKE
            var cmdStartMs = 0L
            var hasCmdSpeech = false

            updateStatus(AssistantState.LISTENING_WAKE, "Uyandırma sözcüğü bekleniyor...")

            while (running.get()) {
                maybeRenewWakeLock()

                if (reloadRequested.compareAndSet(true, false)) {
                    activeConfig = currentConfig
                    wakeRec?.close()
                    wakeRec = Recognizer(model, SAMPLE_RATE.toFloat(), buildWakeGrammar(activeConfig))
                    cmdRec?.reset()
                    mode = ListenMode.WAKE
                    ServiceBus.setPartial("")
                    updateStatus(AssistantState.LISTENING_WAKE, "Ayarlar güncellendi, dinliyor...")
                }

                if (triggerNowRequested.compareAndSet(true, false)) {
                    wakeRec?.reset()
                    cmdRec?.reset()
                    if (activeConfig.vibrateOnWake) vibrateShort()
                    if (activeConfig.useBeep) playBeep()
                    suppressMicUntilMs.set(SystemClock.elapsedRealtime() + 180L)
                    ServiceBus.setPartial("")
                    mode = ListenMode.COMMAND
                    cmdStartMs = SystemClock.elapsedRealtime()
                    hasCmdSpeech = false
                    updateStatus(AssistantState.LISTENING_CMD, "Dinliyorum...")
                }

                val activeRecorder = recorder ?: break
                val read = activeRecorder.read(readBuf, 0, readBuf.size)
                if (read <= 0) {
                    Thread.sleep(20)
                    continue
                }

                if (isSpeaking.get() || SystemClock.elapsedRealtime() < suppressMicUntilMs.get()) {
                    ServiceBus.setMicLevel(0)
                    continue
                }

                ServiceBus.setMicLevel(computeLevel(readBuf, read))

                if (mode == ListenMode.WAKE) {
                    val wr = wakeRec ?: continue
                    if (!wr.acceptWaveForm(readBuf, read)) continue

                    val heard = extractJsonText(wr.result, "text")
                    if (heard.isBlank() || heard == "[unk]") continue

                    when {
                        activeConfig.exitWords.any { heard.contains(it) } -> {
                            wr.reset()
                            speakAndWait("Görüşmek üzere.", 3_500L)
                            running.set(false)
                            break
                        }

                        heard.contains(RESET_HISTORY_1) || heard.contains(RESET_HISTORY_2) -> {
                            wr.reset()
                            GeminiClient.clearHistory()
                            if (activeConfig.vibrateOnWake) vibrateShort()
                            speakAndWait("Yeni sohbet başladı.", 3_500L)
                            updateStatus(AssistantState.LISTENING_WAKE, "Uyandırma sözcüğü bekleniyor...")
                        }

                        activeConfig.wakeWords.any { heard.contains(it) } -> {
                            wr.reset()
                            cmdRec?.reset()
                            ServiceBus.setPartial("")
                            if (activeConfig.vibrateOnWake) vibrateShort()

                            if (activeConfig.wakeMode == WakeMode.LAUNCH_GEMINI) {
                                if (activeConfig.useBeep) playBeep()
                                updateStatus(AssistantState.THINKING, "Resmî Gemini açılıyor...")
                                try {
                                    activeRecorder.stop()
                                } catch (_: Exception) {
                                }
                                activeRecorder.release()
                                recorder = null
                                launchExternalGemini()
                                sleepInterruptibly(15_000L)
                                if (!running.get()) break
                                recorder = createAudioRecord()
                                recorder.startRecording()
                                wakeRec?.reset()
                                updateStatus(AssistantState.LISTENING_WAKE, "Uyandırma sözcüğü bekleniyor...")
                                continue
                            }

                            updateStatus(AssistantState.LISTENING_CMD, "Uyandı! Sorunu söyle...")
                            if (activeConfig.useBeep) {
                                playBeep()
                                suppressMicUntilMs.set(SystemClock.elapsedRealtime() + 180L)
                            } else {
                                speakAndWait("Dinliyorum.", 3_500L)
                            }
                            mode = ListenMode.COMMAND
                            cmdStartMs = SystemClock.elapsedRealtime()
                            hasCmdSpeech = false
                        }
                    }
                } else {
                    val cr = cmdRec ?: continue
                    val elapsed = SystemClock.elapsedRealtime() - cmdStartMs
                    val startTimeoutMs = activeConfig.cmdStartTimeoutSec * 1000L
                    var commandText = ""

                    if (!hasCmdSpeech && elapsed > startTimeoutMs) {
                        cr.reset()
                        wakeRec?.reset()
                        ServiceBus.setPartial("")
                        mode = ListenMode.WAKE
                        updateStatus(AssistantState.LISTENING_WAKE, "Ses duyulmadı, bekleniyor...")
                        continue
                    }

                    if (elapsed > CMD_MAX_DURATION_MS) {
                        commandText = extractJsonText(cr.finalResult, "text")
                    } else if (cr.acceptWaveForm(readBuf, read)) {
                        commandText = extractJsonText(cr.result, "text")
                    } else {
                        val partial = extractJsonText(cr.partialResult, "partial")
                        if (partial.isNotBlank()) {
                            hasCmdSpeech = true
                            ServiceBus.setPartial("\"$partial\"")
                        }
                    }

                    if (commandText.isNotBlank()) {
                        cr.reset()
                        wakeRec?.reset()
                        ServiceBus.setPartial("")

                        when {
                            activeConfig.exitWords.any { commandText.contains(it) } -> {
                                speakAndWait("Görüşmek üzere.", 3_500L)
                                running.set(false)
                                break
                            }

                            commandText.contains(RESET_HISTORY_1) || commandText.contains(RESET_HISTORY_2) -> {
                                GeminiClient.clearHistory()
                                speakAndWait("Yeni sohbet başladı.", 3_500L)
                                mode = ListenMode.WAKE
                                updateStatus(AssistantState.LISTENING_WAKE, "Uyandırma sözcüğü bekleniyor...")
                            }

                            else -> {
                                ServiceBus.setMicLevel(0)
                                updateStatus(AssistantState.THINKING, "Gemini düşünüyor...")
                                val reply = GeminiClient.ask(
                                    prompt = commandText,
                                    apiKey = activeConfig.apiKey,
                                    modelName = activeConfig.modelName,
                                    systemPrompt = activeConfig.systemPrompt
                                )
                                ServiceBus.addChat(this, commandText, reply)
                                if (running.get()) {
                                    updateStatus(AssistantState.SPEAKING, "Yanıt okunuyor...")
                                    speakAndWait(reply, 35_000L)
                                    mode = ListenMode.WAKE
                                    wakeRec?.reset()
                                    updateStatus(AssistantState.LISTENING_WAKE, "Uyandırma sözcüğü bekleniyor...")
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            val detail = e.localizedMessage ?: "Bilinmeyen hata"
            ServiceBus.update(false, AssistantState.ERROR, "Hata: $detail")
        } finally {
            ServiceBus.setMicLevel(0)
            ServiceBus.setPartial("")
            try {
                recorder?.stop()
            } catch (_: Exception) {
            }
            recorder?.release()
            wakeRec?.close()
            cmdRec?.close()
            model?.close()

            val wasError = ServiceBus.state.value == AssistantState.ERROR
            running.set(false)
            if (!wasError) {
                ServiceBus.update(false, AssistantState.IDLE, "Başlatmak için küreye dokun")
            }
            stopSelf()
        }
    }

    private fun launchExternalGemini() {
        try {
            val geminiIntent = packageManager.getLaunchIntentForPackage("com.google.android.apps.bard")
            if (geminiIntent != null) {
                geminiIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(geminiIntent)
                return
            }
        } catch (_: Exception) {
        }
        try {
            val voiceIntent = Intent(Intent.ACTION_VOICE_COMMAND).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(voiceIntent)
        } catch (_: Exception) {
        }
    }

    private fun sleepInterruptibly(totalMs: Long) {
        val end = SystemClock.elapsedRealtime() + totalMs
        while (running.get() && SystemClock.elapsedRealtime() < end) {
            try {
                Thread.sleep(200)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun extractJsonText(jsonStr: String?, key: String): String {
        if (jsonStr.isNullOrBlank()) return ""
        return try {
            val raw = JSONObject(jsonStr).optString(key, "")
            AppPrefs.normalizeTr(raw)
        } catch (_: Exception) {
            ""
        }
    }

    private fun vibrateShort() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createOneShot(55L, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun playBeep() {
        var tg: ToneGenerator? = null
        try {
            tg = ToneGenerator(AudioManager.STREAM_MUSIC, 85)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
            Thread.sleep(180)
        } catch (_: Exception) {
        } finally {
            tg?.release()
        }
    }

    private fun speakAndWait(text: String, maxWaitMs: Long) {
        val engine = tts
        if (!ttsReady.get() || engine == null) return

        engine.setSpeechRate(currentConfig.speechRate)
        val utteranceId = UUID.randomUUID().toString()
        isSpeaking.set(true)
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            isSpeaking.set(false)
            return
        }

        val deadline = SystemClock.elapsedRealtime() + maxWaitMs
        while (isSpeaking.get() && running.get() && SystemClock.elapsedRealtime() < deadline) {
            try {
                Thread.sleep(60)
            } catch (_: InterruptedException) {
                break
            }
        }
        if (isSpeaking.get()) {
            isSpeaking.set(false)
            suppressMicUntilMs.set(SystemClock.elapsedRealtime() + 200L)
        }
    }

    private fun stopAssistant() {
        running.set(false)
        isSpeaking.set(false)
        tts?.stop()
        workerThread?.interrupt()
        stopSelf()
    }

    override fun onDestroy() {
        running.set(false)
        isSpeaking.set(false)
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        workerThread?.interrupt()
        try {
            workerThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
