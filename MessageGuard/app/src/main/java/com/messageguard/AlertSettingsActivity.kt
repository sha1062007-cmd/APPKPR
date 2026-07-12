package com.messageguard

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.messageguard.databinding.AlertSettingsBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AlertSettingsActivity : AppCompatActivity() {

    private lateinit var binding: AlertSettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = AlertSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prefs = getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)
        
        // Load initial state
        binding.switchEnableAlerts.isChecked = prefs.getBoolean(Constants.KEY_EMAIL_ALERTS_ENABLED, false)
        binding.etResendApiKey.setText(prefs.getString(Constants.KEY_RESEND_API_KEY, ""))
        binding.etAlertEmail.setText(prefs.getString(Constants.KEY_ALERT_EMAIL_ADDRESS, ""))
        binding.etAlertFrom.setText(prefs.getString(Constants.KEY_ALERT_FROM_EMAIL, "MessageGuard <alerts@resend.dev>"))
        binding.cbAlertDangerous.isChecked = prefs.getBoolean(Constants.KEY_EMAIL_ALERT_DANGEROUS, true)
        binding.cbAlertSuspicious.isChecked = prefs.getBoolean(Constants.KEY_EMAIL_ALERT_SUSPICIOUS, true)

        binding.btnSave.setOnClickListener {
            prefs.edit().apply {
                putBoolean(Constants.KEY_EMAIL_ALERTS_ENABLED, binding.switchEnableAlerts.isChecked)
                putString(Constants.KEY_RESEND_API_KEY, binding.etResendApiKey.text.toString())
                putString(Constants.KEY_ALERT_EMAIL_ADDRESS, binding.etAlertEmail.text.toString())
                putString(Constants.KEY_ALERT_FROM_EMAIL, binding.etAlertFrom.text.toString())
                putBoolean(Constants.KEY_EMAIL_ALERT_DANGEROUS, binding.cbAlertDangerous.isChecked)
                putBoolean(Constants.KEY_EMAIL_ALERT_SUSPICIOUS, binding.cbAlertSuspicious.isChecked)
                apply()
            }
            Toast.makeText(this, "Resend Settings Saved", Toast.LENGTH_SHORT).show()
            finish()
        }

        binding.btnTestEmail.setOnClickListener {
            val email = binding.etAlertEmail.text.toString()
            val apiKey = binding.etResendApiKey.text.toString()
            
            if (email.isBlank() || apiKey.isBlank()) {
                Toast.makeText(this, "Enter API Key and Recipient Email", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            Toast.makeText(this, "Sending Resend test alert...", Toast.LENGTH_SHORT).show()
            
            val mockResult = AnalysisResult(
                verdict = Verdict.DANGER,
                summary = "Resend API connection test successful. Threat monitoring is live.",
                riskScore = 99,
                flags = listOf("http://resend-test.com", "Entropy: 4.8", "Brand: ResendTest", "TLD: .api"),
                timestamp = System.currentTimeMillis(),
                senderTrust = "API-Test"
            )

            EmailAlertManager(this).sendAlertIfQualified(mockResult)
        }
    }
}
