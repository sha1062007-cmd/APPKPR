package com.messageguard

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = AnalysisRepository(app)
    private val prefs = app.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE)

    val recentScans: LiveData<List<AnalysisResult>> = repo.getRecentFiveLive()

    private val _stats = MutableLiveData<DashboardStats>()
    val stats: LiveData<DashboardStats> = _stats

    private val _isEnabled = MutableLiveData<Boolean>()
    val isEnabled: LiveData<Boolean> = _isEnabled

    init {
        loadStats()
        _isEnabled.value = prefs.getBoolean(Constants.KEY_SERVICE_ENABLED, true)
    }

    fun loadStats() {
        viewModelScope.launch {
            _stats.postValue(repo.getDashboardStats())
        }
    }

    fun toggleService(enabled: Boolean) {
        prefs.edit().putBoolean(Constants.KEY_SERVICE_ENABLED, enabled).apply()
        _isEnabled.value = enabled
    }
}
