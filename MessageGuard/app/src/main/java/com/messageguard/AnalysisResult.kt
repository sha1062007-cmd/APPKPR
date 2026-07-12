package com.messageguard

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

enum class Verdict { SAFE, WARNING, DANGER }

enum class SupportedApp(val packageName: String, val displayName: String) {
    GMAIL("com.google.android.gm", "Gmail"),
    WHATSAPP("com.whatsapp", "WhatsApp"),
    TELEGRAM("org.telegram.messenger", "Telegram"),
    SMS("com.android.mms", "SMS"),
    INSTAGRAM("com.instagram.android", "Instagram"),
    LINKEDIN("com.linkedin.android", "LinkedIn");
    companion object {
        fun fromPackage(pkg: String) = values().find { it.packageName == pkg }
    }
}

class StringListConverter {
    @TypeConverter fun fromList(list: List<String>): String =
        Gson().toJson(list)
    @TypeConverter fun toList(json: String): List<String> =
        Gson().fromJson(json, object : TypeToken<List<String>>() {}.type)
            ?: emptyList()
}

class VerdictConverter {
    @TypeConverter fun fromVerdict(v: Verdict): String = v.name
    @TypeConverter fun toVerdict(s: String): Verdict = Verdict.valueOf(s)
}

@Entity(tableName = "analysis_history")
@TypeConverters(StringListConverter::class, VerdictConverter::class)
data class AnalysisResult(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val appSource: String = "",
    val sender: String = "",
    val subject: String = "",
    val verdict: Verdict = Verdict.SAFE,
    val riskScore: Int = 0,
    val category: String = "",
    val senderTrust: String = "unknown",
    val summary: String = "",
    val flags: List<String> = emptyList(),
    val action: String = "",
    
    // Detailed score fields for breakdown reporting
    val mlScore: Int = 0,      // raw ML ensemble score 0-100
    val aiScore: Int = -1      // raw Gemini score 0-100, -1 = offline
)

object Constants {
    const val PREFS_NAME = "messageguard_prefs"
    const val KEY_API_KEY = "claude_api_key"
    const val KEY_SERVICE_ENABLED = "service_enabled"
    const val KEY_MONITOR_GMAIL = "monitor_gmail"
    const val KEY_MONITOR_WHATSAPP = "monitor_whatsapp"
    const val KEY_MONITOR_TELEGRAM = "monitor_telegram"
    const val KEY_MONITOR_SMS = "monitor_sms"
    const val KEY_MONITOR_INSTAGRAM = "monitor_instagram"
    const val KEY_MONITOR_LINKEDIN = "monitor_linkedin"
    
    // Resend API Keys
    const val KEY_EMAIL_ALERTS_ENABLED = "email_alerts_enabled"
    const val KEY_ALERT_EMAIL_ADDRESS = "alert_email_address"
    const val KEY_ALERT_FROM_EMAIL = "alert_from_email"
    const val KEY_RESEND_API_KEY = "resend_api_key"
    const val KEY_EMAIL_ALERT_DANGEROUS = "email_alert_dangerous"
    const val KEY_EMAIL_ALERT_SUSPICIOUS = "email_alert_suspicious"
}
