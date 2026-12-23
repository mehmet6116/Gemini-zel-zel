package com.ozel.geminiasistan

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ChatEntry(
    val userText: String,
    val replyText: String,
    val timestampMs: Long = System.currentTimeMillis()
)

object ChatStore {
    private const val FILE_NAME = "chat_history.json"
    private const val MAX_ITEMS = 80
    private val lock = Any()

    fun load(context: Context): List<ChatEntry> {
        synchronized(lock) {
            return try {
                val file = File(context.filesDir, FILE_NAME)
                if (!file.exists()) return emptyList()
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                val out = mutableListOf<ChatEntry>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    out.add(
                        ChatEntry(
                            userText = obj.optString("user", ""),
                            replyText = obj.optString("reply", ""),
                            timestampMs = obj.optLong("ts", System.currentTimeMillis())
                        )
                    )
                }
                out
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    fun save(context: Context, entries: List<ChatEntry>) {
        synchronized(lock) {
            try {
                val trimmed = entries.takeLast(MAX_ITEMS)
                val arr = JSONArray()
                for (entry in trimmed) {
                    arr.put(
                        JSONObject()
                            .put("user", entry.userText)
                            .put("reply", entry.replyText)
                            .put("ts", entry.timestampMs)
                    )
                }
                File(context.filesDir, FILE_NAME).writeText(arr.toString(), Charsets.UTF_8)
            } catch (_: Exception) {
            }
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            try {
                val file = File(context.filesDir, FILE_NAME)
                if (file.exists()) file.delete()
            } catch (_: Exception) {
            }
        }
    }
}
