package com.messageguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import com.google.android.material.switchmaterial.SwitchMaterial
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : AppCompatActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val switchEnable = findViewById<SwitchMaterial>(R.id.switch_enable)
        val tvTotal = findViewById<TextView>(R.id.tv_total_today)
        val tvDanger = findViewById<TextView>(R.id.tv_dangers)
        val tvSafe = findViewById<TextView>(R.id.tv_safe)
        val rvRecent = findViewById<RecyclerView>(R.id.rv_recent_scans)
        val btnHistory = findViewById<Button>(R.id.btn_view_history)
        val btnSettings = findViewById<Button>(R.id.btn_settings)
        val tvPermissionWarning = findViewById<TextView>(R.id.tv_permission_warning)

        rvRecent.layoutManager = LinearLayoutManager(this)
        val adapter = HistoryAdapter { result ->
            val intent = Intent(this, DetailActivity::class.java)
            intent.putExtra("result_id", result.id)
            startActivity(intent)
        }
        rvRecent.adapter = adapter

        viewModel.recentScans.observe(this) { adapter.submitList(it) }
        viewModel.stats.observe(this) { stats ->
            tvTotal.text = stats.totalToday.toString()
            tvDanger.text = stats.dangersFound.toString()
            tvSafe.text = stats.safeCount.toString()
        }
        viewModel.isEnabled.observe(this) { switchEnable.isChecked = it }

        switchEnable.setOnCheckedChangeListener { _, checked ->
            viewModel.toggleService(checked)
            if (checked) {
                startForegroundService(Intent(this, OverlayService::class.java))
            } else {
                stopService(Intent(this, OverlayService::class.java))
            }
        }

        btnHistory.setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        requestNotificationPermission()
        checkPermissions(tvPermissionWarning)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.loadStats()
    }

    private fun checkPermissions(tvWarning: TextView) {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasAccessibility = isAccessibilityEnabled()
        if (!hasOverlay || !hasAccessibility) {
            tvWarning.visibility = View.VISIBLE
            tvWarning.text = buildString {
                if (!hasOverlay) append("⚠ Overlay permission needed. ")
                if (!hasAccessibility) append("⚠ Accessibility permission needed.")
            }
            tvWarning.setOnClickListener {
                if (!hasOverlay) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")))
                } else {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
        } else {
            tvWarning.visibility = View.GONE
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        return try {
            val enabled = Settings.Secure.getInt(contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED)
            if (enabled == 1) {
                val services = Settings.Secure.getString(contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
                services.contains(packageName)
            } else false
        } catch (e: Exception) { false }
    }
}
