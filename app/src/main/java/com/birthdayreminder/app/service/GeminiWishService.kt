package com.birthdayreminder.app.service

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

enum class WishTone(val label: String, val promptInstruction: String) {
    WARM("🎉 Warm", "warm, joyful, and celebratory"),
    FUNNY("😂 Funny", "witty, lighthearted, and genuinely funny without being mean"),
    HEARTFELT("💖 Heartfelt", "deeply touching, sincere, and emotionally meaningful"),
    SHORT("✨ Short & Sweet", "crisp, upbeat, and concise (1-2 short sentences)"),
    FORMAL("💼 Formal", "polite, respectful, and professional"),
    POETIC("🎭 Poetic", "lyrical, uplifting, and memorable like a mini poem")
}

object GeminiWishService {
    private const val PREFS_NAME = "gemini_ai_prefs"
    private const val KEY_API_KEY = "gemini_api_key"
    private const val MODEL_NAME = "gemini-4-hydrogen"
    private const val INTERACTIONS_URL = "https://generativelanguage.googleapis.com/v1/interactions"

    fun getApiKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_API_KEY, "")?.trim().orEmpty()
    }

    fun saveApiKey(context: Context, apiKey: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_API_KEY, apiKey.trim()).apply()
    }

    fun clearApiKey(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_API_KEY).apply()
    }

    fun hasApiKey(context: Context): Boolean = getApiKey(context).isNotBlank()

    suspend fun generateWishes(
        context: Context,
        recipientName: String,
        turningAge: Int?,
        platformName: String,
        tone: WishTone,
        personalNote: String
    ): Result<List<String>> {
        val apiKey = getApiKey(context)
        if (apiKey.isBlank()) {
            return Result.failure(IllegalStateException("Gemini API key is not configured."))
        }

        val targetName = recipientName.trim().ifEmpty { "my friend" }
        val ageClause = turningAge?.let { "They are turning $it years old." }.orEmpty()
        val noteClause = personalNote.trim().takeIf { it.isNotEmpty() }
            ?.let { "Personal details/relationship: $it." }.orEmpty()

        val systemInstruction = "You craft ready-to-send birthday messages tailored to the recipient and messaging app. " +
            "Return natural, authentic messages without placeholders like [Name] unless no name was given."

        val userPrompt = buildString {
            append("Write 3 distinct birthday wish options for $targetName. ")
            if (ageClause.isNotEmpty()) append("$ageClause ")
            append("The message will be sent via $platformName. ")
            append("Tone: ${tone.promptInstruction}. ")
            if (noteClause.isNotEmpty()) append("$noteClause ")
            append("Make each option unique in phrasing and suitable to send directly as-is.")
        }

        val schema = JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply {
                put("wishes", JSONObject().apply {
                    put("type", "array")
                    put("items", JSONObject().apply { put("type", "string") })
                    put("description", "Exactly 3 distinct birthday wish messages.")
                })
            })
            put("required", JSONArray().put("wishes"))
        }

        return callInteractionsApi(apiKey, systemInstruction, userPrompt, schema).mapCatching { rawText ->
            val parsed = JSONObject(rawText)
            val arr = parsed.getJSONArray("wishes")
            val wishes = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optString(i).trim()
                if (item.isNotEmpty()) wishes.add(item)
            }
            if (wishes.isEmpty()) {
                throw IllegalStateException("Gemini returned an empty list of wishes.")
            }
            wishes
        }
    }

    suspend fun rewriteWish(
        context: Context,
        currentMessage: String,
        recipientName: String,
        turningAge: Int?,
        platformName: String,
        tone: WishTone,
        personalNote: String
    ): Result<String> {
        val apiKey = getApiKey(context)
        if (apiKey.isBlank()) {
            return Result.failure(IllegalStateException("Gemini API key is not configured."))
        }

        val targetName = recipientName.trim().ifEmpty { "the recipient" }
        val ageClause = turningAge?.let { "Turning age: $it." }.orEmpty()
        val noteClause = personalNote.trim().takeIf { it.isNotEmpty() }
            ?.let { "Extra context: $it." }.orEmpty()

        val systemInstruction = "You polish and rewrite birthday messages to match the requested tone while keeping the sender's intent. " +
            "Return only the rewritten message inside the JSON field."

        val userPrompt = buildString {
            append("Rewrite this birthday message for $targetName (to send via $platformName) ")
            append("with a ${tone.promptInstruction} tone. ")
            if (ageClause.isNotEmpty()) append("$ageClause ")
            if (noteClause.isNotEmpty()) append("$noteClause ")
            append("\n\nDraft message:\n\"$currentMessage\"")
        }

        val schema = JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply {
                put("rewritten_wish", JSONObject().apply {
                    put("type", "string")
                    put("description", "The rewritten birthday message ready to send.")
                })
            })
            put("required", JSONArray().put("rewritten_wish"))
        }

        return callInteractionsApi(apiKey, systemInstruction, userPrompt, schema).mapCatching { rawText ->
            val parsed = JSONObject(rawText)
            val text = parsed.optString("rewritten_wish").trim()
            if (text.isEmpty()) {
                throw IllegalStateException("Gemini returned an empty rewritten wish.")
            }
            text
        }
    }

    private suspend fun callInteractionsApi(
        apiKey: String,
        systemInstruction: String,
        input: String,
        schema: JSONObject
    ): Result<String> = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(INTERACTIONS_URL)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", apiKey)
            }

            val body = JSONObject().apply {
                put("model", MODEL_NAME)
                put("system_instruction", systemInstruction)
                put("input", input)
                put("store", false)
                put("response_format", JSONObject().apply {
                    put("type", "text")
                    put("mime_type", "application/json")
                    put("schema", schema)
                })
            }

            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body.toString())
                writer.flush()
            }

            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { reader -> reader.readText() }
            }.orEmpty()

            if (statusCode !in 200..299) {
                val apiError = try {
                    JSONObject(responseText).optJSONObject("error")?.optString("message")
                } catch (_: Exception) {
                    null
                }
                val readable = apiError?.takeIf { it.isNotBlank() } ?: "HTTP $statusCode from Gemini API"
                return@withContext Result.failure(RuntimeException(readable))
            }

            val root = JSONObject(responseText)
            val steps = root.optJSONArray("steps")
                ?: return@withContext Result.failure(IllegalStateException("Unexpected Gemini response: missing steps."))

            val extractedText = StringBuilder()
            for (i in 0 until steps.length()) {
                val step = steps.optJSONObject(i) ?: continue
                if (step.optString("type") == "model_output") {
                    val content = step.optJSONArray("content") ?: continue
                    for (j in 0 until content.length()) {
                        val part = content.optJSONObject(j) ?: continue
                        if (part.optString("type") == "text") {
                            extractedText.append(part.optString("text"))
                        }
                    }
                }
            }

            val output = extractedText.toString().trim()
            if (output.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Gemini returned no text output."))
            }
            Result.success(output)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }
}
