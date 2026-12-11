package com.vishal.max

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MemoryItem(
    val time: String,
    val userSaid: String,
    val actionDone: String,
    val maxReplied: String
)

class MaxMemory(context: Context) {

    private val prefs = context.getSharedPreferences("max_brain_memory", Context.MODE_PRIVATE)
    private val key = "history_items"

    fun saveTurn(userSaid: String, actionDone: String, maxReplied: String) {
        val list = getAllItems().toMutableList()
        val time = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date())
        list.add(MemoryItem(time, userSaid, actionDone, maxReplied))
        // Aakhiri 25 baatein safe rakho
        val trimmed = if (list.size > 25) list.takeLast(25) else list

        val arr = JSONArray()
        for (item in trimmed) {
            val obj = JSONObject().apply {
                put("time", item.time)
                put("userSaid", item.userSaid)
                put("actionDone", item.actionDone)
                put("maxReplied", item.maxReplied)
            }
            arr.put(obj)
        }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    fun getAllItems(): List<MemoryItem> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val result = ArrayList<MemoryItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                result.add(
                    MemoryItem(
                        time = obj.optString("time", ""),
                        userSaid = obj.optString("userSaid", ""),
                        actionDone = obj.optString("actionDone", ""),
                        maxReplied = obj.optString("maxReplied", "")
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Gemini ko bhejne ke liye pichhli 8 baaton ka summary context banata hai.
     */
    fun buildPromptContext(): String {
        val recent = getAllItems().takeLast(8)
        if (recent.isEmpty()) return "Abhi tak koi pichhli baat nahi hui hai."
        val sb = StringBuilder("Pichhli baatcheet aur kaam (purane se naye):\n")
        for (item in recent) {
            sb.append("- [${item.time}] Boss ne kaha: \"${item.userSaid}\" | Kaam kiya: ${item.actionDone} | Max ne kaha: \"${item.maxReplied}\"\n")
        }
        return sb.toString()
    }

    fun clear() {
        prefs.edit().remove(key).apply()
    }
}
