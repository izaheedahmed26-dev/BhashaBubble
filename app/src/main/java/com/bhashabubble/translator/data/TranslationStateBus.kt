package com.bhashabubble.translator.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class TranscriptEntry(
    val id: Long,
    val timestampMs: Long,
    val englishText: String,
    val translatedText: String,
    val language: TargetLanguage,
    val sourceMode: AudioSourceMode
)

data class TranslatorUiState(
    val isBubbleVisible: Boolean = false,
    val isListening: Boolean = false,
    val isSpeakingTts: Boolean = false,
    val activeLanguage: TargetLanguage = TargetLanguage.HINDI,
    val activeAudioMode: AudioSourceMode = AudioSourceMode.SPEAKER_MIC,
    val statusMessage: String = "Ready to launch floating translator",
    val lastEnglish: String = "",
    val lastTranslated: String = "",
    val history: List<TranscriptEntry> = emptyList()
)

object TranslationStateBus {

    private val _state = MutableStateFlow(TranslatorUiState())
    val state: StateFlow<TranslatorUiState> = _state.asStateFlow()

    fun update(transform: (TranslatorUiState) -> TranslatorUiState) {
        _state.update(transform)
    }

    fun appendTranscript(
        english: String,
        translated: String,
        language: TargetLanguage,
        sourceMode: AudioSourceMode
    ) {
        val entry = TranscriptEntry(
            id = System.nanoTime(),
            timestampMs = System.currentTimeMillis(),
            englishText = english,
            translatedText = translated,
            language = language,
            sourceMode = sourceMode
        )
        _state.update { current ->
            current.copy(
                lastEnglish = english,
                lastTranslated = translated,
                history = (listOf(entry) + current.history).take(40)
            )
        }
    }

    fun clearHistory() {
        _state.update { it.copy(history = emptyList(), lastEnglish = "", lastTranslated = "") }
    }
}
