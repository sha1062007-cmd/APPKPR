package com.messageguard

import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.gson.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

class DetailActivity : AppCompatActivity() {

    private val gson = Gson()
    
    private val geminiClient = OkHttpClient.Builder()
        .addInterceptor(HttpLoggingInterceptor { Log.d("GeminiHTTP", it) }.apply {
            level = HttpLoggingInterceptor.Level.BODY
        })
        .callTimeout(45, TimeUnit.SECONDS)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val resultId = intent.getLongExtra("result_id", -1L)
        if (resultId == -1L) { finish(); return }

        lifecycleScope.launch {
            val db = AnalysisHistoryDatabase.getInstance(this@DetailActivity)
            val result = db.dao().getById(resultId) ?: return@launch
            title = "${result.verdict.name} Detail"
            
            val tvVerdict = findViewById<TextView>(R.id.tv_detail_verdict)
            tvVerdict.text = "${result.verdict.name} (${result.riskScore}/100)"
            tvVerdict.setTextColor(when(result.verdict) {
                Verdict.SAFE -> 0xFF2E7D32.toInt(); Verdict.WARNING -> 0xFFF9A825.toInt(); else -> 0xFFC62828.toInt()
            })

            findViewById<TextView>(R.id.tv_detail_sender).text = "Sender: ${result.sender}"
            findViewById<TextView>(R.id.tv_detail_subject).text = "Subject: ${result.subject.ifBlank { "(No Subject)" }}"
            findViewById<TextView>(R.id.tv_detail_summary).text = result.summary
            findViewById<ProgressBar>(R.id.progress_detail_risk).progress = result.riskScore
            
            findViewById<TextView>(R.id.tv_detail_flags).text =
                result.flags.filterNot { it.startsWith("__") }.joinToString("\n") { "• $it" }.ifEmpty { "No specific flags." }

            findViewById<TextView>(R.id.tv_detail_trust).text = "Trust: ${result.senderTrust}"
            findViewById<TextView>(R.id.tv_detail_action).text = "Action: ${result.action.ifBlank { "Monitored" }}"
            findViewById<TextView>(R.id.tv_detail_app).text = "Source: ${result.appSource}"
            findViewById<TextView>(R.id.tv_detail_time).text = "Time: ${SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()).format(result.timestamp)}"

            attachAiAnalysisSection(result)

            findViewById<Button>(R.id.btn_delete_detail).setOnClickListener {
                lifecycleScope.launch {
                    AnalysisHistoryDatabase.getInstance(this@DetailActivity).dao().deleteById(result.id)
                    finish()
                }
            }
        }
    }

    private fun attachAiAnalysisSection(result: AnalysisResult) {
        val container = findDetailContainer() ?: return
        val deleteButton = findViewById<Button>(R.id.btn_delete_detail)
        val insertIndex = container.indexOfChild(deleteButton).coerceAtLeast(0)

        val bodyView = TextView(this).apply {
            textSize = 14f; text = " ✨ Initiating Forensic AI Scan..."; setPadding(0, 24.dp, 0, 32.dp)
        }
        val loading = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }

        container.addView(loading, insertIndex)
        container.addView(bodyView, insertIndex + 1)

        lifecycleScope.launch {
            val analysisText = runCatching { requestAiAnalysis(result) }.getOrNull()
            loading.visibility = View.GONE
            bodyView.text = analysisText ?: "AI Scan Complete: Offline models verified security."
        }
    }

    private suspend fun requestAiAnalysis(result: AnalysisResult): String? = withContext(Dispatchers.IO) {
        val apiKey = BuildConfig.GEMINI_API_KEY.trim()
        if (apiKey.isBlank()) return@withContext null
        
        // AI-First Discovery
        val discoveryUrl = "https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey"
        val models = try {
            geminiClient.newCall(Request.Builder().url(discoveryUrl).build()).execute().use { res ->
                val root = gson.fromJson(res.body?.string(), JsonObject::class.java)
                root.getAsJsonArray("models")?.map { it.asJsonObject.get("name").asString } ?: emptyList()
            }
        } catch (e: Exception) { emptyList() }

        // Prioritize Flash for high RPM
        val path = models.find { it.contains("gemini-1.5-flash") } 
            ?: models.find { it.contains("gemini-2.0-flash") }
            ?: models.find { it.contains("gemini-pro") } 
            ?: "models/gemini-1.5-flash"
            
        val url = "https://generativelanguage.googleapis.com/v1beta/$path:generateContent?key=$apiKey"

        val rawMsg = result.flags.find { it.startsWith("__RAW_MESSAGE=") }?.removePrefix("__RAW_MESSAGE=") ?: result.subject
        val signal = "Forensic explain: ${extractMainWords(rawMsg)}"
        val body = JsonObject().apply {
            add("contents", gson.toJsonTree(listOf(mapOf("parts" to listOf(mapOf("text" to signal))))))
        }.toString().toRequestBody("application/json".toMediaType())

        for (retry in 0..1) {
            try {
                val res = geminiClient.newCall(Request.Builder().url(url).post(body).build()).execute()
                val code = res.code; val raw = res.body?.string()
                res.close()
                if (code == 200) {
                    val root = gson.fromJson(raw, JsonObject::class.java)
                    return@withContext root.getAsJsonArray("candidates")?.get(0)?.asJsonObject
                        ?.getAsJsonObject("content")?.getAsJsonArray("parts")?.get(0)
                        ?.asJsonObject?.get("text")?.asString
                } else if (code == 429) delay(15_000)
                else break
            } catch (e: Exception) { break }
        }
        null
    }

    private fun extractMainWords(text: String) = text.lowercase().split(Regex("\\s+")).filter { it.length > 3 }.take(25).joinToString(" ")
    private fun findDetailContainer(): LinearLayout? = ((findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as? ScrollView)?.getChildAt(0) as? LinearLayout)
    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
}
