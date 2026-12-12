package com.bhashabubble.translator.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.bhashabubble.translator.data.TargetLanguage
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class VoiceOutputManager(
    context: Context,
    private val onSpeakingStateChanged: (Boolean) -> Unit
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var tts: TextToSpeech? = TextToSpeech(appContext, this)
    private var isInitialized = false
    private var activeLanguage: TargetLanguage = TargetLanguage.HINDI
    private var speechRate: Float = 1.1f
    private val pendingCount = AtomicInteger(0)

    private val audioFocusRequest: AudioFocusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setAcceptsDelayedFocusGain(false)
        .setOnAudioFocusChangeListener { }
        .build()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isInitialized = true
            applyLanguage(activeLanguage)
            tts?.setSpeechRate(speechRate)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    onSpeakingStateChanged(true)
                }

                override fun onDone(utteranceId: String?) {
                    if (pendingCount.decrementAndGet() <= 0) {
                        pendingCount.set(0)
                        abandonFocus()
                        onSpeakingStateChanged(false)
                    }
                }

                @Deprecated("Deprecated in Android SDK")
                override fun onError(utteranceId: String?) {
                    handleUtteranceFailure()
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    handleUtteranceFailure()
                }
            })
        } else {
            Log.e(TAG, "TextToSpeech initialization failed with status=$status")
        }
    }

    private fun handleUtteranceFailure() {
        if (pendingCount.decrementAndGet() <= 0) {
            pendingCount.set(0)
            abandonFocus()
            onSpeakingStateChanged(false)
        }
    }

    fun setLanguage(language: TargetLanguage) {
        activeLanguage = language
        if (isInitialized) {
            applyLanguage(language)
        }
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.75f, 1.5f)
        if (isInitialized) {
            tts?.setSpeechRate(speechRate)
        }
    }

    fun speak(text: String) {
        val clean = text.trim()
        if (!isInitialized || clean.isEmpty()) return

        // Keep translation real-time: flush stale utterances if more than 2 are already queued
        val queueMode = if (pendingCount.get() >= MAX_QUEUED_UTTERANCES) {
            pendingCount.set(1)
            TextToSpeech.QUEUE_FLUSH
        } else {
            pendingCount.incrementAndGet()
            TextToSpeech.QUEUE_ADD
        }

        requestFocus()
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        tts?.speak(clean, queueMode, params, UUID.randomUUID().toString())
    }

    fun stopSpeaking() {
        pendingCount.set(0)
        tts?.stop()
        abandonFocus()
        onSpeakingStateChanged(false)
    }

    fun shutdown() {
        stopSpeaking()
        tts?.shutdown()
        tts = null
        isInitialized = false
    }

    private fun applyLanguage(language: TargetLanguage) {
        val locale = Locale.forLanguageTag(language.localeTag)
        val result = tts?.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            Log.w(TAG, "Locale ${language.localeTag} voice pack may need download in Android TTS settings.")
        }
    }

    private fun requestFocus() {
        try {
            audioManager.requestAudioFocus(audioFocusRequest)
        } catch (_: Exception) {
        }
    }

    private fun abandonFocus() {
        try {
            audioManager.abandonAudioFocusRequest(audioFocusRequest)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "VoiceOutputManager"
        private const val MAX_QUEUED_UTTERANCES = 2
    }
}
