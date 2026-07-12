package com.messageguard

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

class OverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var overlayView: View? = null
    private var dismissRunnable: Runnable? = null
    private var isExpanded = false
    private var currentResult: AnalysisResult? = null

    fun showDetectingState() {
        handler.post {
            removeOverlay()
            isExpanded = false

            val themedContext = ContextThemeWrapper(context, R.style.Theme_MessageGuard)
            val view = LayoutInflater.from(themedContext).inflate(R.layout.overlay_bubble, null)
            
            view.findViewById<View>(R.id.loading_group).visibility = View.VISIBLE
            view.findViewById<View>(R.id.result_group).visibility = View.GONE
            
            setupDragAndExpand(view)

            val params = createLayoutParams()
            windowManager.addView(view, params)
            overlayView = view
        }
    }

    fun transitionToResult(result: AnalysisResult) {
        handler.post {
            val view = overlayView ?: return@post
            currentResult = result

            val loadingGroup = view.findViewById<View>(R.id.loading_group)
            val resultGroup = view.findViewById<View>(R.id.result_group)
            val bubble = view.findViewById<LinearLayout>(R.id.bubble_container)

            setupResultViews(view, result)

            loadingGroup.animate().alpha(0f).setDuration(250).withEndAction {
                loadingGroup.visibility = View.GONE
                
                bubble.setBackgroundColor(backgroundFor(result.verdict))
                resultGroup.alpha = 0f
                resultGroup.visibility = View.VISIBLE
                resultGroup.animate().alpha(1f).setDuration(300).start()
                
                animateBars(view, result)
            }.start()

            if (result.verdict == Verdict.SAFE) {
                scheduleDismiss(SAFE_AUTO_DISMISS_MS)
            }
        }
    }

    private fun setupResultViews(view: View, result: AnalysisResult) {
        val tvVerdict = view.findViewById<TextView>(R.id.tv_verdict)
        val tvSummary = view.findViewById<TextView>(R.id.tv_summary)
        val btnExpand = view.findViewById<Button>(R.id.btn_see_report)
        val btnClose = view.findViewById<Button>(R.id.btn_close_bubble)
        val btnSettings = view.findViewById<View>(R.id.btn_settings)
        
        tvVerdict.text = overlayTitleFor(result.verdict)
        tvVerdict.setTextColor(verdictTextColor(result.verdict))
        
        tvSummary.text = result.summary
        
        btnSettings?.setOnClickListener {
            val intent = android.content.Intent(context, AlertSettingsActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            removeOverlay()
        }

        btnClose.setOnClickListener { removeOverlay() }
        btnExpand.setOnClickListener {
            if (!isExpanded) expandOverlay(view, result) else collapseOverlay(view)
        }
    }

    private fun animateBars(view: View, result: AnalysisResult) {
        val progressMl = view.findViewById<ProgressBar>(R.id.progress_ml)
        val progressAi = view.findViewById<ProgressBar>(R.id.progress_ai)
        val progressOverall = view.findViewById<ProgressBar>(R.id.progress_overall)
        
        val tvMlScore = view.findViewById<TextView>(R.id.tv_ml_score)
        val tvAiScore = view.findViewById<TextView>(R.id.tv_ai_score)
        val tvOverallScore = view.findViewById<TextView>(R.id.tv_overall_score)

        // 1. ML Score Animation
        animateProgressBar(progressMl, result.mlScore, scoreColor(result.mlScore))
        tvMlScore.text = "${result.mlScore}%"
        tvMlScore.setTextColor(scoreColor(result.mlScore))

        // 2. AI Score Logic (Fixing the numeric leak bug)
        if (result.aiScore == -1) {
            // AI OFFLINE STATE: Gray label, hidden progress
            progressAi.visibility = View.INVISIBLE
            tvAiScore.text = "Offline"
            tvAiScore.setTextColor(Color.GRAY)
            tvAiScore.textSize = 11f
        } else {
            // AI ONLINE STATE: Normal color, animated fill
            progressAi.visibility = View.VISIBLE
            animateProgressBar(progressAi, result.aiScore, scoreColor(result.aiScore))
            tvAiScore.text = "${result.aiScore}%"
            tvAiScore.setTextColor(scoreColor(result.aiScore))
            tvAiScore.textSize = 12f
        }

        // 3. Overall Risk Animation
        animateProgressBar(progressOverall, result.riskScore, scoreColor(result.riskScore))
        tvOverallScore.text = "${result.riskScore}%"
        tvOverallScore.setTextColor(scoreColor(result.riskScore))
    }

    private fun animateProgressBar(bar: ProgressBar, target: Int, color: Int) {
        bar.progressTintList = android.content.res.ColorStateList.valueOf(color)
        val animator = ValueAnimator.ofInt(0, target)
        animator.duration = 600
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener { bar.progress = it.animatedValue as Int }
        animator.start()
    }

    private fun createLayoutParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        y = 120
    }

    fun showResult(result: AnalysisResult) {
        if (overlayView == null) {
            showDetectingState()
            handler.postDelayed({ transitionToResult(result) }, 100)
        } else {
            transitionToResult(result)
        }
    }

    private fun expandOverlay(view: View, result: AnalysisResult) {
        isExpanded = true
        dismissRunnable?.let { handler.removeCallbacks(it) }

        val expandedSection = view.findViewById<LinearLayout>(R.id.expanded_section)
        val tvFlags = view.findViewById<TextView>(R.id.tv_flags)
        val tvSenderTrust = view.findViewById<TextView>(R.id.tv_sender_trust)
        val tvAction = view.findViewById<TextView>(R.id.tv_action)

        val visibleFlags = result.flags.filterNot { it.startsWith("__") }
        tvFlags.text = visibleFlags.joinToString("\n") { "• $it" }
            .ifEmpty { "High-fidelity forensic verification completed." }

        tvSenderTrust.text = "Security Origin: ${result.senderTrust}"
        tvAction.text = result.action
        tvAction.setTypeface(null, Typeface.BOLD)

        expandedSection.visibility = View.VISIBLE
        expandedSection.alpha = 0f
        expandedSection.animate().alpha(1f).setDuration(250).start()

        updateLayoutParams(view, WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
    }

    private fun collapseOverlay(view: View) {
        isExpanded = false
        val expandedSection = view.findViewById<LinearLayout>(R.id.expanded_section)
        expandedSection.animate().alpha(0f).setDuration(150).withEndAction {
            expandedSection.visibility = View.GONE
        }.start()

        if (currentResult?.verdict == Verdict.SAFE) {
            scheduleDismiss(SAFE_AUTO_DISMISS_MS)
        }
        updateLayoutParams(view, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    private fun updateLayoutParams(view: View, flags: Int) {
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        params.flags = flags
        windowManager.updateViewLayout(view, params)
    }

    private fun setupDragAndExpand(view: View) {
        var initialX = 0; var initialY = 0; var initialTouchX = 0f; var initialTouchY = 0f
        view.setOnTouchListener { v, event ->
            val params = v.layoutParams as? WindowManager.LayoutParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x; initialY = params.y
                    initialTouchX = event.rawX; initialTouchY = event.rawY; true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY - (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(v, params)
                    true
                }
                else -> false
            }
        }
    }

    private fun scoreColor(score: Int): Int = when {
        score >= 70 -> Color.parseColor("#C62828")
        score >= 35 -> Color.parseColor("#E65100")
        else -> Color.parseColor("#2E7D32")
    }

    private fun verdictTextColor(verdict: Verdict): Int = when (verdict) {
        Verdict.DANGER -> Color.parseColor("#B71C1C")
        Verdict.WARNING -> Color.parseColor("#E65100")
        Verdict.SAFE -> Color.parseColor("#1B5E20")
    }

    private fun overlayTitleFor(verdict: Verdict) = when (verdict) {
        Verdict.DANGER -> "⚠️ HIGH RISK DETECTED"
        Verdict.WARNING -> "🧐 SUSPICIOUS ACTIVITY"
        Verdict.SAFE -> "✅ MESSAGE VERIFIED SAFE"
    }

    private fun backgroundFor(verdict: Verdict) = when (verdict) {
        Verdict.DANGER -> Color.parseColor("#FFEBEE")
        Verdict.WARNING -> Color.parseColor("#FFFDE7")
        Verdict.SAFE -> Color.parseColor("#E8F5E9")
    }

    private fun scheduleDismiss(delayMs: Long) {
        dismissRunnable?.let { handler.removeCallbacks(it) }
        dismissRunnable = Runnable { if (!isExpanded) removeOverlay() }
        handler.postDelayed(dismissRunnable!!, delayMs)
    }

    private fun removeOverlay() {
        overlayView?.let { runCatching { windowManager.removeView(it) } }
        overlayView = null
        dismissRunnable?.let { handler.removeCallbacks(it) }
        dismissRunnable = null
    }

    companion object {
        private const val SAFE_AUTO_DISMISS_MS = 6_000L
    }
}
