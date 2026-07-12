package com.messageguard

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup

class HistoryActivity : AppCompatActivity() {

    private val viewModel: HistoryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = "Scan History"

        val rv = findViewById<RecyclerView>(R.id.rv_history)
        val chipGroup = findViewById<ChipGroup>(R.id.chip_group_filter)

        rv.layoutManager = LinearLayoutManager(this)
        val adapter = HistoryAdapter { result ->
            val intent = Intent(this, DetailActivity::class.java)
            intent.putExtra("result_id", result.id)
            startActivity(intent)
        }
        rv.adapter = adapter

        viewModel.scans.observe(this) { adapter.submitList(it) }

        chipGroup.setOnCheckedStateChangeListener { group, checkedIds ->
            when (checkedIds.firstOrNull()) {
                R.id.chip_all -> viewModel.filterBy(null)
                R.id.chip_danger -> viewModel.filterBy(Verdict.DANGER)
                R.id.chip_warning -> viewModel.filterBy(Verdict.WARNING)
                R.id.chip_safe -> viewModel.filterBy(Verdict.SAFE)
                else -> viewModel.filterBy(null)
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }
}
