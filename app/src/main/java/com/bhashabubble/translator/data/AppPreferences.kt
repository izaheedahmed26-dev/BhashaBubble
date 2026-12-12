package com.bhashabubble.translator.data

import android.content.Context
import android.content.SharedPreferences

enum class TargetLanguage(
    val code: String,
    val displayLabel: String,
    val nativeLabel: String,
    val localeTag: String
) {
    HINDI(
        code = "hi",
        displayLabel = "Hindi (हिन्दी)",
        nativeLabel = "हिन्दी",
        localeTag = "hi-IN"
    ),
    TAMIL(
        code = "ta",
        displayLabel = "Tamil (தமிழ்)",
        nativeLabel = "தமிழ்",
        localeTag = "ta-IN"
    );

    companion object {
        fun fromCode(code: String?): TargetLanguage {
            return entries.firstOrNull { it.code == code } ?: HINDI
        }
    }
}

enum class AudioSourceMode(val key: String) {
    SPEAKER_MIC("speaker_mic"),
    INTERNAL_AUDIO("internal_audio");

    companion object {
        fun fromKey(key: String?): AudioSourceMode {
            return entries.firstOrNull { it.key == key } ?: SPEAKER_MIC
        }
    }
}

enum class SttEngine(val key: String) {
    ANDROID_SPEECH_RECOGNIZER("android_stt"),
    OPENAI_WHISPER("openai_whisper"),
    GEMINI_DIRECT_AUDIO("gemini_audio");

    companion object {
        fun fromKey(key: String?): SttEngine {
            return entries.firstOrNull { it.key == key } ?: ANDROID_SPEECH_RECOGNIZER
        }
    }
}

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var geminiApiKey: String
        get() = prefs.getString(KEY_GEMINI_API, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_GEMINI_API, value.trim()).apply()

    var geminiModel: String
        get() = prefs.getString(KEY_GEMINI_MODEL, DEFAULT_GEMINI_MODEL)?.trim()
            .takeUnless { it.isNullOrBlank() } ?: DEFAULT_GEMINI_MODEL
        set(value) = prefs.edit().putString(KEY_GEMINI_MODEL, value.trim()).apply()

    var openAiApiKey: String
        get() = prefs.getString(KEY_OPENAI_API, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_OPENAI_API, value.trim()).apply()

    var targetLanguage: TargetLanguage
        get() = TargetLanguage.fromCode(prefs.getString(KEY_LANGUAGE, TargetLanguage.HINDI.code))
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value.code).apply()

    var audioSourceMode: AudioSourceMode
        get() = AudioSourceMode.fromKey(prefs.getString(KEY_AUDIO_SOURCE, AudioSourceMode.SPEAKER_MIC.key))
        set(value) = prefs.edit().putString(KEY_AUDIO_SOURCE, value.key).apply()

    var sttEngine: SttEngine
        get() = SttEngine.fromKey(prefs.getString(KEY_STT_ENGINE, SttEngine.ANDROID_SPEECH_RECOGNIZER.key))
        set(value) = prefs.edit().putString(KEY_STT_ENGINE, value.key).apply()

    var speechRate: Float
        get() = prefs.getFloat(KEY_SPEECH_RATE, 1.10f).coerceIn(0.80f, 1.50f)
        set(value) = prefs.edit().putFloat(KEY_SPEECH_RATE, value.coerceIn(0.80f, 1.50f)).apply()

    var chunkSeconds: Int
        get() = prefs.getInt(KEY_CHUNK_SECONDS, 3).coerceIn(2, 6)
        set(value) = prefs.edit().putInt(KEY_CHUNK_SECONDS, value.coerceIn(2, 6)).apply()

    var echoGuardEnabled: Boolean
        get() = prefs.getBoolean(KEY_ECHO_GUARD, true)
        set(value) = prefs.edit().putBoolean(KEY_ECHO_GUARD, value).apply()

    var bubbleX: Int
        get() = prefs.getInt(KEY_BUBBLE_X, 24)
        set(value) = prefs.edit().putInt(KEY_BUBBLE_X, value).apply()

    var bubbleY: Int
        get() = prefs.getInt(KEY_BUBBLE_Y, 240)
        set(value) = prefs.edit().putInt(KEY_BUBBLE_Y, value).apply()

    companion object {
        private const val PREFS_NAME = "bhasha_bubble_prefs"
        private const val KEY_GEMINI_API = "gemini_api_key"
        private const val KEY_GEMINI_MODEL = "gemini_model"
        private const val KEY_OPENAI_API = "openai_api_key"
        private const val KEY_LANGUAGE = "target_language"
        private const val KEY_AUDIO_SOURCE = "audio_source_mode"
        private const val KEY_STT_ENGINE = "stt_engine"
        private const val KEY_SPEECH_RATE = "speech_rate"
        private const val KEY_CHUNK_SECONDS = "chunk_seconds"
        private const val KEY_ECHO_GUARD = "echo_guard_enabled"
        private const val KEY_BUBBLE_X = "bubble_x"
        private const val KEY_BUBBLE_Y = "bubble_y"

        const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
    }
}
