package com.messageguard

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: android.content.SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "Settings"

        prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)

        val etApiKey = findViewById<TextInputEditText>(R.id.et_api_key)
        val btnTest = findViewById<Button>(R.id.btn_test_key)
        val tvResult = findViewById<TextView>(R.id.tv_test_result)
        val progressTest = findViewById<ProgressBar>(R.id.progress_test)

        val cbGmail = findViewById<CheckBox>(R.id.cb_gmail)
        val cbWhatsapp = findViewById<CheckBox>(R.id.cb_whatsapp)
        val cbTelegram = findViewById<CheckBox>(R.id.cb_telegram)
        val cbSms = findViewById<CheckBox>(R.id.cb_sms)
        val cbInstagram = findViewById<CheckBox>(R.id.cb_instagram)
        val cbLinkedin = findViewById<CheckBox>(R.id.cb_linkedin)
        val btnClearHistory = findViewById<Button>(R.id.btn_clear_history)

        etApiKey.setText(prefs.getString(Constants.KEY_API_KEY, ""))
        tvResult.text = "Models active: URL CNN + BODMAS Neural Search"
        tvResult.setTextColor(Color.DKGRAY)
        cbGmail.isChecked = prefs.getBoolean(Constants.KEY_MONITOR_GMAIL, true)
        cbWhatsapp.isChecked = prefs.getBoolean(Constants.KEY_MONITOR_WHATSAPP, true)
        cbTelegram.isChecked = prefs.getBoolean(Constants.KEY_MONITOR_TELEGRAM, true)
        cbSms.isChecked = prefs.getBoolean(Constants.KEY_MONITOR_SMS, true)
        cbInstagram.isChecked = prefs.getBoolean(Constants.KEY_MONITOR_INSTAGRAM, true)
        cbLinkedin.isChecked = prefs.getBoolean(Constants.KEY_MONITOR_LINKEDIN, true)

        listOf(cbGmail to Constants.KEY_MONITOR_GMAIL,
            cbWhatsapp to Constants.KEY_MONITOR_WHATSAPP,
            cbTelegram to Constants.KEY_MONITOR_TELEGRAM,
            cbSms to Constants.KEY_MONITOR_SMS,
            cbInstagram to Constants.KEY_MONITOR_INSTAGRAM,
            cbLinkedin to Constants.KEY_MONITOR_LINKEDIN
        ).forEach { (cb, key) ->
            cb.setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(key, checked).apply()
            }
        }

        btnTest.setOnClickListener {
            val key = etApiKey.text?.toString()?.trim() ?: ""
            if (key.isEmpty()) {
                tvResult.text = "Please enter an API key"
                tvResult.setTextColor(Color.parseColor("#EA4335"))
                return@setOnClickListener
            }
            testApiKey(key, btnTest, tvResult, progressTest)
        }

        btnClearHistory.setOnClickListener {
            lifecycleScope.launch {
                val db = AnalysisHistoryDatabase.getInstance(this@SettingsActivity)
                db.dao().clearAll()
                tvResult.text = "History cleared"
                tvResult.setTextColor(Color.parseColor("#34a853"))
            }
        }
    }

    private fun testApiKey(
        apiKey: String,
        btnTest: Button,
        tvResult: TextView,
        progress: ProgressBar
    ) {
        btnTest.isEnabled = false
        tvResult.text = "Testing..."
        tvResult.setTextColor(Color.GRAY)
        progress.visibility = android.view.View.VISIBLE

        lifecycleScope.launch {
            try {
                val engine = AIAnalysisEngine(apiKey)
                engine.analyze(
                    appSource = "test",
                    sender = "MessageGuard Test",
                    subject = "API Key Validation",
                    messageBody = "This is a test message to verify the API key."
                )
                tvResult.text = "✓ API key valid — Connected to Claude"
                tvResult.setTextColor(Color.parseColor("#34a853"))
                prefs.edit().putString(Constants.KEY_API_KEY, apiKey).apply()
            } catch (e: InvalidApiKeyException) {
                tvResult.text = "✗ Invalid API key (401 Unauthorized)"
                tvResult.setTextColor(Color.parseColor("#EA4335"))
            } catch (e: Exception) {
                tvResult.text = "✗ Error: ${e.message}"
                tvResult.setTextColor(Color.parseColor("#EA4335"))
            } finally {
                btnTest.isEnabled = true
                progress.visibility = android.view.View.GONE
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }
}
