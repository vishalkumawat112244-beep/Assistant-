package com.vishal.max

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat

class HelpMaxSmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        for (sms in messages) {
            val sender = sms.originatingAddress ?: continue
            val body = sms.messageBody?.trim() ?: continue

            // Trigger: Sirf "Help max" (case-insensitive) message par kaam karega
            if (body.equals("help max", ignoreCase = true) ||
                body.contains("help max", ignoreCase = true)
            ) {
                sendEmergencyReply(context, sender)
            }
        }
    }

    private fun sendEmergencyReply(context: Context, senderNumber: String) {
        val batteryPct = getBatteryPercentage(context)
        val locationText = getLastKnownLocationLink(context)

        val replyMessage = """
            MAX EMERGENCY ALERT
            Battery: $batteryPct%
            Location: $locationText
        """.trimIndent()

        try {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.SEND_SMS
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                val smsManager = context.getSystemService(SmsManager::class.java)
                    ?: SmsManager.getDefault()
                val parts = smsManager.divideMessage(replyMessage)
                smsManager.sendMultipartTextMessage(senderNumber, null, parts, null, null)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun getBatteryPercentage(context: Context): Int {
        return try {
            val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = status?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = status?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            if (level >= 0 && scale > 0) (level * 100 / scale) else 0
        } catch (_: Exception) {
            0
        }
    }

    private fun getLastKnownLocationLink(context: Context): String {
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) {
            return "Location permission nahi hai"
        }

        return try {
            val locationManager =
                context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = locationManager.getProviders(true)
            var bestLocation: Location? = null

            for (provider in providers) {
                val loc = locationManager.getLastKnownLocation(provider) ?: continue
                if (bestLocation == null || loc.accuracy < bestLocation.accuracy) {
                    bestLocation = loc
                }
            }

            if (bestLocation != null) {
                "https://maps.google.com/?q=${bestLocation.latitude},${bestLocation.longitude}"
            } else {
                "GPS location abhi available nahi hai"
            }
        } catch (_: Exception) {
            "Location error"
        }
    }
}
