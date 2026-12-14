package com.bhashabubble.translator.api

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import com.bhashabubble.translator.data.AppLanguage
import com.bhashabubble.translator.data.VoicePersona
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class GeminiLiveClient(
    private val onTranscriptUpdate: (String) -> Unit,
    private val onStatusChange: (String) -> Unit,
    private val onPlaybackStateChanged: (Boolean) -> Unit,
    private val onError: (String) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var audioTrack: AudioTrack? = null
    @Volatile private var isConnected = false
    @Volatile private var isSetupComplete = false

    fun connect(
        apiKey: String,
        sourceLanguage: AppLanguage,
        targetLanguage: AppLanguage,
        voicePersona: VoicePersona
    ) {
        disconnect()

        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            onError("Gemini API key missing")
            return
        }

        initAudioTrack()
        onStatusChange("Connecting live stream...")

        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$cleanKey"
        val request = Request.Builder().url(url).build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                isConnected = true
                onStatusChange("Socket open, configuring...")
                sendSetupMessage(ws, sourceLanguage, targetLanguage, voicePersona)
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleServerMessage(text)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                isConnected = false
                isSetupComplete = false
                onPlaybackStateChanged(false)
                val detail = response?.message?.takeIf { it.isNotBlank() } ?: t.message ?: "Live stream disconnected"
                onError("Socket fail: $detail")
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                isConnected = false
                isSetupComplete = false
                onPlaybackStateChanged(false)
                if (code != 1000) {
                    onError("Closed ($code): ${reason.ifBlank { "Rejected by server" }}")
                } else {
                    onStatusChange("Live stream stopped")
                }
            }
        })
    }

    private fun sendSetupMessage(
        ws: WebSocket,
        sourceLanguage: AppLanguage,
        targetLanguage: AppLanguage,
        voicePersona: VoicePersona
    ) {
        val sourceRule = if (sourceLanguage == AppLanguage.AUTO) {
            "Automatically detect the incoming spoken language (English, Hindi, Tamil, Urdu, Marathi, Kannada, or Korean)."
        } else {
            "The incoming speech is in ${sourceLanguage.englishName}."
        }

        val systemPrompt = """
            You are BhashaBubble, a continuous real-time simultaneous voice interpreter.
            $sourceRule
            Translate everything you hear continuously and immediately into natural, clear spoken ${targetLanguage.englishName}.
            Rules:
            - Speak ONLY the translated ${targetLanguage.englishName} audio. Never add greetings, explanations, or filler words.
            - Keep pace with the speaker continuously without waiting for long pauses.
            - Preserve technical terms, brand names, and proper nouns naturally.
            - If there is silence or background noise without speech, stay silent.
        """.trimIndent()

        val setupJson = JSONObject().apply {
            put("setup", JSONObject().apply {
                put("model", "models/gemini-4-live-translate")
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("speechConfig", JSONObject().apply {
                        put("voiceConfig", JSONObject().apply {
                            put("prebuiltVoiceConfig", JSONObject().apply {
                                put("voiceName", voicePersona.geminiVoiceName)
                            })
                        })
                    })
                })
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
            })
        }

        ws.send(setupJson.toString())
    }

    fun sendPcmAudioChunk(pcm16kBytes: ByteArray) {
        if (!isConnected || !isSetupComplete || pcm16kBytes.isEmpty()) return

        val base64Audio = Base64.encodeToString(pcm16kBytes, Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put("realtimeInput", JSONObject().apply {
                put("audio", JSONObject().apply {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", base64Audio)
                })
            })
        }
        webSocket?.send(payload.toString())
    }

    private fun handleServerMessage(rawText: String) {
        try {
            val json = JSONObject(rawText)

            if (json.has("error")) {
                val msg = json.optJSONObject("error")?.optString("message") ?: "Server error"
                onError(msg)
                return
            }

            if (json.has("setupComplete")) {
                isSetupComplete = true
                onStatusChange("Live translating...")
                return
            }

            val serverContent = json.optJSONObject("serverContent") ?: return
            if (serverContent.optBoolean("turnComplete", false)) {
                onPlaybackStateChanged(false)
            }

            val modelTurn = serverContent.optJSONObject("modelTurn") ?: return
            val parts = modelTurn.optJSONArray("parts") ?: return

            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue

                val textPart = part.optString("text", "")
                if (textPart.isNotBlank()) {
                    onTranscriptUpdate(textPart.trim())
                }

                val inlineData = part.optJSONObject("inlineData")
                if (inlineData != null) {
                    val mimeType = inlineData.optString("mimeType", "")
                    val b64Data = inlineData.optString("data", "")
                    if (mimeType.startsWith("audio/pcm") && b64Data.isNotBlank()) {
                        val pcmBytes = Base64.decode(b64Data, Base64.DEFAULT)
                        playPcm24k(pcmBytes)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun initAudioTrack() {
        releaseAudioTrack()
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf.coerceAtLeast(4096))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        audioTrack?.play()
    }

    private fun playPcm24k(pcmBytes: ByteArray) {
        try {
            val track = audioTrack ?: return
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                track.play()
            }
            onPlaybackStateChanged(true)
            track.write(pcmBytes, 0, pcmBytes.size)
        } catch (_: Exception) {
        }
    }

    private fun releaseAudioTrack() {
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.release()
        } catch (_: Exception) {
        } finally {
            audioTrack = null
        }
    }

    fun disconnect() {
        isConnected = false
        isSetupComplete = false
        try {
            webSocket?.close(1000, "Stopped by user")
        } catch (_: Exception) {
        }
        webSocket = null
        onPlaybackStateChanged(false)
        releaseAudioTrack()
    }
}
