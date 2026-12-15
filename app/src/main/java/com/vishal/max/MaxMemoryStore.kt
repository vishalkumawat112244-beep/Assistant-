package com.vishal.max

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MemoryEntry(
    val timestamp: String,
    val userSaid: String,
    val action: String,
    val maxReply: String
)

class MaxMemoryStore(context: Context) {

    private val prefs = context.getSharedPreferences("max_memory_store", Context.MODE_PRIVATE)
    private val keyEntries = "history_entries_json"

    fun saveEntry(userSaid: String, action: String, maxReply: String) {
        if (userSaid.isBlank() && maxReply.isBlank()) return
        val nowStr = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date())
        val list = getAllEntries().toMutableList()
        list.add(0, MemoryEntry(nowStr, userSaid, action, maxReply))
        val trimmed = list.take(40)

        val arr = JSONArray()
        for (item in trimmed) {
            arr.put(JSONObject().apply {
                put("timestamp", item.timestamp)
                put("userSaid", item.userSaid)
                put("action", item.action)
                put("maxReply", item.maxReply)
            })
        }
        prefs.edit().putString(keyEntries, arr.toString()).apply()
    }

    fun getAllEntries(): List<MemoryEntry> {
        val raw = prefs.getString(keyEntries, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<MemoryEntry>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                out.add(
                    MemoryEntry(
                        timestamp = obj.optString("timestamp", ""),
                        userSaid = obj.optString("userSaid", ""),
                        action = obj.optString("action", ""),
                        maxReply = obj.optString("maxReply", "")
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun buildRecentContext(): String {
        val recent = getAllEntries().take(4).reversed()
        if (recent.isEmpty()) return ""
        return recent.joinToString("\n") { "User: ${it.userSaid} | AI: ${it.maxReply}" }
    }

    fun clearAll() {
        prefs.edit().remove(keyEntries).apply()
    }
}
