package com.messageguard

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

data class ContentFingerprint(
    val packageName: String,
    val contentHash: Int,
    val timestamp: Long
)

class AccessibilityEngineService : AccessibilityService() {

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private val handler = Handler(Looper.getMainLooper())
    private var debounceRunnable: Runnable? = null
    private var lastFingerprint: ContentFingerprint? = null
    private lateinit var prefs: SharedPreferences
    private lateinit var overlayManager: OverlayManager
    private lateinit var repository: AnalysisRepository
    private lateinit var spamAnalyzer: SpamAnalyzer

    private val isAnalyzing = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        overlayManager = OverlayManager(this)
        repository = AnalysisRepository(this)
        spamAnalyzer = SpamAnalyzer(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (pkg == "com.messageguard") return
        val app = SupportedApp.fromPackage(pkg) ?: return
        if (!isAppEnabled(app)) return
        if (!prefs.getBoolean(Constants.KEY_SERVICE_ENABLED, true)) return

        debounceRunnable?.let { handler.removeCallbacks(it) }
        debounceRunnable = Runnable {
            if (isAnalyzing.get()) return@Runnable

            val rootNode = rootInActiveWindow ?: return@Runnable
            val extracted = extractContent(rootNode, app)
            rootNode.recycle()

            if (extracted.isNullOrBlank()) return@Runnable
            if (!shouldAnalyze(pkg, extracted)) return@Runnable

            isAnalyzing.set(true)

            // 1. INSTANT FEEDBACK: Show the "Detecting" overlay state immediately
            overlayManager.showDetectingState()

            scope.launch {
                try {
                    // 2. BACKGROUND PROCESSING: Run the heavy ML/AI pipeline
                    val outcome = spamAnalyzer.analyze(
                        appSource = app.displayName,
                        sender = parseSender(extracted),
                        subject = parseSubject(extracted),
                        messageBody = parseBody(extracted)
                    )
                    
                    repository.insert(outcome.result)
                    
                    // 3. UI SYNC: Transition the existing overlay to the final result
                    withContext(Dispatchers.Main) {
                        if (outcome.analysisTriggered) {
                            overlayManager.transitionToResult(outcome.result)
                        } else {
                            // If analysis was filtered out (too short/system noise), clean up
                            overlayManager.showResult(outcome.result) 
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    withContext(Dispatchers.Main) {
                        // Fallback: cleanup overlay on error to prevent being stuck on detecting
                        overlayManager.showDetectingState() // Re-show/reset if needed
                    }
                } finally {
                    // Analysis lock held for 7s to prevent repetitive scanning
                    handler.postDelayed({ isAnalyzing.set(false) }, 7000)
                }
            }
        }
        handler.postDelayed(debounceRunnable!!, 1000)
    }

    private fun shouldAnalyze(packageName: String, content: String): Boolean {
        val newHash = content.trim().hashCode()
        val last = lastFingerprint
        val now = System.currentTimeMillis()
        val isDuplicate = last?.contentHash == newHash && (now - last.timestamp) < 300_000
        if (isDuplicate) return false

        lastFingerprint = ContentFingerprint(packageName, newHash, now)
        return true
    }

    private fun extractContent(node: AccessibilityNodeInfo, app: SupportedApp): String? {
        val sb = StringBuilder()
        extractTextRecursive(node, sb, 0)
        return sb.toString().trim().takeIf { it.length > 25 }
    }

    private fun extractTextRecursive(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 20) return
        val nodePkg = node.packageName?.toString()
        if (nodePkg == "com.messageguard") return

        val text = node.text?.toString()
        if (!text.isNullOrBlank()) {
            val lowerText = text.lowercase()
            if (!lowerText.contains("see full report") && !lowerText.contains("security origin")) {
                sb.append(text).append("\n")
            }
        }
        
        val desc = node.contentDescription?.toString()
        if (!desc.isNullOrBlank() && desc != text) sb.append(desc).append("\n")
        
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                extractTextRecursive(child, sb, depth + 1)
                child.recycle()
            }
        }
    }

    private var lastExtractedText: String = ""

    private fun parseSender(text: String) = text.lines().filter { it.isNotBlank() }.firstOrNull() ?: "Unknown"
    private fun parseSubject(text: String) = text.lines().filter { it.isNotBlank() }.getOrNull(1) ?: ""
    private fun parseBody(text: String): String {
        return text.lines()
            .filter { line ->
                val l = line.lowercase()
                !l.contains("reply") && !l.contains("forward") && 
                !l.contains("save to") && !l.contains("add star") &&
                !l.contains("inbox") && !l.contains("emoji") &&
                !l.contains("show contact")
            }
            .joinToString(" ")
            .ifBlank { text }
            .take(1000)
    }

    private fun isAppEnabled(app: SupportedApp) = prefs.getBoolean(when (app) {
        SupportedApp.GMAIL -> Constants.KEY_MONITOR_GMAIL
        SupportedApp.WHATSAPP -> Constants.KEY_MONITOR_WHATSAPP
        SupportedApp.TELEGRAM -> Constants.KEY_MONITOR_TELEGRAM
        SupportedApp.SMS -> Constants.KEY_MONITOR_SMS
        SupportedApp.INSTAGRAM -> Constants.KEY_MONITOR_INSTAGRAM
        SupportedApp.LINKEDIN -> Constants.KEY_MONITOR_LINKEDIN
    }, true)

    override fun onInterrupt() {}
    override fun onDestroy() {
        super.onDestroy()
        debounceRunnable?.let { handler.removeCallbacks(it) }
        if (::spamAnalyzer.isInitialized) spamAnalyzer.close()
    }
}
