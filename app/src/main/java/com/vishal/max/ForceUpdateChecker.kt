package com.vishal.max

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val latestVersionCode: Int,
    val latestVersionName: String,
    val apkUrl: String,
    val message: String
)

object ForceUpdateChecker {

    // Apne GitHub repo ka sahi naam yahan zaroor check kar lein:
    private const val UPDATE_JSON_URL =
        "https://raw.githubusercontent.com/vishalkumawat001/YOUR_REPO_NAME/main/update.json"

    @Volatile
    var isUpdateBlocked: Boolean = false

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    suspend fun checkForMandatoryUpdate(context: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$UPDATE_JSON_URL?t=${System.currentTimeMillis()}")
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val latestCode = json.optInt("versionCode", 0)
                val latestName = json.optString("versionName", "New")
                val apkUrl = json.optString("apkUrl", "")
                val msg = json.optString(
                    "message",
                    "Naya update aa gaya hai! Aage use karne ke liye please app update karein."
                )

                val currentCode = BuildConfig.VERSION_CODE
                if (latestCode > currentCode && apkUrl.isNotBlank()) {
                    isUpdateBlocked = true
                    return@withContext UpdateInfo(latestCode, latestName, apkUrl, msg)
                } else {
                    isUpdateBlocked = false
                }
            }
        } catch (_: Exception) {
            // Internet off hone par crash na ho
        }
        null
    }

    fun showNonCancelableUpdateDialog(activity: Activity, info: UpdateInfo) {
        // Agar Hey Max service pehle se chal rahi hai to use band kar do
        val stopIntent = Intent(activity, MaxService::class.java).apply {
            action = MaxService.ACTION_STOP_SERVICE
        }
        activity.startService(stopIntent)

        AlertDialog.Builder(activity)
            .setTitle("Update Required (v${info.latestVersionName})")
            .setMessage(info.message)
            .setCancelable(false)
            .setPositiveButton("Update Now") { _, _ ->
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(info.apkUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(intent)
                // User bina update kiye app na chala paye isliye dialog dobara dikhta rahega
                activity.window.decorView.postDelayed({
                    if (!activity.isFinishing && isUpdateBlocked) {
                        showNonCancelableUpdateDialog(activity, info)
                    }
                }, 1500L)
            }
            .setNegativeButton("Exit") { _, _ ->
                activity.finishAffinity()
            }
            .show()
    }
}
