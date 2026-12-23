package com.ozel.geminiasistan

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var bottomNav: BottomNavigationView
    private lateinit var tabHome: View
    private lateinit var tabChat: View
    private lateinit var tabSettings: View

    // Home views
    private lateinit var statusDot: View
    private lateinit var tvPillState: TextView
    private lateinit var tvModeBadge: TextView
    private lateinit var cardSetupAlert: MaterialCardView
    private lateinit var tvSetupAlert: TextView
    private lateinit var btnGoSetup: MaterialButton
    private lateinit var orbRingOuter: View
    private lateinit var orbRingInner: View
    private lateinit var btnOrb: View
    private lateinit var ivOrbIcon: ImageView
    private lateinit var tvOrbStatus: TextView
    private lateinit var tvOrbHint: TextView
    private lateinit var micLevelBar: ProgressBar
    private lateinit var tvPartial: TextView
    private lateinit var btnAskNow: MaterialButton
    private lateinit var btnStopSpeakHome: MaterialButton
    private lateinit var homeWakeChips: ChipGroup

    // Chat views
    private lateinit var chatScroll: ScrollView
    private lateinit var chatContainer: LinearLayout
    private lateinit var etChatInput: EditText
    private lateinit var btnSendChat: FloatingActionButton
    private lateinit var btnNewChat: MaterialButton
    private lateinit var btnClearChat: ImageButton

    // Settings views
    private lateinit var modelStatusText: TextView
    private lateinit var modelProgressBar: LinearProgressIndicator
    private lateinit var btnDownloadModel: MaterialButton
    private lateinit var settingsWakeChips: ChipGroup
    private lateinit var etNewWakeWord: TextInputEditText
    private lateinit var btnAddWakeWord: MaterialButton
    private lateinit var etExitWords: TextInputEditText
    private lateinit var rgWakeMode: RadioGroup
    private lateinit var rbModeApi: RadioButton
    private lateinit var rbModeLaunch: RadioButton
    private lateinit var cardApiSettings: MaterialCardView
    private lateinit var etApiKey: TextInputEditText
    private lateinit var chipModelLite: Chip
    private lateinit var chipModelFlash: Chip
    private lateinit var chipModelHydrogen: Chip
    private lateinit var etModelName: TextInputEditText
    private lateinit var etSystemPrompt: TextInputEditText
    private lateinit var switchBeep: MaterialSwitch
    private lateinit var switchVibrate: MaterialSwitch
    private lateinit var tvSpeechRateLabel: TextView
    private lateinit var sliderSpeechRate: Slider
    private lateinit var tvTimeoutLabel: TextView
    private lateinit var sliderCmdTimeout: Slider
    private lateinit var btnTestTts: MaterialButton
    private lateinit var btnBattery: MaterialButton
    private lateinit var btnAppInfo: MaterialButton
    private lateinit var btnSaveSettings: MaterialButton

    private val wakeWordsDraft = mutableListOf<String>()
    private var isDownloading = false
    private var localTts: TextToSpeech? = null
    private var localTtsReady = false
    private var pulseOuterAnim: ObjectAnimator? = null
    private var pulseInnerAnim: ObjectAnimator? = null
    private var lastAnimatedState: AssistantState? = null
    private val timeFmt = SimpleDateFormat("HH:mm", AppPrefs.TR_LOCALE)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true || hasAudioPermission()
        if (micGranted) {
            startAssistantService()
        } else {
            Toast.makeText(
                this,
                "Uyandırma sözcüğünü dinlemek için mikrofon izni gerekli.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        ServiceBus.setChats(ChatStore.load(this))
        localTts = TextToSpeech(this, this)

        bindViews()
        setupBottomNav()
        loadConfigIntoUi()
        refreshModelStatus()
        refreshSetupBanner()
        setupListeners()
        observeServiceBus()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val engine = localTts ?: return
            val res = engine.setLanguage(AppPrefs.TR_LOCALE)
            localTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onResume() {
        super.onResume()
        refreshBatteryButton()
        refreshModelStatus()
        refreshSetupBanner()
    }

    override fun onDestroy() {
        stopOrbPulse()
        try {
            localTts?.stop()
            localTts?.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun bindViews() {
        bottomNav = findViewById(R.id.bottomNav)
        tabHome = findViewById(R.id.tabHome)
        tabChat = findViewById(R.id.tabChat)
        tabSettings = findViewById(R.id.tabSettings)

        statusDot = findViewById(R.id.statusDot)
        tvPillState = findViewById(R.id.tvPillState)
        tvModeBadge = findViewById(R.id.tvModeBadge)
        cardSetupAlert = findViewById(R.id.cardSetupAlert)
        tvSetupAlert = findViewById(R.id.tvSetupAlert)
        btnGoSetup = findViewById(R.id.btnGoSetup)
        orbRingOuter = findViewById(R.id.orbRingOuter)
        orbRingInner = findViewById(R.id.orbRingInner)
        btnOrb = findViewById(R.id.btnOrb)
        ivOrbIcon = findViewById(R.id.ivOrbIcon)
        tvOrbStatus = findViewById(R.id.tvOrbStatus)
        tvOrbHint = findViewById(R.id.tvOrbHint)
        micLevelBar = findViewById(R.id.micLevelBar)
        tvPartial = findViewById(R.id.tvPartial)
        btnAskNow = findViewById(R.id.btnAskNow)
        btnStopSpeakHome = findViewById(R.id.btnStopSpeakHome)
        homeWakeChips = findViewById(R.id.homeWakeChips)

        chatScroll = findViewById(R.id.chatScroll)
        chatContainer = findViewById(R.id.chatContainer)
        etChatInput = findViewById(R.id.etChatInput)
        btnSendChat = findViewById(R.id.btnSendChat)
        btnNewChat = findViewById(R.id.btnNewChat)
        btnClearChat = findViewById(R.id.btnClearChat)

        modelStatusText = findViewById(R.id.modelStatusText)
        modelProgressBar = findViewById(R.id.modelProgressBar)
        btnDownloadModel = findViewById(R.id.btnDownloadModel)
        settingsWakeChips = findViewById(R.id.settingsWakeChips)
        etNewWakeWord = findViewById(R.id.etNewWakeWord)
        btnAddWakeWord = findViewById(R.id.btnAddWakeWord)
        etExitWords = findViewById(R.id.etExitWords)
        rgWakeMode = findViewById(R.id.rgWakeMode)
        rbModeApi = findViewById(R.id.rbModeApi)
        rbModeLaunch = findViewById(R.id.rbModeLaunch)
        cardApiSettings = findViewById(R.id.cardApiSettings)
        etApiKey = findViewById(R.id.etApiKey)
        chipModelLite = findViewById(R.id.chipModelLite)
        chipModelFlash = findViewById(R.id.chipModelFlash)
        chipModelHydrogen = findViewById(R.id.chipModelHydrogen)
        etModelName = findViewById(R.id.etModelName)
        etSystemPrompt = findViewById(R.id.etSystemPrompt)
        switchBeep = findViewById(R.id.switchBeep)
        switchVibrate = findViewById(R.id.switchVibrate)
        tvSpeechRateLabel = findViewById(R.id.tvSpeechRateLabel)
        sliderSpeechRate = findViewById(R.id.sliderSpeechRate)
        tvTimeoutLabel = findViewById(R.id.tvTimeoutLabel)
        sliderCmdTimeout = findViewById(R.id.sliderCmdTimeout)
        btnTestTts = findViewById(R.id.btnTestTts)
        btnBattery = findViewById(R.id.btnBattery)
        btnAppInfo = findViewById(R.id.btnAppInfo)
        btnSaveSettings = findViewById(R.id.btnSaveSettings)
    }

    private fun setupBottomNav() {
        bottomNav.setOnItemSelectedListener { item ->
            tabHome.visibility = if (item.itemId == R.id.nav_home) View.VISIBLE else View.GONE
            tabChat.visibility = if (item.itemId == R.id.nav_chat) View.VISIBLE else View.GONE
            tabSettings.visibility = if (item.itemId == R.id.nav_settings) View.VISIBLE else View.GONE
            true
        }
    }

    private fun loadConfigIntoUi() {
        val cfg = AppPrefs.load(this)
        wakeWordsDraft.clear()
        wakeWordsDraft.addAll(cfg.wakeWords)
        renderWakeChips()

        etExitWords.setText(cfg.exitWordsRaw)
        etApiKey.setText(cfg.apiKey)
        etModelName.setText(cfg.modelName)
        etSystemPrompt.setText(cfg.systemPrompt)
        switchBeep.isChecked = cfg.useBeep
        switchVibrate.isChecked = cfg.vibrateOnWake
        sliderSpeechRate.value = ((cfg.speechRate * 10f).toInt() * 10).coerceIn(70, 160).toFloat()
        sliderCmdTimeout.value = cfg.cmdStartTimeoutSec.toFloat()
        updateSliderLabels()

        if (cfg.wakeMode == WakeMode.LAUNCH_GEMINI) {
            rbModeLaunch.isChecked = true
            cardApiSettings.alpha = 0.5f
            tvModeBadge.text = "Mod: Resmî Gemini uygulamasını aç"
        } else {
            rbModeApi.isChecked = true
            cardApiSettings.alpha = 1.0f
            tvModeBadge.text = "Mod: Çevrimdışı uyandırma + Gemini API"
        }
    }

    private fun updateSliderLabels() {
        tvSpeechRateLabel.text = "Sesli Okuma Hızı: %.1fx".format(AppPrefs.TR_LOCALE, sliderSpeechRate.value / 100f)
        tvTimeoutLabel.text = "Komut Bekleme Süresi: ${sliderCmdTimeout.value.toInt()} sn"
    }

    private fun renderWakeChips() {
        homeWakeChips.removeAllViews()
        settingsWakeChips.removeAllViews()

        for (word in wakeWordsDraft) {
            val homeChip = Chip(this).apply {
                text = word
                isClickable = false
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, R.color.surface_elevated)
                )
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                chipStrokeColor = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, R.color.stroke_subtle)
                )
                chipStrokeWidth = 2f
            }
            homeWakeChips.addView(homeChip)

            val editChip = Chip(this).apply {
                text = word
                isCloseIconVisible = true
                isCheckable = false
                chipBackgroundColor = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, R.color.surface_elevated)
                )
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                closeIconTint = ColorStateList.valueOf(
                    ContextCompat.getColor(this@MainActivity, R.color.text_secondary)
                )
                setOnCloseIconClickListener {
                    if (wakeWordsDraft.size <= 1) {
                        Toast.makeText(
                            this@MainActivity,
                            "En az bir uyandırma sözcüğü kalmalı.",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnCloseIconClickListener
                    }
                    wakeWordsDraft.remove(word)
                    renderWakeChips()
                    saveUiConfig(reloadIfRunning = true)
                }
            }
            settingsWakeChips.addView(editChip)
        }
    }

    private fun addWakeWordFromInput() {
        val raw = etNewWakeWord.text?.toString() ?: ""
        val parsed = AppPrefs.parseWordList(raw)
        if (parsed.isEmpty()) return
        var added = 0
        for (p in parsed) {
            if (!wakeWordsDraft.contains(p)) {
                wakeWordsDraft.add(p)
                added++
            }
        }
        etNewWakeWord.setText("")
        if (added > 0) {
            renderWakeChips()
            saveUiConfig(reloadIfRunning = true)
            Toast.makeText(this, "Sözcük eklendi.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveUiConfig(reloadIfRunning: Boolean = false): AssistantConfig {
        val rawWake = if (wakeWordsDraft.isEmpty()) AppPrefs.DEFAULT_WAKE_WORDS else wakeWordsDraft.joinToString(", ")
        val mode = if (rbModeLaunch.isChecked) WakeMode.LAUNCH_GEMINI else WakeMode.API_CHAT
        val cfg = AssistantConfig(
            apiKey = etApiKey.text?.toString() ?: "",
            modelName = etModelName.text?.toString() ?: AppPrefs.DEFAULT_MODEL,
            systemPrompt = etSystemPrompt.text?.toString() ?: AppPrefs.DEFAULT_SYSTEM_PROMPT,
            wakeWordsRaw = rawWake,
            exitWordsRaw = etExitWords.text?.toString() ?: AppPrefs.DEFAULT_EXIT_WORDS,
            useBeep = switchBeep.isChecked,
            vibrateOnWake = switchVibrate.isChecked,
            speechRate = sliderSpeechRate.value / 100f,
            cmdStartTimeoutSec = sliderCmdTimeout.value.toInt(),
            wakeMode = mode
        )
        AppPrefs.save(this, cfg)

        if (cfg.wakeMode == WakeMode.LAUNCH_GEMINI) {
            cardApiSettings.alpha = 0.5f
            tvModeBadge.text = "Mod: Resmî Gemini uygulamasını aç"
        } else {
            cardApiSettings.alpha = 1.0f
            tvModeBadge.text = "Mod: Çevrimdışı uyandırma + Gemini API"
        }

        if (reloadIfRunning && ServiceBus.isRunning.value) {
            val reloadIntent = Intent(this, WakeWordService::class.java).apply {
                action = WakeWordService.ACTION_RELOAD
            }
            startService(reloadIntent)
        }
        refreshSetupBanner()
        return AppPrefs.load(this)
    }

    private fun setupListeners() {
        btnGoSetup.setOnClickListener {
            bottomNav.selectedItemId = R.id.nav_settings
        }

        btnOrb.setOnClickListener {
            if (ServiceBus.isRunning.value) {
                startService(Intent(this, WakeWordService::class.java).apply {
                    action = WakeWordService.ACTION_STOP
                })
            } else {
                val cfg = saveUiConfig()
                if (!ModelDownloader.isModelReady(this)) {
                    bottomNav.selectedItemId = R.id.nav_settings
                    Toast.makeText(
                        this,
                        "Önce 1. adımdan Türkçe ses modelini indir (~35 MB).",
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                if (cfg.wakeMode == WakeMode.API_CHAT && cfg.apiKey.isBlank()) {
                    bottomNav.selectedItemId = R.id.nav_settings
                    etApiKey.requestFocus()
                    Toast.makeText(
                        this,
                        "API anahtarını gir veya 'Resmî Gemini uygulamasını aç' modunu seç.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                requestPermissionsAndStart()
            }
        }

        btnAskNow.setOnClickListener {
            if (!ServiceBus.isRunning.value) {
                Toast.makeText(this, "Önce küreye dokunarak asistanı başlat.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startService(Intent(this, WakeWordService::class.java).apply {
                action = WakeWordService.ACTION_TRIGGER_NOW
            })
        }

        btnStopSpeakHome.setOnClickListener {
            localTts?.stop()
            if (ServiceBus.isRunning.value) {
                startService(Intent(this, WakeWordService::class.java).apply {
                    action = WakeWordService.ACTION_STOP_SPEAKING
                })
            }
        }

        // Chat listeners
        btnSendChat.setOnClickListener { sendTypedMessage() }
        etChatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendTypedMessage()
                true
            } else {
                false
            }
        }
        btnNewChat.setOnClickListener {
            GeminiClient.clearHistory()
            Toast.makeText(this, "Sohbet hafızası sıfırlandı (yeni konu).", Toast.LENGTH_SHORT).show()
        }
        btnClearChat.setOnClickListener {
            GeminiClient.clearHistory()
            ServiceBus.clearChats(this)
            Toast.makeText(this, "Sohbet geçmişi temizlendi.", Toast.LENGTH_SHORT).show()
        }

        // Settings listeners
        btnDownloadModel.setOnClickListener {
            if (!isDownloading) downloadModel()
        }
        btnAddWakeWord.setOnClickListener { addWakeWordFromInput() }
        etNewWakeWord.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                addWakeWordFromInput()
                true
            } else {
                false
            }
        }

        rgWakeMode.setOnCheckedChangeListener { _, _ -> saveUiConfig(reloadIfRunning = true) }
        chipModelLite.setOnClickListener { etModelName.setText("gemini-3.5-flash-lite") }
        chipModelFlash.setOnClickListener { etModelName.setText("gemini-3.8-flash") }
        chipModelHydrogen.setOnClickListener { etModelName.setText("gemini-4-hydrogen") }

        sliderSpeechRate.addOnChangeListener { _, _, _ -> updateSliderLabels() }
        sliderCmdTimeout.addOnChangeListener { _, _, _ -> updateSliderLabels() }

        btnTestTts.setOnClickListener {
            speakLocally("Merhaba! Türkçe sesli okuma sorunsuz çalışıyor.")
        }

        btnBattery.setOnClickListener { openBatteryOptimizationSettings() }
        btnAppInfo.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                })
            } catch (_: Exception) {
            }
        }

        btnSaveSettings.setOnClickListener {
            saveUiConfig(reloadIfRunning = true)
            Toast.makeText(this, "Ayarlar kaydedildi ve uygulandı.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendTypedMessage() {
        val text = etChatInput.text?.toString()?.trim() ?: ""
        if (text.isEmpty()) return
        val cfg = saveUiConfig()
        if (cfg.apiKey.isBlank()) {
            bottomNav.selectedItemId = R.id.nav_settings
            Toast.makeText(this, "Yazılı sohbet için önce Gemini API anahtarını gir.", Toast.LENGTH_LONG).show()
            return
        }
        etChatInput.setText("")
        btnSendChat.isEnabled = false

        lifecycleScope.launch {
            val reply = withContext(Dispatchers.IO) {
                GeminiClient.ask(text, cfg.apiKey, cfg.modelName, cfg.systemPrompt)
            }
            ServiceBus.addChat(this@MainActivity, text, reply)
            btnSendChat.isEnabled = true
        }
    }

    private fun speakLocally(text: String) {
        if (!localTtsReady) {
            Toast.makeText(
                this,
                "Türkçe TTS ses paketi bulunamadı. Telefon ayarlarından kontrol et.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        localTts?.setSpeechRate(sliderSpeechRate.value / 100f)
        localTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "local_play")
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Gemini yanıtı", text))
        Toast.makeText(this, "Kopyalandı.", Toast.LENGTH_SHORT).show()
    }

    private fun observeServiceBus() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ServiceBus.isRunning.collect { running ->
                        tvPillState.text = if (running) "Aktif" else "Kapalı"
                        ivOrbIcon.setImageResource(if (running) R.drawable.ic_stop else R.drawable.ic_mic)
                        tvOrbHint.text = if (running) {
                            "Ekranı kapatsan da arka planda seni dinliyor. Durdurmak için küreye dokun."
                        } else {
                            "Ekran kapalıyken de arka planda dinlemek için küreye dokun."
                        }
                    }
                }
                launch {
                    ServiceBus.statusText.collect { status ->
                        tvOrbStatus.text = status
                    }
                }
                launch {
                    ServiceBus.partialText.collect { partial ->
                        tvPartial.text = partial
                    }
                }
                launch {
                    ServiceBus.micLevel.collect { level ->
                        micLevelBar.setProgress(level, true)
                    }
                }
                launch {
                    ServiceBus.state.collect { state ->
                        applyOrbTheme(state)
                    }
                }
                launch {
                    ServiceBus.chats.collect { list ->
                        renderChatList(list)
                    }
                }
            }
        }
    }

    private fun applyOrbTheme(state: AssistantState) {
        val colorRes = when (state) {
            AssistantState.IDLE -> R.color.accent_blue
            AssistantState.LISTENING_WAKE -> R.color.accent_green
            AssistantState.LISTENING_CMD -> R.color.accent_blue
            AssistantState.THINKING -> R.color.accent_amber
            AssistantState.SPEAKING -> R.color.accent_purple
            AssistantState.ERROR -> R.color.accent_red
        }
        val color = ContextCompat.getColor(this, colorRes)
        statusDot.backgroundTintList = ColorStateList.valueOf(
            if (state == AssistantState.IDLE) ContextCompat.getColor(this, R.color.text_muted) else color
        )

        val ringColor = (color and 0x00FFFFFF) or 0x55000000
        (orbRingOuter.background?.mutate() as? GradientDrawable)?.setColor(ringColor)
        (orbRingInner.background?.mutate() as? GradientDrawable)?.setColor((color and 0x00FFFFFF) or 0x77000000)

        if (lastAnimatedState == state) return
        lastAnimatedState = state
        stopOrbPulse()

        when (state) {
            AssistantState.IDLE, AssistantState.ERROR -> {
                orbRingOuter.scaleX = 1f; orbRingOuter.scaleY = 1f
                orbRingInner.scaleX = 1f; orbRingInner.scaleY = 1f
            }
            AssistantState.LISTENING_WAKE -> startOrbPulse(1.08f, 1800L)
            AssistantState.LISTENING_CMD -> startOrbPulse(1.16f, 850L)
            AssistantState.THINKING -> startOrbPulse(1.12f, 650L)
            AssistantState.SPEAKING -> startOrbPulse(1.18f, 750L)
        }
    }

    private fun startOrbPulse(maxScale: Float, durationMs: Long) {
        val outerSX = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.94f, maxScale)
        val outerSY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.94f, maxScale)
        pulseOuterAnim = ObjectAnimator.ofPropertyValuesHolder(orbRingOuter, outerSX, outerSY).apply {
            duration = durationMs
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
        val innerSX = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.96f, maxScale * 0.95f)
        val innerSY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.96f, maxScale * 0.95f)
        pulseInnerAnim = ObjectAnimator.ofPropertyValuesHolder(orbRingInner, innerSX, innerSY).apply {
            duration = (durationMs * 0.85f).toLong()
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopOrbPulse() {
        pulseOuterAnim?.cancel()
        pulseInnerAnim?.cancel()
        pulseOuterAnim = null
        pulseInnerAnim = null
    }

    private fun renderChatList(list: List<ChatEntry>) {
        chatContainer.removeAllViews()
        if (list.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Henüz sohbet yok.\nUyandırma sözcüğünü söyle veya aşağıdan yaz."
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
                textSize = 14f
                gravity = android.view.Gravity.CENTER
                setPadding(32, 120, 32, 32)
            }
            chatContainer.addView(empty)
            return
        }

        val inflater = LayoutInflater.from(this)
        for (entry in list) {
            val itemView = inflater.inflate(R.layout.item_chat_bubble, chatContainer, false)
            val timeStr = timeFmt.format(Date(entry.timestampMs))
            itemView.findViewById<TextView>(R.id.tvUserMsg).text = entry.userText
            itemView.findViewById<TextView>(R.id.tvUserTime).text = timeStr
            itemView.findViewById<TextView>(R.id.tvAiMsg).text = entry.replyText
            itemView.findViewById<TextView>(R.id.tvAiTime).text = timeStr
            itemView.findViewById<ImageButton>(R.id.btnBubbleSpeak).setOnClickListener {
                speakLocally(entry.replyText)
            }
            itemView.findViewById<ImageButton>(R.id.btnBubbleCopy).setOnClickListener {
                copyText(entry.replyText)
            }
            chatContainer.addView(itemView)
        }
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun downloadModel() {
        isDownloading = true
        btnDownloadModel.isEnabled = false
        modelProgressBar.visibility = View.VISIBLE
        modelProgressBar.progress = 0

        lifecycleScope.launch {
            val result = ModelDownloader.downloadAndExtract(this@MainActivity) { pct, msg ->
                modelProgressBar.progress = pct
                modelStatusText.text = msg
            }
            isDownloading = false
            btnDownloadModel.isEnabled = true

            result.onSuccess {
                refreshModelStatus()
                refreshSetupBanner()
                Toast.makeText(
                    this@MainActivity,
                    "Türkçe ses modeli hazır! Artık çevrimdışı uyandırma aktif.",
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { err ->
                modelProgressBar.visibility = View.GONE
                val detail = err.localizedMessage ?: "Bağlantı sorunu"
                modelStatusText.text = "İndirme hatası: $detail"
                Toast.makeText(this@MainActivity, "Model indirilemedi.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshModelStatus() {
        if (isDownloading) return
        if (ModelDownloader.isModelReady(this)) {
            modelProgressBar.visibility = View.GONE
            modelStatusText.text = "✓ Model kurulu ve hazır (uyandırma internetsiz çalışır)."
            modelStatusText.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
            btnDownloadModel.text = "Modeli Yeniden İndir"
        } else {
            modelStatusText.text = "Model henüz indirilmedi (~35 MB, yalnızca bir kez indirilir)."
            modelStatusText.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            btnDownloadModel.text = "Türkçe Modeli İndir (~35 MB)"
        }
    }

    private fun refreshSetupBanner() {
        val cfg = AppPrefs.load(this)
        val modelOk = ModelDownloader.isModelReady(this)
        val apiOk = cfg.wakeMode == WakeMode.LAUNCH_GEMINI || cfg.apiKey.isNotBlank()

        when {
            !modelOk -> {
                cardSetupAlert.visibility = View.VISIBLE
                tvSetupAlert.text = "1. adım: Çevrimdışı Türkçe ses modelini indir (~35 MB)."
            }
            !apiOk -> {
                cardSetupAlert.visibility = View.VISIBLE
                tvSetupAlert.text = "Gemini API anahtarını gir veya 'Resmî Gemini'yi aç' modunu seç."
            }
            else -> {
                cardSetupAlert.visibility = View.GONE
            }
        }
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (!hasAudioPermission()) needed.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isEmpty()) {
            startAssistantService()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun startAssistantService() {
        val intent = Intent(this, WakeWordService::class.java).apply {
            action = WakeWordService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun refreshBatteryButton() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            btnBattery.text = "✓ Arka Plan Pil Kısıtlaması Kapalı"
        } else {
            btnBattery.text = "Pil Optimizasyonunu Kapat"
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            })
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(
                    this,
                    "Ayarlar > Uygulamalar > Özel Gemini > Pil > Kısıtlanmamış yolunu seç.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
