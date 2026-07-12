package com.messageguard

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class EmailAlertManager(private val context: Context) {

    private val prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    
    companion object {
        private val cooldownMap = ConcurrentHashMap<String, Long>()
        private const val COOLDOWN_MS = 3600_000L // 1 hour
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private fun getTargetEmail(): String = prefs.getString(Constants.KEY_ALERT_EMAIL_ADDRESS, "")
        ?.ifBlank { BuildConfig.ALERT_EMAIL } ?: BuildConfig.ALERT_EMAIL

    private fun getResendApiKey(): String = prefs.getString(Constants.KEY_RESEND_API_KEY, "")
        ?.ifBlank { BuildConfig.RESEND_API_KEY } ?: BuildConfig.RESEND_API_KEY

    private fun getFromEmail(): String = prefs.getString(Constants.KEY_ALERT_FROM_EMAIL, "")
        ?.ifBlank { BuildConfig.ALERT_FROM.ifBlank { "MessageGuard <alerts@resend.dev>" } } 
        ?: "MessageGuard <alerts@resend.dev>"

    fun sendAlertIfQualified(result: AnalysisResult) {
        val emailEnabled = prefs.getBoolean(Constants.KEY_EMAIL_ALERTS_ENABLED, true)
        if (!emailEnabled) return

        val target = getTargetEmail()
        val key = getResendApiKey()
        
        Log.d("ResendAlert", "Config Check - Key Len: ${key.length}, Target: '$target'")

        if (target.isBlank() || key.isBlank()) {
            Log.w("ResendAlert", "MISSING CONFIG: Please add RESEND_API_KEY and ALERT_EMAIL to local.properties or App Settings.")
            return
        }

        val shouldAlert = when (result.verdict) {
            Verdict.DANGER -> prefs.getBoolean(Constants.KEY_EMAIL_ALERT_DANGEROUS, true)
            Verdict.WARNING -> prefs.getBoolean(Constants.KEY_EMAIL_ALERT_SUSPICIOUS, true)
            else -> false
        }
        if (!shouldAlert) return

        val messageKey = result.subject + result.sender
        val now = System.currentTimeMillis()
        if (now - (cooldownMap[messageKey] ?: 0L) < COOLDOWN_MS) return

        scope.launch {
            try {
                sendViaResend(result, target, getFromEmail(), key)
                cooldownMap[messageKey] = System.currentTimeMillis()
            } catch (e: Exception) {
                Log.e("ResendAlert", "Fatal error in alert dispatch: ${e.message}")
            }
        }
    }

    private suspend fun sendViaResend(result: AnalysisResult, to: String, from: String, apiKey: String) {
        val htmlContent = EmailTemplate.getHtmlTemplate(
            threatLevel = result.verdict.name,
            url = result.extractFirstUrl(),
            confidence = "${result.riskScore}%",
            aiSummary = result.summary,
            entropy = "N/A",
            brandMimicry = "YES",
            tldRisk = "HIGH",
            timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()),
            deviceName = Build.MODEL
        )

        val subject = "[MSG_GUARD] ${result.verdict.name} Alert - ${result.sender}"

        val payload = JSONObject().apply {
            put("from", from)
            put("to", JSONArray().apply { put(to) })
            put("subject", subject)
            put("html", htmlContent)
        }

        val request = Request.Builder()
            .url("https://api.resend.com/emails")
            .addHeader("Authorization", "Bearer $apiKey")
            .post(payload.toString().toRequestBody(JSON_TYPE))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    Log.i("ResendAlert", "Alert sent successfully to $to")
                } else {
                    Log.e("ResendAlert", "Resend API Error: ${response.code} / ${response.body?.string()}")
                }
            }
        } catch (e: Exception) {
            Log.e("ResendAlert", "Network failure in alert: ${e.message}")
        }
    }

    private fun AnalysisResult.extractFirstUrl(): String {
        return flags.find { it.contains("http") }?.split(":")?.drop(1)?.joinToString(":")?.trim() 
            ?: "No URLs detected in payload."
    }
}
