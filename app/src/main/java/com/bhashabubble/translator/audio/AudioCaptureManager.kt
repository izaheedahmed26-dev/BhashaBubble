package com.bhashabubble.translator.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.util.Log
import androidx.core.content.ContextCompat
import com.bhashabubble.translator.data.AudioSourceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

class AudioCaptureManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onAudioChunkReady: suspend (ByteArray) -> Unit,
    private val onLivePcmFrameReady: ((ByteArray) -> Unit)? = null,
    private val onDrmBlockedFallback: () -> Unit,
    private val onError: (String) -> Unit
) {
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var gainControl: AutomaticGainControl? = null
    private var captureJob: Job? = null

    private val isMutedForTts = AtomicBoolean(false)
    private val isRunning = AtomicBoolean(false)

    fun setMutedForTts(muted: Boolean) {
        isMutedForTts.set(muted)
    }

    fun start(
        mode: AudioSourceMode,
        chunkSeconds: Int,
        mediaProjection: MediaProjection? = null,
        liveStreamMode: Boolean = false
    ) {
        stop()

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onError("Microphone permission is required for audio capture.")
            return
        }

        val minBufBytes = AudioRecord.getMinBufferSize(
            WavEncoder.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val record = when {
            mode == AudioSourceMode.INTERNAL_AUDIO && mediaProjection != null -> {
                createInternalAudioRecord(mediaProjection, minBufBytes)
                    ?: run {
                        onDrmBlockedFallback()
                        createSpeakerMicAudioRecord(minBufBytes)
                    }
            }
            else -> createSpeakerMicAudioRecord(minBufBytes)
        }

        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            record?.release()
            onError("Could not initialize AudioRecord hardware.")
            return
        }

        audioRecord = record
        if (mode == AudioSourceMode.SPEAKER_MIC) {
            attachVoiceEnhancements(record.audioSessionId)
        }

        isRunning.set(true)
        try {
            record.startRecording()
        } catch (e: IllegalStateException) {
            stop()
            onError("Failed to start audio recording: ${e.message}")
            return
        }

        val samplesPerChunk = WavEncoder.SAMPLE_RATE * chunkSeconds.coerceIn(2, 6)
        captureJob = scope.launch(Dispatchers.IO) {
            val chunkBuffer = ShortArray(samplesPerChunk)
            // 1600 samples at 16kHz = 100ms ultra-low-latency live frames
            val readFrame = ShortArray(if (liveStreamMode) 1600 else 1024)
            var filled = 0
            var consecutiveZeroChunks = 0
            var consecutiveZeroLiveFrames = 0

            while (isActive && isRunning.get()) {
                val count = record.read(readFrame, 0, readFrame.size)
                if (count <= 0) continue

                if (isMutedForTts.get()) {
                    filled = 0
                    continue
                }

                if (liveStreamMode) {
                    val isZero = WavEncoder.isCompletelySilent(readFrame, count)
                    if (mode == AudioSourceMode.INTERNAL_AUDIO && isZero) {
                        consecutiveZeroLiveFrames++
                        if (consecutiveZeroLiveFrames >= 40) {
                            Log.w(TAG, "Internal audio DRM blocked in live mode; falling back to Speaker/Mic.")
                            onDrmBlockedFallback()
                            break
                        }
                    } else {
                        consecutiveZeroLiveFrames = 0
                    }

                    val pcmBytes = shortsToLittleEndianBytes(readFrame, count)
                    onLivePcmFrameReady?.invoke(pcmBytes)
                    continue
                }

                val remaining = samplesPerChunk - filled
                val toCopy = count.coerceAtMost(remaining)
                System.arraycopy(readFrame, 0, chunkBuffer, filled, toCopy)
                filled += toCopy

                if (filled >= samplesPerChunk) {
                    val isZero = WavEncoder.isCompletelySilent(chunkBuffer, filled)
                    val rms = WavEncoder.calculateRms(chunkBuffer, filled)

                    if (mode == AudioSourceMode.INTERNAL_AUDIO && isZero) {
                        consecutiveZeroChunks++
                        if (consecutiveZeroChunks >= 2) {
                            Log.w(TAG, "Internal audio returned silent DRM frames; falling back to Speaker/Mic.")
                            onDrmBlockedFallback()
                            break
                        }
                    } else {
                        consecutiveZeroChunks = 0
                    }

                    if (rms >= SPEECH_RMS_THRESHOLD) {
                        val wavBytes = WavEncoder.pcmToWav(chunkBuffer, filled)
                        onAudioChunkReady(wavBytes)
                    }
                    filled = 0
                }
            }
        }
    }

    private fun shortsToLittleEndianBytes(samples: ShortArray, count: Int): ByteArray {
        val byteBuffer = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            byteBuffer.putShort(samples[i])
        }
        return byteBuffer.array()
    }

    @SuppressLint("MissingPermission")
    private fun createSpeakerMicAudioRecord(minBufBytes: Int): AudioRecord? {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(WavEncoder.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        val voiceComm = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBufBytes * 2)
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "VOICE_COMMUNICATION unavailable, falling back to MIC", e)
            null
        }

        if (voiceComm != null && voiceComm.state == AudioRecord.STATE_INITIALIZED) {
            return voiceComm
        }
        voiceComm?.release()

        return try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBufBytes * 2)
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "MIC AudioRecord init failed", e)
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun createInternalAudioRecord(
        mediaProjection: MediaProjection,
        minBufBytes: Int
    ): AudioRecord? {
        return try {
            val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(WavEncoder.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBufBytes * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "Internal AudioPlaybackCapture init failed", e)
            null
        }
    }

    private fun attachVoiceEnhancements(audioSessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply {
                enabled = true
            }
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply {
                enabled = true
            }
        }
        if (AutomaticGainControl.isAvailable()) {
            gainControl = AutomaticGainControl.create(audioSessionId)?.apply {
                enabled = true
            }
        }
    }

    fun stop() {
        isRunning.set(false)
        captureJob?.cancel()
        captureJob = null

        try {
            echoCanceler?.release()
            noiseSuppressor?.release()
            gainControl?.release()
        } catch (_: Exception) {
        }
        echoCanceler = null
        noiseSuppressor = null
        gainControl = null

        try {
            audioRecord?.let { rec ->
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
                rec.release()
            }
        } catch (_: Exception) {
        }
        audioRecord = null
    }

    companion object {
        private const val TAG = "AudioCaptureManager"
        private const val SPEECH_RMS_THRESHOLD = 320.0
    }
}
