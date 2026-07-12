package com.messageguard

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.switchMap
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

class HistoryViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = AnalysisRepository(app)
    private val _filter = MutableLiveData<Verdict?>(null)

    val scans: LiveData<List<AnalysisResult>> = _filter.switchMap { verdict ->
        if (verdict == null) repo.getAllLive()
        else repo.getByVerdictLive(verdict)
    }

    fun filterBy(verdict: Verdict?) { _filter.value = verdict }

    fun deleteItem(id: Long) {
        viewModelScope.launch { repo.deleteById(id) }
    }
}
