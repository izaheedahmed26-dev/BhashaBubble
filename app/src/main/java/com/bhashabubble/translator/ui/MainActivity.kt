package com.bhashabubble.translator.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bhashabubble.translator.R
import com.bhashabubble.translator.data.AppPreferences
import com.bhashabubble.translator.data.AudioSourceMode
import com.bhashabubble.translator.data.TargetLanguage
import com.bhashabubble.translator.data.TranslationStateBus
import com.bhashabubble.translator.databinding.ActivityMainBinding
import com.bhashabubble.translator.service.FloatingBubbleService
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPreferences
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshChecklist()
        }

    private val runtimePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshChecklist()
        }

    private val mediaProjectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                launchBubbleService(
                    action = FloatingBubbleService.ACTION_SHOW_BUBBLE,
                    projectionResultCode = result.resultCode,
                    projectionData = result.data
                )
            } else {
                prefs.audioSourceMode = AudioSourceMode.SPEAKER_MIC
                binding.switchInternalAudio.isChecked = false
                Toast.makeText(
                    this,
                    "Internal audio permission declined — using Speaker/Mic mode.",
                    Toast.LENGTH_SHORT
                ).show()
                launchBubbleService(action = FloatingBubbleService.ACTION_SHOW_BUBBLE)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPreferences(this)
        setupControls()
        observeLiveState()
    }

    override fun onResume() {
        super.onResume()
        refreshChecklist()
        updateLanguageSelection(prefs.targetLanguage)
        binding.switchInternalAudio.isChecked = prefs.audioSourceMode == AudioSourceMode.INTERNAL_AUDIO
        updateAudioModeHint(binding.switchInternalAudio.isChecked)
    }

    private fun setupControls() {
        binding.btnOpenSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnConfigureKey.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
        }

        binding.btnGrantMic.setOnClickListener {
            val permissions = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }.toTypedArray()
            runtimePermissionLauncher.launch(permissions)
        }

        binding.btnSelectHindi.setOnClickListener {
            selectLanguage(TargetLanguage.HINDI)
        }

        binding.btnSelectTamil.setOnClickListener {
            selectLanguage(TargetLanguage.TAMIL)
        }

        binding.switchInternalAudio.setOnCheckedChangeListener { _, isChecked ->
            prefs.audioSourceMode = if (isChecked) {
                AudioSourceMode.INTERNAL_AUDIO
            } else {
                AudioSourceMode.SPEAKER_MIC
            }
            updateAudioModeHint(isChecked)
        }

        binding.btnLaunchBubble.setOnClickListener {
            handleLaunchBubbleClick()
        }

        binding.btnStopBubble.setOnClickListener {
            val intent = Intent(this, FloatingBubbleService::class.java).apply {
                action = FloatingBubbleService.ACTION_CLOSE_BUBBLE
            }
            startService(intent)
        }

        binding.btnClearFeed.setOnClickListener {
            TranslationStateBus.clearHistory()
        }
    }

    private fun selectLanguage(language: TargetLanguage) {
        prefs.targetLanguage = language
        updateLanguageSelection(language)

        if (TranslationStateBus.state.value.isBubbleVisible) {
            val intent = Intent(this, FloatingBubbleService::class.java).apply {
                action = FloatingBubbleService.ACTION_SWITCH_LANGUAGE
                putExtra(FloatingBubbleService.EXTRA_LANGUAGE_CODE, language.code)
            }
            startService(intent)
        }
    }

    private fun handleLaunchBubbleClick() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Grant 'Display over other apps' permission first.", Toast.LENGTH_SHORT).show()
            binding.btnGrantOverlay.performClick()
            return
        }

        if (!hasMicPermission()) {
            Toast.makeText(this, "Grant Microphone permission first.", Toast.LENGTH_SHORT).show()
            binding.btnGrantMic.performClick()
            return
        }

        if (prefs.geminiApiKey.isEmpty()) {
            Toast.makeText(this, "Paste your free Gemini API key in Settings.", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }

        if (prefs.audioSourceMode == AudioSourceMode.INTERNAL_AUDIO) {
            val projectionManager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
        } else {
            launchBubbleService(action = FloatingBubbleService.ACTION_SHOW_BUBBLE)
        }
    }

    private fun launchBubbleService(
        action: String,
        projectionResultCode: Int = Activity.RESULT_CANCELED,
        projectionData: Intent? = null
    ) {
        val serviceIntent = Intent(this, FloatingBubbleService::class.java).apply {
            this.action = action
            if (projectionResultCode == Activity.RESULT_OK && projectionData != null) {
                putExtra(FloatingBubbleService.EXTRA_PROJECTION_RESULT_CODE, projectionResultCode)
                putExtra(FloatingBubbleService.EXTRA_PROJECTION_DATA, projectionData)
            }
        }
        ContextCompat.startForegroundService(this, serviceIntent)
    }

    private fun observeLiveState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TranslationStateBus.state.collect { uiState ->
                    binding.tvLiveStatus.text = uiState.statusMessage
                    binding.btnStopBubble.isEnabled = uiState.isBubbleVisible
                    updateLanguageSelection(uiState.activeLanguage)

                    if (uiState.history.isEmpty()) {
                        binding.tvRecentFeed.text = getString(R.string.empty_transcript_feed)
                    } else {
                        val formatted = uiState.history.joinToString("\n\n") { item ->
                            val time = timeFormat.format(Date(item.timestampMs))
                            "[$time · ${item.language.nativeLabel}]\nEN: ${item.englishText}\n→ ${item.translatedText}"
                        }
                        binding.tvRecentFeed.text = formatted
                    }
                }
            }
        }
    }

    private fun refreshChecklist() {
        val overlayGranted = Settings.canDrawOverlays(this)
        binding.tvOverlayPermStatus.text = if (overlayGranted) {
            getString(R.string.status_granted)
        } else {
            getString(R.string.status_required)
        }
        binding.tvOverlayPermStatus.setTextColor(
            ContextCompat.getColor(this, if (overlayGranted) R.color.status_ok else R.color.status_warn)
        )
        binding.btnGrantOverlay.isEnabled = !overlayGranted

        val micGranted = hasMicPermission()
        binding.tvMicPermStatus.text = if (micGranted) {
            getString(R.string.status_granted)
        } else {
            getString(R.string.status_required)
        }
        binding.tvMicPermStatus.setTextColor(
            ContextCompat.getColor(this, if (micGranted) R.color.status_ok else R.color.status_warn)
        )
        binding.btnGrantMic.isEnabled = !micGranted

        val hasKey = prefs.geminiApiKey.isNotEmpty()
        binding.tvApiKeyStatus.text = if (hasKey) {
            getString(R.string.status_configured)
        } else {
            getString(R.string.status_missing_key)
        }
        binding.tvApiKeyStatus.setTextColor(
            ContextCompat.getColor(this, if (hasKey) R.color.status_ok else R.color.status_warn)
        )
    }

    private fun updateLanguageSelection(language: TargetLanguage) {
        val isHindi = language == TargetLanguage.HINDI
        binding.btnSelectHindi.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (isHindi) R.color.teal_primary else R.color.surface_subtle)
        )
        binding.btnSelectHindi.setTextColor(
            ContextCompat.getColor(this, if (isHindi) R.color.white else R.color.ink_primary)
        )

        binding.btnSelectTamil.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (!isHindi) R.color.teal_primary else R.color.surface_subtle)
        )
        binding.btnSelectTamil.setTextColor(
            ContextCompat.getColor(this, if (!isHindi) R.color.white else R.color.ink_primary)
        )
    }

    private fun updateAudioModeHint(internalEnabled: Boolean) {
        binding.tvAudioModeHint.text = if (internalEnabled) {
            getString(R.string.hint_internal_audio_on)
        } else {
            getString(R.string.hint_speaker_mic_default)
        }
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }
}
