package com.bhashabubble.translator.api

import android.util.Base64
import com.bhashabubble.translator.data.TargetLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class GeminiTranslator {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun translateText(
        englishText: String,
        targetLanguage: TargetLanguage,
        apiKey: String,
        model: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanText = englishText.trim()
        if (cleanText.isEmpty()) return@withContext Result.success("")

        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Paste your free Gemini API key in Settings."))
        }

        val languageInstruction = when (targetLanguage) {
            TargetLanguage.HINDI ->
                "Translate into simple, natural spoken Hindi (Devanagari script) suitable for listening aloud."
            TargetLanguage.TAMIL ->
                "Translate into simple, natural spoken Tamil (Tamil script) suitable for listening aloud."
        }

        val systemPrompt = buildString {
            append("You are a real-time spoken course interpreter. ")
            append(languageInstruction)
            append(" Keep well-known cybersecurity and IT technical terms clear and recognizable ")
            append("(for example: Firewall, Malware, Phishing, Ransomware, Encryption, VPN, DDoS, SQL Injection, Zero-Day, Exploit, Payload) ")
            append("instead of stiff literal textbook words. ")
            append("Return ONLY the concise spoken translation with no quotes, markdown, bullets, or explanations.")
        }

        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", cleanText)))
            }))
        }

        executeGenerateContent(payload, trimmedKey, model)
    }

    /**
     * Direct 3-second WAV audio transcription + translation via Gemini multimodal API.
     * Used when Internal Audio or Direct Gemini Audio STT is selected without an OpenAI key.
     */
    suspend fun transcribeAndTranslateAudio(
        wavBytes: ByteArray,
        targetLanguage: TargetLanguage,
        apiKey: String,
        model: String
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Paste your free Gemini API key in Settings."))
        }

        val targetName = when (targetLanguage) {
            TargetLanguage.HINDI -> "simple, natural spoken Hindi (Devanagari script)"
            TargetLanguage.TAMIL -> "simple, natural spoken Tamil (Tamil script)"
        }

        val prompt = buildString {
            append("Listen to this short English lecture audio clip. ")
            append("1) Transcribe the spoken English. ")
            append("2) Translate it into $targetName, keeping cybersecurity terms like Firewall, Malware, Phishing, VPN, Ransomware, and Encryption clear. ")
            append("If there is no clear English speech, return empty strings. ")
            append("Respond strictly as JSON: {\"english\":\"...\",\"translated\":\"...\"}")
        }

        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        val parts = JSONArray()
            .put(JSONObject().apply {
                put("inlineData", JSONObject().apply {
                    put("mimeType", "audio/wav")
                    put("data", base64Audio)
                })
            })
            .put(JSONObject().put("text", prompt))

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", parts)
            }))
            put("generationConfig", JSONObject().apply {
                put("responseMimeType", "application/json")
            })
        }

        val rawResult = executeGenerateContent(payload, trimmedKey, model)
        rawResult.mapCatching { rawJson ->
            val cleaned = rawJson.trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val obj = JSONObject(cleaned)
            val english = obj.optString("english", "").trim()
            val translated = obj.optString("translated", "").trim()
            english to translated
        }
    }

    private fun executeGenerateContent(
        payload: JSONObject,
        apiKey: String,
        model: String
    ): Result<String> {
        val safeModel = model.trim().ifEmpty { "gemini-2.5-flash" }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent?key=$apiKey"

        return try {
            val request = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val errorMsg = parseGeminiError(bodyStr) ?: "Gemini HTTP ${response.code}"
                    return Result.failure(IOException(errorMsg))
                }

                val root = JSONObject(bodyStr)
                val candidates = root.optJSONArray("candidates")
                val firstCandidate = candidates?.optJSONObject(0)
                val content = firstCandidate?.optJSONObject("content")
                val parts = content?.optJSONArray("parts")
                val output = StringBuilder()
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        output.append(parts.optJSONObject(i)?.optString("text", "").orEmpty())
                    }
                }
                Result.success(output.toString().trim())
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseGeminiError(body: String): String? {
        return try {
            JSONObject(body).optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
