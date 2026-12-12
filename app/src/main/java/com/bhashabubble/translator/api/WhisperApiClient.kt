package com.bhashabubble.translator.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class WhisperApiClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun transcribeWav(wavBytes: ByteArray, openAiApiKey: String): Result<String> =
        withContext(Dispatchers.IO) {
            val trimmedKey = openAiApiKey.trim()
            if (trimmedKey.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("OpenAI API key is empty in Settings."))
            }

            try {
                val requestBody = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        name = "file",
                        filename = "chunk.wav",
                        body = wavBytes.toRequestBody("audio/wav".toMediaType())
                    )
                    .addFormDataPart("model", "whisper-1")
                    .addFormDataPart("language", "en")
                    .addFormDataPart("response_format", "json")
                    .addFormDataPart(
                        "prompt",
                        "Cybersecurity technical course lecture: Firewall, Malware, Phishing, Ransomware, Zero-Day, Encryption, VPN, SQL Injection, DDoS."
                    )
                    .build()

                val request = Request.Builder()
                    .url(WHISPER_ENDPOINT)
                    .header("Authorization", "Bearer $trimmedKey")
                    .post(requestBody)
                    .build()

                client.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val message = parseApiError(bodyStr) ?: "Whisper HTTP ${response.code}"
                        return@withContext Result.failure(IOException(message))
                    }

                    val transcript = JSONObject(bodyStr).optString("text", "").trim()
                    if (isSilenceHallucination(transcript)) {
                        return@withContext Result.success("")
                    }
                    Result.success(transcript)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun isSilenceHallucination(text: String): Boolean {
        val normalized = text.lowercase().trim().trimEnd('.', '!', '?')
        return normalized.isEmpty() || normalized in SILENCE_ARTIFACTS
    }

    private fun parseApiError(body: String): String? {
        return try {
            JSONObject(body).optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val WHISPER_ENDPOINT = "https://api.openai.com/v1/audio/transcriptions"
        private val SILENCE_ARTIFACTS = setOf(
            "thank you",
            "thanks for watching",
            "you",
            "bye",
            "subtitles by"
        )
    }
}
