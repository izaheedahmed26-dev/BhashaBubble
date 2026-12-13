package com.bhashabubble.translator.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothHeadset
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.bhashabubble.translator.R
import com.bhashabubble.translator.api.GeminiLiveClient
import com.bhashabubble.translator.api.GeminiTranslator
import com.bhashabubble.translator.api.WhisperApiClient
import com.bhashabubble.translator.audio.AudioCaptureManager
import com.bhashabubble.translator.data.AppLanguage
import com.bhashabubble.translator.data.AppPreferences
import com.bhashabubble.translator.data.AudioSourceMode
import com.bhashabubble.translator.data.SttEngine
import com.bhashabubble.translator.data.TranslationStateBus
import com.bhashabubble.translator.databinding.OverlayFloatingBubbleBinding
import com.bhashabubble.translator.speech.LiveSpeechRecognizer
import com.bhashabubble.translator.tts.VoiceOutputManager
import com.bhashabubble.translator.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingBubbleService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var prefs: AppPreferences
    private lateinit var windowManager: WindowManager
    private lateinit var voiceOutput: VoiceOutputManager
    private val geminiTranslator = GeminiTranslator()
    private val whisperClient = WhisperApiClient()

    private var geminiLiveClient: GeminiLiveClient? = null
    private var speechRecognizer: LiveSpeechRecognizer? = null
    private var audioCaptureManager: AudioCaptureManager? = null
    private var mediaProjection: MediaProjection? = null

    private var bubbleBinding: OverlayFloatingBubbleBinding? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var isListening = false
    private var isCollapsed = false
    private var activeSourceLanguage = AppLanguage.AUTO
    private var activeLanguage = AppLanguage.HINDI
    private var activeAudioMode = AudioSourceMode.SPEAKER_MIC
    private var isHeadsetReceiverRegistered = false

    private val headsetReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!prefs.autoHeadphoneTranslate) return

            when (intent?.action) {
                AudioManager.ACTION_HEADSET_PLUG -> {
                    val state = intent.getIntExtra("state", -1)
                    if (state == 1 && !isListening && prefs.geminiApiKey.isNotEmpty()) {
                        showBubbleOverlay()
                        updateStatus("Headphone connected — auto-starting live translate...")
                        startListeningPipeline()
                    } else if (state == 0 && isListening) {
                        stopListeningPipeline()
                        updateStatus("Headphone disconnected — paused")
                    }
                }
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothHeadset.EXTRA_STATE,
                        BluetoothHeadset.STATE_DISCONNECTED
                    )
                    if (state == BluetoothHeadset.STATE_CONNECTED &&
                        !isListening &&
                        prefs.geminiApiKey.isNotEmpty()
                    ) {
                        showBubbleOverlay()
                        updateStatus("Bluetooth audio connected — auto-starting live translate...")
                        startListeningPipeline()
                    } else if (state == BluetoothHeadset.STATE_DISCONNECTED && isListening) {
                        stopListeningPipeline()
                        updateStatus("Bluetooth audio disconnected — paused")
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences(this)
        activeSourceLanguage = prefs.sourceLanguage
        activeLanguage = prefs.targetLanguage
        activeAudioMode = prefs.audioSourceMode
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        createNotificationChannel()
        registerHeadsetAutoTranslateReceiver()

        voiceOutput = VoiceOutputManager(this) { isSpeaking ->
            serviceScope.launch(Dispatchers.Main.immediate) {
                TranslationStateBus.update { it.copy(isSpeakingTts = isSpeaking) }
                if (prefs.echoGuardEnabled) {
                    audioCaptureManager?.setMutedForTts(isSpeaking)
                    if (isSpeaking) {
                        speechRecognizer?.pauseForTts()
                    } else {
                        speechRecognizer?.resumeAfterTts()
                    }
                }
            }
        }
        voiceOutput.setLanguage(activeLanguage)
        voiceOutput.setSpeechRate(prefs.speechRate)

        geminiLiveClient = GeminiLiveClient(
            onTranscriptUpdate = { liveText ->
                serviceScope.launch(Dispatchers.Main.immediate) {
                    if (liveText.isNotBlank() && isListening) {
                        bubbleBinding?.tvLiveTranslated?.text = liveText
                        TranslationStateBus.appendTranscript(
                            english = "(Live Stream)",
                            translated = liveText,
                            language = activeLanguage,
                            sourceMode = activeAudioMode
                        )
                    }
                }
            },
            onStatusChange = { status ->
                serviceScope.launch(Dispatchers.Main.immediate) {
                    updateStatus(status)
                }
            },
            onPlaybackStateChanged = { isPlayingLiveAudio ->
                serviceScope.launch(Dispatchers.Main.immediate) {
                    TranslationStateBus.update { it.copy(isSpeakingTts = isPlayingLiveAudio) }
                    if (prefs.echoGuardEnabled) {
                        audioCaptureManager?.setMutedForTts(isPlayingLiveAudio)
                    }
                }
            },
            onError = { err ->
                serviceScope.launch(Dispatchers.Main.immediate) {
                    updateStatus("Live stream error: $err")
                }
            }
        )

        speechRecognizer = LiveSpeechRecognizer(
            context = this,
            chunkIntervalMs = { prefs.chunkSeconds * 1000L },
            onEnglishChunk = { english -> handleEnglishTranscript(english) },
            onStatusUpdate = { status -> updateStatus(status) }
        )

        audioCaptureManager = AudioCaptureManager(
            context = this,
            scope = serviceScope,
            onAudioChunkReady = { wavBytes -> handleCapturedAudioChunk(wavBytes) },
            onLivePcmFrameReady = { pcmBytes ->
                if (isListening && prefs.sttEngine == SttEngine.GEMINI_LIVE_STREAM) {
                    geminiLiveClient?.sendPcmAudioChunk(pcmBytes)
                }
            },
            onDrmBlockedFallback = {
                serviceScope.launch(Dispatchers.Main.immediate) {
                    activeAudioMode = AudioSourceMode.SPEAKER_MIC
                    prefs.audioSourceMode = AudioSourceMode.SPEAKER_MIC
                    updateBubbleUi()
                    updateStatus("App blocked internal capture — switched to Speaker/Mic.")
                    Toast.makeText(
                        this@FloatingBubbleService,
                        "Internal audio blocked by app; using Speaker/Mic instead.",
                        Toast.LENGTH_SHORT
                    ).show()
                    if (isListening) {
                        stopCaptureEngines()
                        startCaptureEngines()
                    }
                }
            },
            onError = { message ->
                serviceScope.launch(Dispatchers.Main.immediate) {
                    updateStatus(message)
                }
            }
        )
    }

    private fun registerHeadsetAutoTranslateReceiver() {
        if (isHeadsetReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            headsetReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isHeadsetReceiverRegistered = true
    }

    private fun isHeadsetConnected(): Boolean {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_SHOW_BUBBLE

        val projCode = intent?.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val projData = intent?.let {
            IntentCompat.getParcelableExtra(it, EXTRA_PROJECTION_DATA, Intent::class.java)
        }
        val hasProjectionGrant = projCode == Activity.RESULT_OK && projData != null

        startForegroundWithType(includeMediaProjection = hasProjectionGrant)

        if (hasProjectionGrant && projData != null) {
            releaseMediaProjection()
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = manager.getMediaProjection(projCode, projData)
            activeAudioMode = AudioSourceMode.INTERNAL_AUDIO
            prefs.audioSourceMode = AudioSourceMode.INTERNAL_AUDIO
        } else {
            activeAudioMode = prefs.audioSourceMode
            if (activeAudioMode == AudioSourceMode.INTERNAL_AUDIO && mediaProjection == null) {
                activeAudioMode = AudioSourceMode.SPEAKER_MIC
            }
        }

        activeSourceLanguage = prefs.sourceLanguage
        activeLanguage = prefs.targetLanguage
        voiceOutput.setLanguage(activeLanguage)
        voiceOutput.setSpeechRate(prefs.speechRate)

        when (action) {
            ACTION_SHOW_BUBBLE -> {
                showBubbleOverlay()
                updateBubbleUi()
                if (prefs.autoHeadphoneTranslate && isHeadsetConnected() && !isListening && prefs.geminiApiKey.isNotEmpty()) {
                    startListeningPipeline()
                }
            }
            ACTION_START_TRANSLATION -> {
                showBubbleOverlay()
                startListeningPipeline()
            }
            ACTION_STOP_TRANSLATION -> {
                stopListeningPipeline()
            }
            ACTION_SWITCH_LANGUAGE -> {
                val code = intent?.getStringExtra(EXTRA_LANGUAGE_CODE)
                switchLanguage(AppLanguage.fromCode(code))
            }
            ACTION_CLOSE_BUBBLE -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }

        return START_STICKY
    }

    private fun startForegroundWithType(includeMediaProjection: Boolean) {
        val notification = buildNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (includeMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubbleOverlay() {
        if (bubbleBinding != null) return
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Grant Display over other apps permission first.", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        val themedContext = ContextThemeWrapper(this, R.style.Theme_BhashaBubble)
        val binding = OverlayFloatingBubbleBinding.inflate(LayoutInflater.from(themedContext))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.bubbleX
            y = prefs.bubbleY
        }

        attachDragListener(binding.dragHandleBar, params)
        attachDragListener(binding.collapsedBubble, params) {
            isCollapsed = false
            updateBubbleUi()
        }

        binding.btnMinimize.setOnClickListener {
            isCollapsed = true
            updateBubbleUi()
        }

        binding.btnCloseBubble.setOnClickListener {
            stopSelf()
        }

        binding.btnLangHindi.setOnClickListener {
            switchLanguage(AppLanguage.HINDI)
        }

        binding.btnLangTamil.setOnClickListener {
            showAllLanguagesPicker()
        }

        binding.btnToggleStartStop.setOnClickListener {
            if (isListening) {
                stopListeningPipeline()
            } else {
                startListeningPipeline()
            }
        }

        windowManager.addView(binding.root, params)
        bubbleBinding = binding
        bubbleParams = params

        TranslationStateBus.update {
            it.copy(
                isBubbleVisible = true,
                activeLanguage = activeLanguage,
                activeAudioMode = activeAudioMode,
                statusMessage = "Floating bubble ready — tap Start to translate"
            )
        }
    }
        private fun showAllLanguagesPicker() {
        val allTargets = AppLanguage.targetLanguages()
        val labels = allTargets.map { it.displayLabel }.toTypedArray()
        val currentIndex = allTargets.indexOf(activeLanguage).coerceAtLeast(0)

        val themedContext = ContextThemeWrapper(this, R.style.Theme_BhashaBubble)
        val dialog = AlertDialog.Builder(themedContext)
            .setTitle("Select Output Language (${allTargets.size} Languages)")
            .setSingleChoiceItems(labels, currentIndex) { dlg, which ->
                switchLanguage(allTargets[which])
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .create()

        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(
        view: View,
        params: WindowManager.LayoutParams,
        onTap: (() -> Unit)? = null
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) {
                        moved = true
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    bubbleBinding?.root?.let { root ->
                        windowManager.updateViewLayout(root, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    prefs.bubbleX = params.x
                    prefs.bubbleY = params.y
                    if (!moved) {
                        onTap?.invoke()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun switchLanguage(language: AppLanguage) {
        activeLanguage = language
        prefs.targetLanguage = language
        voiceOutput.setLanguage(language)
        updateBubbleUi()
        TranslationStateBus.update {
            it.copy(
                activeLanguage = language,
                statusMessage = "Switched voice output to ${language.displayLabel}"
            )
        }
        if (isListening && prefs.sttEngine == SttEngine.GEMINI_LIVE_STREAM) {
            stopCaptureEngines()
            startCaptureEngines()
        }
    }

    private fun startListeningPipeline() {
        if (prefs.geminiApiKey.isEmpty()) {
            updateStatus("Add your free Gemini API key in Settings first.")
            Toast.makeText(this, "Please add your Gemini API key in Settings.", Toast.LENGTH_LONG).show()
            return
        }

        isListening = true
        activeSourceLanguage = prefs.sourceLanguage
        voiceOutput.setLanguage(activeLanguage)
        voiceOutput.setSpeechRate(prefs.speechRate)
        startCaptureEngines()
        updateBubbleUi()
        updateNotification()
    }

    private fun startCaptureEngines() {
        val engine = prefs.sttEngine

        if (engine == SttEngine.GEMINI_LIVE_STREAM) {
            speechRecognizer?.stop()
            val voice = prefs.voicePersona
            bubbleBinding?.tvLiveEnglish?.text =
                "Input: ${activeSourceLanguage.nativeLabel} → ${activeLanguage.nativeLabel} (${if (voice.isMale) "Male" else "Female"})"
            geminiLiveClient?.connect(
                apiKey = prefs.geminiApiKey,
                sourceLanguage = activeSourceLanguage,
                targetLanguage = activeLanguage,
                voicePersona = voice
            )
            audioCaptureManager?.start(
                mode = activeAudioMode,
                chunkSeconds = prefs.chunkSeconds,
                mediaProjection = mediaProjection,
                liveStreamMode = true
            )
            return
        }

        val useAudioRecord = activeAudioMode == AudioSourceMode.INTERNAL_AUDIO ||
            engine == SttEngine.OPENAI_WHISPER ||
            engine == SttEngine.GEMINI_DIRECT_AUDIO

        if (useAudioRecord) {
            speechRecognizer?.stop()
            val label = if (activeAudioMode == AudioSourceMode.INTERNAL_AUDIO) {
                "Capturing internal audio (${prefs.chunkSeconds}s chunks)..."
            } else {
                "Listening via Speaker/Mic AEC (${prefs.chunkSeconds}s chunks)..."
            }
            updateStatus(label)
            audioCaptureManager?.start(
                mode = activeAudioMode,
                chunkSeconds = prefs.chunkSeconds,
                mediaProjection = mediaProjection,
                liveStreamMode = false
            )
        } else {
            audioCaptureManager?.stop()
            updateStatus("Listening to speaker via SpeechRecognizer...")
            speechRecognizer?.start()
        }
    }

    private fun stopCaptureEngines() {
        geminiLiveClient?.disconnect()
        speechRecognizer?.stop()
        audioCaptureManager?.stop()
    }

    private fun stopListeningPipeline() {
        isListening = false
        stopCaptureEngines()
        voiceOutput.stopSpeaking()
        updateStatus("Paused — tap Start to resume")
        updateBubbleUi()
        updateNotification()
    }

    private fun handleEnglishTranscript(englishText: String) {
        val clean = englishText.trim()
        if (clean.length < 3 || !isListening) return

        val languageAtCapture = activeLanguage
        val model = prefs.geminiModel
        val apiKey = prefs.geminiApiKey

        serviceScope.launch {
            bubbleBinding?.tvLiveEnglish?.text = clean
            updateStatus("Translating to ${languageAtCapture.nativeLabel}...")

            val translatedResult = geminiTranslator.translateText(
                englishText = clean,
                targetLanguage = languageAtCapture,
                apiKey = apiKey,
                model = model
            )

            translatedResult.onSuccess { translated ->
                if (translated.isNotEmpty() && isListening) {
                    bubbleBinding?.tvLiveTranslated?.text = translated
                    TranslationStateBus.appendTranscript(
                        english = clean,
                        translated = translated,
                        language = languageAtCapture,
                        sourceMode = activeAudioMode
                    )
                    updateStatus("Speaking ${languageAtCapture.nativeLabel}...")
                    voiceOutput.speak(translated)
                }
            }.onFailure { err ->
                updateStatus("Gemini error: ${err.message ?: "check API key"}")
            }
        }
    }

    private suspend fun handleCapturedAudioChunk(wavBytes: ByteArray) {
        if (!isListening) return

        val languageAtCapture = activeLanguage
        val geminiKey = prefs.geminiApiKey
        val geminiModel = prefs.geminiModel
        val openAiKey = prefs.openAiApiKey

        val useWhisper = prefs.sttEngine == SttEngine.OPENAI_WHISPER && openAiKey.isNotEmpty()

        if (useWhisper) {
            withContext(Dispatchers.Main.immediate) {
                updateStatus("Transcribing chunk with Whisper...")
            }
            val sttResult = whisperClient.transcribeWav(wavBytes, openAiKey)
            sttResult.onSuccess { english ->
                if (english.isNotBlank()) {
                    withContext(Dispatchers.Main.immediate) {
                        handleEnglishTranscript(english)
                    }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main.immediate) {
                    updateStatus("Whisper error: ${err.message ?: "network failed"}")
                }
            }
        } else {
            withContext(Dispatchers.Main.immediate) {
                updateStatus("Transcribing & translating with Gemini...")
            }
            val result = geminiTranslator.transcribeAndTranslateAudio(
                wavBytes = wavBytes,
                targetLanguage = languageAtCapture,
                apiKey = geminiKey,
                model = geminiModel
            )
            result.onSuccess { (english, translated) ->
                if (translated.isNotBlank() && isListening) {
                    withContext(Dispatchers.Main.immediate) {
                        bubbleBinding?.tvLiveEnglish?.text = english.ifBlank { "(Audio chunk)" }
                        bubbleBinding?.tvLiveTranslated?.text = translated
                        TranslationStateBus.appendTranscript(
                            english = english.ifBlank { "(Audio chunk)" },
                            translated = translated,
                            language = languageAtCapture,
                            sourceMode = activeAudioMode
                        )
                        updateStatus("Speaking ${languageAtCapture.nativeLabel}...")
                        voiceOutput.speak(translated)
                    }
                }
            }.onFailure { err ->
                withContext(Dispatchers.Main.immediate) {
                    updateStatus("Gemini error: ${err.message ?: "check API key"}")
                }
            }
        }
    }

    private fun updateStatus(message: String) {
        bubbleBinding?.tvBubbleStatus?.text = message
        TranslationStateBus.update {
            it.copy(
                isListening = isListening,
                activeLanguage = activeLanguage,
                activeAudioMode = activeAudioMode,
                statusMessage = message
            )
        }
    }

    private fun updateBubbleUi() {
        val binding = bubbleBinding ?: return

        binding.collapsedBubble.visibility = if (isCollapsed) View.VISIBLE else View.GONE
        binding.expandedCard.visibility = if (isCollapsed) View.GONE else View.VISIBLE

        val voiceLabel = if (prefs.voicePersona.isMale) "Male" else "Female"
        binding.tvAudioModeTag.text = if (activeAudioMode == AudioSourceMode.INTERNAL_AUDIO) {
            "LIVE • $voiceLabel"
        } else {
            "MIC • $voiceLabel"
        }

        val isHindi = activeLanguage == AppLanguage.HINDI
        binding.btnLangHindi.setBackgroundResource(
            if (isHindi) R.drawable.bg_lang_chip_active else R.drawable.bg_lang_chip_inactive
        )
        binding.btnLangHindi.setTextColor(
            ContextCompat.getColor(this, if (isHindi) R.color.white else R.color.overlay_text_muted)
        )

        binding.btnLangTamil.text = if (!isHindi) {
            "${activeLanguage.nativeLabel} ▼"
        } else {
            "All Languages ▼"
        }
        binding.btnLangTamil.setBackgroundResource(
            if (!isHindi) R.drawable.bg_lang_chip_active else R.drawable.bg_lang_chip_inactive
        )
        binding.btnLangTamil.setTextColor(
            ContextCompat.getColor(this, if (!isHindi) R.color.white else R.color.overlay_text_muted)
        )

        if (isListening) {
            binding.btnToggleStartStop.text = getString(R.string.action_stop)
            binding.btnToggleStartStop.setIconResource(R.drawable.ic_stop)
            binding.btnToggleStartStop.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.danger_crimson))
        } else {
            binding.btnToggleStartStop.text = getString(R.string.action_start)
            binding.btnToggleStartStop.setIconResource(R.drawable.ic_play)
            binding.btnToggleStartStop.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.teal_primary))
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Live Course Translation",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the floating live translator bubble active over all apps."
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingBubbleService::class.java).setAction(ACTION_CLOSE_BUBBLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val status = if (isListening) {
            "Translating live to ${activeLanguage.displayLabel}"
        } else {
            "Floating bubble active (${activeLanguage.displayLabel})"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_translate)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(status)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(R.drawable.ic_close, "Close Bubble", stopIntent)
            .build()
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun releaseMediaProjection() {
        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null
    }

    override fun onDestroy() {
        if (isHeadsetReceiverRegistered) {
            try {
                unregisterReceiver(headsetReceiver)
            } catch (_: Exception) {
            }
            isHeadsetReceiverRegistered = false
        }
        stopCaptureEngines()
        releaseMediaProjection()
        voiceOutput.shutdown()
        bubbleBinding?.root?.let { root ->
            try {
                windowManager.removeView(root)
            } catch (_: Exception) {
            }
        }
        bubbleBinding = null
        TranslationStateBus.update {
            it.copy(
                isBubbleVisible = false,
                isListening = false,
                isSpeakingTts = false,
                statusMessage = "Floating bubble closed"
            )
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_SHOW_BUBBLE = "com.bhashabubble.action.SHOW_BUBBLE"
        const val ACTION_START_TRANSLATION = "com.bhashabubble.action.START_TRANSLATION"
        const val ACTION_STOP_TRANSLATION = "com.bhashabubble.action.STOP_TRANSLATION"
        const val ACTION_SWITCH_LANGUAGE = "com.bhashabubble.action.SWITCH_LANGUAGE"
        const val ACTION_CLOSE_BUBBLE = "com.bhashabubble.action.CLOSE_BUBBLE"

        const val EXTRA_LANGUAGE_CODE = "extra_language_code"
        const val EXTRA_PROJECTION_RESULT_CODE = "extra_projection_result_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"

        private const val CHANNEL_ID = "bhasha_bubble_live_channel"
        private const val NOTIFICATION_ID = 4042
    }
}
