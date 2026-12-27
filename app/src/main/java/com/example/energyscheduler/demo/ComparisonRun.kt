package com.example.energyscheduler.demo

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.energyscheduler.Baseline
import com.example.energyscheduler.Predictive
import com.example.energyscheduler.Rules
import com.example.energyscheduler.WorkManagerScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Keep the sequence across rotation. WorkManager owns the individual uploads. */
class ComparisonRun(application: Application) : AndroidViewModel(application) {
    data class State(val running: Boolean = false, val message: String = "")

    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()
    private var run: Job? = null

    fun start() {
        if (run?.isActive == true) return
        run = viewModelScope.launch {
            try {
                val policies = listOf(Baseline, Rules, Predictive)
                for ((index, policy) in policies.withIndex()) {
                    current.value = State(true, "Trial ${index + 1} of ${policies.size} · ${policy.name}")
                    WorkManagerScheduler(getApplication(), policy).benchmarkAndWait()
                }
                current.value = State(message = "All three finished. Open History & CSV → Compare strategies.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                current.value = State(message = error.localizedMessage ?: "Comparison stopped")
            }
        }
    }

    fun stop() {
        // Do not cancel a WorkManager request that may already be running.
        run?.cancel()
        current.value = State(message = "Sequence stopped. Submitted uploads will still finish.")
    }
}
