package com.ozel.geminiasistan

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException

object GeminiClient {
    private const val MAX_HISTORY_TURNS = 8
    private val historyLock = Any()
    private val history = ArrayDeque<Pair<String, String>>()

    fun clearHistory() {
        synchronized(historyLock) {
            history.clear()
        }
    }

    fun ask(
        prompt: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String = AppPrefs.DEFAULT_SYSTEM_PROMPT
    ): String {
        val cleanKey = apiKey.trim()
        val cleanModel = modelName.trim().ifBlank { AppPrefs.DEFAULT_MODEL }
        val cleanSys = systemPrompt.trim().ifBlank { AppPrefs.DEFAULT_SYSTEM_PROMPT }

        if (cleanKey.isBlank()) {
            return "Gemini API anahtarı tanımlı değil. Ayarlar sekmesinden girin."
        }

        val encodedModel = URLEncoder.encode(cleanModel, "UTF-8")
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$encodedModel:generateContent"

        val contents = JSONArray()
        synchronized(historyLock) {
            for ((role, text) in history) {
                contents.put(
                    JSONObject()
                        .put("role", role)
                        .put("parts", JSONArray().put(JSONObject().put("text", text)))
                )
            }
        }
        contents.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
        )

        val payload = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", cleanSys))
                )
            )
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.7)
                    .put("maxOutputTokens", 500)
            )

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", cleanKey)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { br -> br.readText() }
            } ?: ""

            if (code !in 200..299) {
                return when (code) {
                    400 -> "İstek hatası veya geçersiz model adı ($cleanModel)."
                    401, 403 -> "API anahtarı geçersiz veya yetkisiz."
                    404 -> "Model bulunamadı: $cleanModel. Ayarlardan model adını kontrol edin."
                    429 -> "İstek limiti aşıldı. Biraz bekleyip tekrar deneyin."
                    else -> "Gemini sunucu hatası (HTTP $code)."
                }
            }

            val cleaned = cleanForSpeech(parseReply(body))

            synchronized(historyLock) {
                history.addLast("user" to prompt)
                history.addLast("model" to cleaned)
                while (history.size > MAX_HISTORY_TURNS * 2) {
                    history.removeFirst()
                }
            }

            cleaned
        } catch (_: UnknownHostException) {
            "İnternet bağlantısı yok. Lütfen bağlantınızı kontrol edin."
        } catch (_: SocketTimeoutException) {
            "Gemini yanıt vermekte gecikti. Lütfen tekrar deneyin."
        } catch (e: Exception) {
            val detail = e.localizedMessage ?: "Bilinmeyen hata"
            "Bağlantı hatası: $detail"
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseReply(body: String): String {
        val root = JSONObject(body)
        val candidates = root.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            return "Gemini bir yanıt üretemedi."
        }
        val content = candidates.getJSONObject(0).optJSONObject("content")
        val parts = content?.optJSONArray("parts")
        if (parts == null || parts.length() == 0) {
            return "Boş yanıt alındı."
        }
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val text = parts.getJSONObject(i).optString("text", "")
            if (text.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append(" ")
                sb.append(text.trim())
            }
        }
        return sb.toString().ifBlank { "Yanıt metni okunamadı." }
    }

    private fun cleanForSpeech(text: String): String =
        text.replace(Regex("[*_#`]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
}
