package com.bhashabubble.translator.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.lifecycle.lifecycleScope
import com.bhashabubble.translator.R
import com.bhashabubble.translator.api.GeminiTranslator
import com.bhashabubble.translator.data.AppLanguage
import com.bhashabubble.translator.data.AppPreferences
import com.bhashabubble.translator.data.SttEngine
import com.bhashabubble.translator.data.VoicePersona
import com.bhashabubble.translator.databinding.ActivitySettingsBinding
import com.bhashabubble.translator.tts.VoiceOutputManager
import kotlinx.coroutines.launch
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: AppPreferences
    private val geminiTranslator = GeminiTranslator()
    private var previewVoice: VoiceOutputManager? = null

    private var switchLiveStream: SwitchCompat? = null
    private var switchHeadphoneAuto: SwitchCompat? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPreferences(this)
        previewVoice = VoiceOutputManager(this) { }

        binding.toolbarSettings.setNavigationOnClickListener { finish() }
        injectLiveStreamAndVoiceCard()
        loadSavedValues()
        setupListeners()
    }

    private fun injectLiveStreamAndVoiceCard() {
        val anchorParent = binding.etGeminiApiKey.parent as? ViewGroup ?: return
        var container: LinearLayout? = null
        var current: View? = anchorParent
        while (current != null) {
            if (current is LinearLayout && current.orientation == LinearLayout.VERTICAL && current.childCount >= 3) {
                container = current
                break
            }
            current = current.parent as? View
        }
        val targetContainer = container ?: return

        val dp = resources.displayMetrics.density
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#16212E"))
                cornerRadius = 16 * dp
                setStroke((1 * dp).toInt(), Color.parseColor("#2A3B4D"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * dp).toInt()
            }
        }

        val header = TextView(this).apply {
            text = "Real-Time Live Stream & Voice Controls"
            setTextColor(Color.parseColor("#4FD1C5"))
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
        }
        card.addView(header)

        // 1. Live Stream Engine Switch
        val liveSwitch = SwitchCompat(this).apply {
            text = "Continuous Real-Time Live Stream (No Pauses)"
            setTextColor(Color.WHITE)
            isChecked = prefs.sttEngine == SttEngine.GEMINI_LIVE_STREAM
            setPadding(0, (10 * dp).toInt(), 0, (6 * dp).toInt())
        }
        switchLiveStream = liveSwitch
        card.addView(liveSwitch)

        // 2. Headphone Auto-Translate Switch
        val headphoneSwitch = SwitchCompat(this).apply {
            text = "Auto-Start Translation on Headphone / Bluetooth"
            setTextColor(Color.WHITE)
            isChecked = prefs.autoHeadphoneTranslate
            setPadding(0, (6 * dp).toInt(), 0, (10 * dp).toInt())
        }
        switchHeadphoneAuto = headphoneSwitch
        card.addView(headphoneSwitch)

        // 3. Input Language Selector
        card.addView(makeLabel("Input Language (Speaker)", dp))
        val allSources = AppLanguage.entries
        val sourceSpinner = Spinner(this).apply {
            adapter = createWhiteTextAdapter(allSources.map { it.displayLabel })
            setSelection(allSources.indexOf(prefs.sourceLanguage).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    prefs.sourceLanguage = allSources[pos]
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        card.addView(sourceSpinner)

        // 4. Output Language Selector
        card.addView(makeLabel("Output Language (All Languages)", dp))
        val allTargets = AppLanguage.targetLanguages()
        val targetSpinner = Spinner(this).apply {
            adapter = createWhiteTextAdapter(allTargets.map { it.displayLabel })
            setSelection(allTargets.indexOf(prefs.targetLanguage).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    prefs.targetLanguage = allTargets[pos]
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        card.addView(targetSpinner)

        // 5. Male / Female Voice Changer Selector
        card.addView(makeLabel("Voice Changer (Male / Female)", dp))
        val voices = VoicePersona.entries
        val voiceSpinner = Spinner(this).apply {
            adapter = createWhiteTextAdapter(voices.map { it.displayLabel })
            setSelection(voices.indexOf(prefs.voicePersona).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    prefs.voicePersona = voices[pos]
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        card.addView(voiceSpinner)

        targetContainer.addView(card, 0)
    }

    private fun makeLabel(title: String, dp: Float): TextView {
        return TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#B0BEC5"))
            textSize = 12f
            setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
        }
    }

    private fun createWhiteTextAdapter(items: List<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent)
                (view as? TextView)?.setTextColor(Color.WHITE)
                return view
            }
        }
    }

    private fun loadSavedValues() {
        binding.etGeminiApiKey.setText(prefs.geminiApiKey)
        binding.etGeminiModel.setText(prefs.geminiModel)
        binding.etOpenAiApiKey.setText(prefs.openAiApiKey)

        when (prefs.sttEngine) {
            SttEngine.GEMINI_LIVE_STREAM -> binding.rbGeminiAudio.isChecked = true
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

        prefs.autoHeadphoneTranslate = switchHeadphoneAuto?.isChecked ?: true

        prefs.sttEngine = if (switchLiveStream?.isChecked == true) {
            SttEngine.GEMINI_LIVE_STREAM
        } else {
            when (binding.rgSttEngine.checkedRadioButtonId) {
                R.id.rbOpenAiWhisper -> SttEngine.OPENAI_WHISPER
                R.id.rbGeminiAudio -> SttEngine.GEMINI_DIRECT_AUDIO
                else -> SttEngine.ANDROID_SPEECH_RECOGNIZER
            }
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
