package com.bhashabubble.translator.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.bhashabubble.translator.R
import com.bhashabubble.translator.api.GeminiTranslator
import com.bhashabubble.translator.data.AppPreferences
import com.bhashabubble.translator.data.SttEngine
import com.bhashabubble.translator.databinding.ActivitySettingsBinding
import com.bhashabubble.translator.tts.VoiceOutputManager
import kotlinx.coroutines.launch
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: AppPreferences
    private val geminiTranslator = GeminiTranslator()
    private var previewVoice: VoiceOutputManager? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPreferences(this)
        previewVoice = VoiceOutputManager(this) { }

        binding.toolbarSettings.setNavigationOnClickListener { finish() }
        loadSavedValues()
        setupListeners()
    }

    private fun loadSavedValues() {
        binding.etGeminiApiKey.setText(prefs.geminiApiKey)
        binding.etGeminiModel.setText(prefs.geminiModel)
        binding.etOpenAiApiKey.setText(prefs.openAiApiKey)

        when (prefs.sttEngine) {
            SttEngine.ANDROID_SPEECH_RECOGNIZER -> binding.rbAndroidStt.isChecked = true
            SttEngine.OPENAI_WHISPER -> binding.rbOpenAiWhisper.isChecked = true
            SttEngine.GEMINI_DIRECT_AUDIO -> binding.rbGeminiAudio.isChecked = true
        }

        binding.sliderSpeechRate.value = prefs.speechRate
        binding.tvSpeechRateValue.text = String.format(Locale.US, "%.2fx", prefs.speechRate)

        binding.sliderChunkSeconds.value = prefs.chunkSeconds.toFloat()
        binding.tvChunkSecondsValue.text = getString(R.string.chunk_seconds_format, prefs.chunkSeconds)

        binding.switchEchoGuard.isChecked = prefs.echoGuardEnabled
    }

    private fun setupListeners() {
        binding.btnModelFlash.setOnClickListener {
            binding.etGeminiModel.setText("gemini-2.5-flash")
        }
        binding.btnModelFlashLite.setOnClickListener {
            binding.etGeminiModel.setText("gemini-2.5-flash-lite")
        }
        binding.btnModelHydrogen.setOnClickListener {
            binding.etGeminiModel.setText("gemini-4-hydrogen")
        }

        binding.sliderSpeechRate.addOnChangeListener { _, value, _ ->
            binding.tvSpeechRateValue.text = String.format(Locale.US, "%.2fx", value)
        }

        binding.sliderChunkSeconds.addOnChangeListener { _, value, _ ->
            binding.tvChunkSecondsValue.text = getString(R.string.chunk_seconds_format, value.toInt())
        }

        binding.btnSaveSettings.setOnClickListener {
            saveValues()
            Toast.makeText(this, "Settings saved.", Toast.LENGTH_SHORT).show()
            finish()
        }

        binding.btnTestTranslation.setOnClickListener {
            saveValues()
            runLiveApiAndTtsTest()
        }
    }

    private fun saveValues() {
        prefs.geminiApiKey = binding.etGeminiApiKey.text?.toString().orEmpty()
        prefs.geminiModel = binding.etGeminiModel.text?.toString().orEmpty()
            .ifBlank { AppPreferences.DEFAULT_GEMINI_MODEL }
        prefs.openAiApiKey = binding.etOpenAiApiKey.text?.toString().orEmpty()

        prefs.sttEngine = when (binding.rgSttEngine.checkedRadioButtonId) {
            R.id.rbOpenAiWhisper -> SttEngine.OPENAI_WHISPER
            R.id.rbGeminiAudio -> SttEngine.GEMINI_DIRECT_AUDIO
            else -> SttEngine.ANDROID_SPEECH_RECOGNIZER
        }

        prefs.speechRate = binding.sliderSpeechRate.value
        prefs.chunkSeconds = binding.sliderChunkSeconds.value.toInt()
        prefs.echoGuardEnabled = binding.switchEchoGuard.isChecked
    }

    private fun runLiveApiAndTtsTest() {
        val key = prefs.geminiApiKey
        if (key.isEmpty()) {
            binding.tvTestResult.text = getString(R.string.error_paste_gemini_key)
            return
        }

        val target = prefs.targetLanguage
        val sampleEnglish = "A Firewall monitors network traffic and blocks Malware and Phishing attacks."
        binding.tvTestResult.text = getString(R.string.testing_gemini_status, target.displayLabel)
        binding.btnTestTranslation.isEnabled = false

        lifecycleScope.launch {
            val result = geminiTranslator.translateText(
                englishText = sampleEnglish,
                targetLanguage = target,
                apiKey = key,
                model = prefs.geminiModel
            )
            binding.btnTestTranslation.isEnabled = true

            result.onSuccess { translated ->
                binding.tvTestResult.text = getString(R.string.test_success_format, target.nativeLabel, translated)
                previewVoice?.setLanguage(target)
                previewVoice?.setSpeechRate(prefs.speechRate)
                previewVoice?.speak(translated)
            }.onFailure { err ->
                binding.tvTestResult.text = getString(R.string.test_failed_format, err.message ?: "Unknown error")
            }
        }
    }

    override fun onDestroy() {
        previewVoice?.shutdown()
        previewVoice = null
        super.onDestroy()
    }
}
