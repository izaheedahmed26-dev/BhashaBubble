package com.bhashabubble.translator.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Continuous English SpeechRecognizer running on the main Looper with a 3-second
 * rolling partial-chunk committer so continuous course lectures translate smoothly
 * without waiting for long pauses.
 */
class LiveSpeechRecognizer(
    private val context: Context,
    private val chunkIntervalMs: () -> Long,
    private val onEnglishChunk: (String) -> Unit,
    private val onStatusUpdate: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null

    private var isActive = false
    private var isPausedForTts = false
    private var consecutiveErrors = 0

    private var latestPartialText = ""
    private var emittedWordCount = 0

    private val rollingChunkRunnable = object : Runnable {
        override fun run() {
            if (!isActive || isPausedForTts) return
            flushNewPartialWords()
            mainHandler.postDelayed(this, chunkIntervalMs().coerceIn(2000L, 6000L))
        }
    }

    private val restartRunnable = Runnable {
        if (isActive && !isPausedForTts) {
            beginListeningSession()
        }
    }

    fun start() {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onStatusUpdate("SpeechRecognizer unavailable on this device. Switch to Whisper or Gemini Audio in Settings.")
                return@post
            }
            isActive = true
            isPausedForTts = false
            consecutiveErrors = 0
            latestPartialText = ""
            emittedWordCount = 0
            beginListeningSession()
        }
    }

    fun pauseForTts() {
        mainHandler.post {
            if (!isActive || isPausedForTts) return@post
            isPausedForTts = true
            mainHandler.removeCallbacks(rollingChunkRunnable)
            mainHandler.removeCallbacks(restartRunnable)
            try {
                speechRecognizer?.cancel()
            } catch (_: Exception) {
            }
        }
    }

    fun resumeAfterTts() {
        mainHandler.post {
            if (!isActive || !isPausedForTts) return@post
            isPausedForTts = false
            mainHandler.removeCallbacks(restartRunnable)
            // Brief 220ms room-reverb decay guard before re-opening microphone
            mainHandler.postDelayed(restartRunnable, 220L)
        }
    }

    fun stop() {
        mainHandler.post {
            isActive = false
            isPausedForTts = false
            mainHandler.removeCallbacks(rollingChunkRunnable)
            mainHandler.removeCallbacks(restartRunnable)
            destroyRecognizer()
        }
    }

    private fun beginListeningSession() {
        if (!isActive || isPausedForTts) return

        destroyRecognizer()
        latestPartialText = ""
        emittedWordCount = 0

        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer.setRecognitionListener(listener)
        speechRecognizer = recognizer

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-US")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 2500L)
        }

        try {
            recognizer.startListening(intent)
            mainHandler.removeCallbacks(rollingChunkRunnable)
            mainHandler.postDelayed(rollingChunkRunnable, chunkIntervalMs().coerceIn(2000L, 6000L))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start SpeechRecognizer", e)
            scheduleRestart(700L)
        }
    }

    private fun flushNewPartialWords() {
        val words = latestPartialText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size - emittedWordCount >= 4) {
            val newSegment = words.subList(emittedWordCount, words.size).joinToString(" ").trim()
            emittedWordCount = words.size
            if (newSegment.length >= 4) {
                onEnglishChunk(newSegment)
            }
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        mainHandler.removeCallbacks(rollingChunkRunnable)
        mainHandler.removeCallbacks(restartRunnable)
        if (isActive && !isPausedForTts) {
            mainHandler.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun destroyRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            consecutiveErrors = 0
            onStatusUpdate("Listening to English speaker audio...")
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (text.isNotEmpty()) {
                latestPartialText = text
            }
        }

        override fun onResults(results: Bundle?) {
            mainHandler.removeCallbacks(rollingChunkRunnable)
            val finalText = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()

            if (finalText.isNotEmpty()) {
                val words = finalText.split(Regex("\\s+")).filter { it.isNotBlank() }
                val remaining = if (emittedWordCount < words.size) {
                    words.subList(emittedWordCount, words.size).joinToString(" ").trim()
                } else {
                    ""
                }
                if (remaining.length >= 2) {
                    onEnglishChunk(remaining)
                }
            }
            scheduleRestart(200L)
        }

        override fun onError(error: Int) {
            mainHandler.removeCallbacks(rollingChunkRunnable)
            if (!isActive || isPausedForTts) return

            consecutiveErrors++
            val backoff = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 250L
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 600L
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    onStatusUpdate("Microphone permission denied.")
                    return
                }
                else -> (350L * consecutiveErrors.coerceAtMost(4))
            }
            scheduleRestart(backoff)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        private const val TAG = "LiveSpeechRecognizer"
    }
}
