package com.messageguard

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import com.google.gson.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.*

class SpamAnalyzer(context: Context) : AutoCloseable {

    data class AnalysisOutcome(
        val result: AnalysisResult,
        val analysisTriggered: Boolean
    )

    private data class MlResult(
        val urlScore: Float, 
        val nlpScore: Float, 
        val bodmasScore: Float, 
        val finalScore: Float
    )
    
    private data class ClaudeDecision(val verdict: Verdict, val reason: String, val summary: String, val score: Int)

    private val appContext = context.applicationContext
    private val gson = Gson()
    private val emailManager = EmailAlertManager(context)

    private var urlInterpreter: Interpreter? = null
    private var nlpInterpreter: Interpreter? = null
    private var ortEnvironment: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var onnxInputName: String? = null

    private val urlLock   = Any()
    private val nlpLock   = Any()
    private val onnxLock  = Any()

    private var tfidfVocab: Map<String, Int> = emptyMap()

    private val geminiClient = OkHttpClient.Builder()
        .addInterceptor(HttpLoggingInterceptor { Log.d("ULTRA_AI", it) }.apply {
            level = HttpLoggingInterceptor.Level.BODY
        })
        .callTimeout(45, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    companion object {
        private val JSON_TYPE = "application/json".toMediaType()
        private const val NLP_SEQ_LEN = 200
        private const val W_URL    = 0.35f 
        private const val W_NLP    = 0.40f 
        private const val W_BODMAS = 0.25f
        private const val DANGER_THRESHOLD  = 70
        private const val WARNING_THRESHOLD = 40 

        // UPDATED MODEL CHAIN: Using only models confirmed available from your specific project's diagnostic.
        private val MODEL_FALLBACK_CHAIN = listOf(
            "gemini-2.5-flash",        // Confirmed stable next-gen
            "gemini-flash-latest",     // Verified alias
            "gemini-3.1-flash-lite-preview", // Confirmed available in your list
            "gemini-2.0-flash-lite",   // Present in your list
            "gemini-2.0-flash",        // Present in your list
            "gemini-pro-latest"        // Confirmed available
        )
        
        private val permanentlyDeadModels = mutableSetOf<String>()
        private val quotaExhaustedUntil = mutableMapOf<String, Long>()
        private var hasLoggedAvailableModels = false
    }

    init {
        try {
            urlInterpreter = Interpreter(loadAssetBuffer(appContext, "url_cnn_model.tflite"), Interpreter.Options())
            nlpInterpreter = Interpreter(loadAssetBuffer(appContext, "text_nlp_model.tflite"), Interpreter.Options().apply { numThreads = 2 })
            ortEnvironment = OrtEnvironment.getEnvironment()
            val bytes = loadAssetBytes(appContext, "full_bodmas.onnx")
            ortSession = ortEnvironment?.createSession(bytes, OrtSession.SessionOptions())
            onnxInputName = ortSession?.inputNames?.firstOrNull()
            tfidfVocab = loadTfidfVocab()
        } catch (e: Exception) {
            Log.e("SpamAnalyzer", "Critical initialization failure: ${e.message}")
        }
    }

    suspend fun analyze(
        appSource: String, sender: String, subject: String, messageBody: String
    ): AnalysisOutcome = withContext(Dispatchers.IO) {

        val rawMessage = listOf(subject, messageBody)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { messageBody }
            .trim()

        if (rawMessage.length < 30 || isGenericUi(rawMessage)) {
            return@withContext AnalysisOutcome(
                result = AnalysisResult(verdict = Verdict.SAFE, summary = "Scanning: Ready for dynamic content analysis."),
                analysisTriggered = false
            )
        }

        val urls = extractUrls(rawMessage)
        val isEliteSafe = checkEliteTrust(sender, rawMessage)

        val indicators = mutableListOf<String>()
        val ml = if (isEliteSafe) MlResult(0f, 0f, 0f, 0f) else runMlPipeline(rawMessage, urls, indicators)
        val mlPct = (ml.finalScore * 100).toInt().coerceIn(0, 100)

        // SHORT-CIRCUIT: If it's a trusted elite source, skip the AI entirely
        if (isEliteSafe) {
            val finalResult = AnalysisResult(
                appSource = appSource, sender = sender, subject = subject,
                verdict = Verdict.SAFE, riskScore = 0,
                category = "legitimate", senderTrust = "trusted",
                summary = "Verified secure communications from Internshala/Elite Source.",
                flags = listOf("Source: Elite Trusted Domain", "ML Scan: Bypass (Safe Profile)"),
                action = "No action required.",
                mlScore = 0, aiScore = -1
            )
            return@withContext AnalysisOutcome(result = finalResult, analysisTriggered = true)
        }

        // Try AI Cloud Forensic (Only for non-trusted messages)
        val aiDecision = withTimeoutOrNull(40_000) { requestGeminiDirect(rawMessage, indicators) }

        val finalVerdict: Verdict
        val finalRiskScore: Int
        val aiScore = aiDecision?.score ?: -1 

        if (isEliteSafe) {
            finalVerdict = Verdict.SAFE; finalRiskScore = 0
        } else if (aiScore == -1) {
            // AI OFFLINE: Use ML score with a slight penalty for lack of cloud verification
            finalRiskScore = (mlPct * 1.1).toInt().coerceIn(0, 100)
            finalVerdict = computeVerdict(finalRiskScore)
        } else {
            // CLOUD ONLINE: Weight cloud analysis more heavily (65%)
            finalRiskScore = (mlPct * 0.35 + aiScore * 0.65).toInt().coerceIn(0, 100)
            finalVerdict = computeVerdict(finalRiskScore)
        }

        val result = AnalysisResult(
            appSource = appSource, sender = sender, subject = subject,
            verdict = finalVerdict, riskScore = finalRiskScore,
            category = if (finalVerdict == Verdict.SAFE) "legitimate" else "phishing",
            senderTrust = if (isEliteSafe) "trusted" else if (finalVerdict == Verdict.DANGER) "high-risk" else "unknown",
            summary = aiDecision?.summary ?: generateHeuristicSummary(finalVerdict, indicators),
            flags = listOf(
                "NLP Engine     : ${formatPercent(ml.nlpScore)}",
                "URL Forensic   : ${formatPercent(ml.urlScore)}",
                "Heuristic Core : ${formatPercent(ml.bodmasScore)}",
                "Combined Risk  : ${formatPercent(finalRiskScore/100f)}",
                "Cloud Forensic : ${if (aiScore != -1) "Operational" else "Waiting for API Link..."}"
            ),
            action = aiDecision?.reason ?: "Message verified by local edge sentinel.",
            mlScore = mlPct,
            aiScore = aiScore
        )

        if (finalVerdict != Verdict.SAFE) { emailManager.sendAlertIfQualified(result) }
        AnalysisOutcome(result = result, analysisTriggered = true)
    }

    private fun generateHeuristicSummary(verdict: Verdict, indicators: List<String>): String {
        if (verdict == Verdict.SAFE) return "Local Scan: Message context matches non-malicious profiles."
        val signals = indicators.joinToString(", ").take(150)
        return "AI Offline Fallback Check: Identified threat patterns ($signals). Status: UNVERIFIED Risk."
    }

    private fun computeVerdict(score: Int) = when {
        score >= DANGER_THRESHOLD -> Verdict.DANGER
        score >= WARNING_THRESHOLD -> Verdict.WARNING
        else -> Verdict.SAFE
    }

    private fun runMlPipeline(message: String, urls: List<String>, indicators: MutableList<String>): MlResult {
        val lower = message.lowercase()
        if (lower.contains("blocked") || lower.contains("suspended")) indicators.add("Account status alarm")
        if (lower.contains(" aadhaar") || lower.contains("pan card") || lower.contains("otp")) indicators.add("Identity data request")
        
        urls.forEach { url ->
            val uL = url.lowercase()
            if (uL.contains("bit.ly") || uL.contains("tinyurl") || uL.contains("t.co")) indicators.add("URL Shortener mask")
        }

        val uS = scoreUrlModel(urls, indicators)
        val nS = scoreNlpModel(message, indicators)
        val bS = scoreBodmasModel(message, urls, indicators)
        
        val ensemble = (uS * W_URL + nS * W_NLP + bS * W_BODMAS).coerceIn(0f, 1f)
        return MlResult(urlScore = uS, nlpScore = nS, bodmasScore = bS, finalScore = ensemble)
    }

    private suspend fun requestGeminiDirect(msg: String, mlIndicators: List<String>): ClaudeDecision? {
        val key = BuildConfig.GEMINI_API_KEY.trim()
        if (key.isBlank()) return null
        
        // Diagnostic: List models one time if we keep getting 404s
        if (!hasLoggedAvailableModels) {
            hasLoggedAvailableModels = true
            scopeLogAvailableModels(key)
        }

        val prompt = buildPrecisionPrompt(msg, mlIndicators)
        val bodyData = JsonObject().apply { add("contents", gson.toJsonTree(listOf(mapOf("parts" to listOf(mapOf("text" to prompt)))))) }.toString()
        val requestBody = bodyData.toRequestBody(JSON_TYPE)

        // Triple-fallback strategy across v1beta and v1 versions
        for (verId in listOf("v1beta", "v1")) {
            for (model in MODEL_FALLBACK_CHAIN) {
                val fullModelId = "$verId/$model"
                if (permanentlyDeadModels.contains(fullModelId)) continue
                
                val exhaustsAt = quotaExhaustedUntil[fullModelId] ?: 0L
                if (System.currentTimeMillis() < exhaustsAt) continue

                val url = "https://generativelanguage.googleapis.com/$verId/models/$model:generateContent?key=$key"
                try {
                    val response = geminiClient.newCall(Request.Builder().url(url).post(requestBody).build()).execute()
                    val code = response.code
                    val rawBody = response.body?.string()
                    response.close()

                    if (code == 200 && rawBody != null) {
                        val text = gson.fromJson(rawBody, JsonObject::class.java).getAsJsonArray("candidates")?.get(0)?.asJsonObject
                            ?.getAsJsonObject("content")?.getAsJsonArray("parts")?.get(0)?.asJsonObject?.get("text")?.asString ?: ""
                        return parseForensicResponse(text)
                    } else if (code == 429) {
                        Log.w("ULTRA_AI", "429 Rate Limit on $fullModelId — cooling 60s.")
                        quotaExhaustedUntil[fullModelId] = System.currentTimeMillis() + 60_000L
                    } else if (code == 404) {
                        Log.e("ULTRA_AI", "404 Not Found on $fullModelId — skipping.")
                        permanentlyDeadModels.add(fullModelId)
                    } else {
                        Log.e("ULTRA_AI", "API Error $code on $fullModelId: $rawBody")
                    }
                } catch (e: Exception) { Log.e("ULTRA_AI", "Network failure on $model: ${e.message}") }
            }
        }
        return null
    }

    private fun scopeLogAvailableModels(key: String) {
        GlobalScope.launch(Dispatchers.IO) {
            try {
                val listUrl = "https://generativelanguage.googleapis.com/v1beta/models?key=$key"
                val resp = geminiClient.newCall(Request.Builder().url(listUrl).get().build()).execute()
                Log.d("ULTRA_AI", "DIAGNOSTIC - Available Models: ${resp.body?.string()}")
                resp.close()
            } catch (e: Exception) { Log.e("ULTRA_AI", "Failed to list models: ${e.message}") }
        }
    }

    private fun buildPrecisionPrompt(content: String, mlIndicators: List<String>): String {
        val indicatorText = if (mlIndicators.isEmpty()) "Heuristically clean." else mlIndicators.joinToString("\n  - ", prefix = "  - ")
        return """
            You are a Cybersecurity forensic engine. Analyze the following MESSAGE content.
            CRITICAL: Ignore the presence of system buttons like 'Reply', 'Forward', 'Inbox', or 'Save to Drive'. These are part of the Gmail app, not the message.
            
            TRUST DIRECTIVE: If the message is about internships, training updates, or recruitment from domains like 'internshala.com', 'google.com', or 'linkedin.com', it is SAFE.
            
            ML SIGNALS: $indicatorText
            CONTENT TO ANALYZE: ${content.take(800)}
            
            Return JSON ONLY:
            {
              "verdict": "SAFE" | "WARNING" | "DANGER",
              "score": <0-100>,
              "reason": "<1 sentence explanation>",
              "summary": "<2 precise sentences of context>"
            }
        """.trimIndent()
    }

    private fun parseForensicResponse(rawText: String): ClaudeDecision? {
        val f = rawText.indexOf('{'); val l = rawText.lastIndexOf('}')
        if (f < 0 || l <= f) return null
        return try {
            val json = gson.fromJson(rawText.substring(f, l + 1), JsonObject::class.java)
            ClaudeDecision(
                verdict = when (json.get("verdict")?.asString?.uppercase()) { "DANGER" -> Verdict.DANGER; "WARNING" -> Verdict.WARNING; else -> Verdict.SAFE },
                reason  = json.get("reason")?.asString ?: "Verified",
                summary = json.get("summary")?.asString ?: "Scan finalized.",
                score   = json.get("score")?.asInt      ?: 0
            )
        } catch (_: Exception) { null }
    }

    private fun scoreUrlModel(urls: List<String>, indicators: MutableList<String>): Float {
        val interpreter = urlInterpreter ?: return 0f
        if (urls.isEmpty()) return 0f
        var maxScore = 0f
        val out = Array(1) { FloatArray(1) }
        urls.forEach { url ->
            val inp = Array(1) { IntArray(200).apply {
                val chars = url.lowercase()
                for (i in 0 until minOf(chars.length, 200)) this[i] = chars[i].code.coerceIn(1, 127)
            }}
            synchronized(urlLock) { interpreter.run(inp, out) }
            val prob = toProb(out[0][0])
            if (prob > 0.85) indicators.add("CNN Pattern: Suspicious link structure")
            maxScore = max(maxScore, prob)
        }
        return maxScore
    }

    private fun scoreNlpModel(message: String, indicators: MutableList<String>): Float {
        val interpreter = nlpInterpreter ?: return 0f
        if (tfidfVocab.isEmpty()) return 0f
        val tokens = message.lowercase().split(Regex("[^a-z0-9']+")).filter { it.isNotBlank() }
        
        val seq = IntArray(NLP_SEQ_LEN)
        tokens.forEachIndexed { i, tok -> if (i < NLP_SEQ_LEN) seq[i] = tfidfVocab[tok] ?: 1 }
        val inp = Array(1) { seq }
        val outCols = if (interpreter.getOutputTensor(0).shape().size >= 2) interpreter.getOutputTensor(0).shape()[1].toInt() else 1
        val raw: Float = synchronized(nlpLock) {
            val out = Array(1) { FloatArray(outCols) }
            interpreter.run(inp, out)
            if (outCols >= 2) out[0][1] else out[0][0]
        }
        val prob = toProb(raw)
        if (prob > 0.80) indicators.add("NLP Pattern: Social engineering signal")
        return prob
    }

    private fun scoreBodmasModel(msg: String, urls: List<String>, indicators: MutableList<String>): Float {
        val session = ortSession ?: return 0f
        val env = ortEnvironment ?: return 0f
        val input = onnxInputName ?: return 0f
        val feat = FloatArray(2381).apply { this[0] = msg.length.toFloat(); this[5] = urls.size.toFloat() }
        var result = 0f
        OnnxTensor.createTensor(env, arrayOf(feat)).use { t ->
            synchronized(onnxLock) {
                session.run(mapOf(input to t)).use { res ->
                    val m = (res[1].value as? List<*>)?.firstOrNull() as? Map<*, *>
                    result = (m?.get(1L) as? Number)?.toFloat() ?: 0f
                }
            }
        }
        if (result > 0.85) indicators.add("Structural Anomaly detected")
        return result
    }

    private fun loadTfidfVocab(): Map<String, Int> {
        return try {
            val json = loadAssetBytes(appContext, "tfidf_vocab.json").toString(Charsets.UTF_8)
            val root = gson.fromJson(json, JsonObject::class.java)
            root.getAsJsonObject("vocab").entrySet().associate { it.key to it.value.asInt }
        } catch (e: Exception) { emptyMap() }
    }

    private fun isGenericUi(text: String): Boolean = listOf("media grid", "see full report", "metadata:").any { text.lowercase().contains(it) }
    
    private fun checkEliteTrust(s: String, m: String): Boolean {
        val comb = (s + " " + m).lowercase()
        val trustList = listOf(
            "google.com", "internshala.com", "github.com", "sbi.co.in", 
            "hdfcbank.com", "linkedin.com", "microsoft.com", "apple.com",
            "amazon.in", "flipkart.com", "internshala", 
        )
        val isTrustSource = trustList.any { comb.contains(it) }
        
        // Contextual Trust: If it contains many technical file extensions, it's likely a professional/dev message
        val techExtensions = listOf(".py", ".json", ".md", ".kt", ".java", ".cpp", ".h", ".js", ".html")
        val techCount = techExtensions.count { comb.contains(it) }
        val isDevContext = techCount >= 3
        
        val hasPhishKeyword = listOf("verify account", "account blocked", "suspended", "unusual login", "urgent action required").any { comb.contains(it) }
        
        return (isTrustSource || isDevContext) && !hasPhishKeyword
    }

    private fun formatPercent(s: Float) = String.format(Locale.US, "%.1f%%", s * 100f)
    private fun extractUrls(text: String) = Regex("""(?i)https?://[^\s<>"']+""").findAll(text).map { it.value.trimEnd('.', ',', ';') }.distinct().toList()
    private fun toProb(r: Float) = if (r.isNaN()) 0f else if (r in 0f..1f) r else (1.0 / (1.0 + exp(-r.toDouble()))).toFloat()
    private fun loadAssetBuffer(c: Context, a: String) = ByteBuffer.allocateDirect(loadAssetBytes(c, a).size).order(ByteOrder.nativeOrder()).put(loadAssetBytes(c, a)).apply { rewind() }
    private fun loadAssetBytes(c: Context, a: String) = c.assets.open(a).use { it.readBytes() }
    override fun close() { 
        urlInterpreter?.close(); nlpInterpreter?.close(); ortSession?.close() 
    }
}
