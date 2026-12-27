package com.example.energyscheduler

import com.example.energyscheduler.model.UploadTask
import kotlin.math.abs

data class Plan(val startAt: Long, val reason: String)

/** Each policy chooses the earliest allowed start. Android still controls actual execution. */
interface SchedulingStrategy {
    val name: String
    fun plan(task: UploadTask, now: Conditions, history: List<Conditions>): Plan
}

object Baseline : SchedulingStrategy {
    override val name = "Baseline"
    override fun plan(task: UploadTask, now: Conditions, history: List<Conditions>) =
        Plan(now.time, "Connected network only")
}

private fun latestStart(task: UploadTask): Long {
    // Reserve the simulated duration plus five seconds for dispatch overhead.
    val duration = UploadSimulation.totalTicks(task.sizeMiB) * UploadSimulation.TICK_MILLIS
    return task.deadlineAtMillis - duration - 5_000
}

internal fun Conditions.favorable() = charging == true ||
    (network == "WIFI" && metered == false && (signal == null || signal >= -75) &&
        (batteryPercent == null || batteryPercent >= 20))

object Rules : SchedulingStrategy {
    override val name = "Rules"
    override fun plan(task: UploadTask, now: Conditions, history: List<Conditions>): Plan {
        if (now.favorable()) return Plan(now.time, "Charging or suitable Wi-Fi")
        // Nearby requests share a clock boundary without making one task depend on another.
        val boundary = now.time - now.time % 15_000 + 15_000
        return if (boundary <= latestStart(task)) Plan(boundary, "Shared 15-second window")
        else Plan(now.time, "Too little time to wait")
    }
}

internal const val FORECAST_WINDOW_MS = 7 * 86_400_000L
private const val MIN_OBSERVATIONS = 3

/** Times between observations. The exact moment a network improved is unknown. */
data class ForecastSummary(
    val network: String,
    val observations: Int,
    val predictedWaitMs: Long?,
    val replayCount: Int,
    val meanAbsoluteErrorMs: Double?
)

private fun medianWait(waits: List<Long>): Long? {
    if (waits.size < MIN_OBSERVATIONS) return null
    val sorted = waits.sorted()
    // For an even count, average the middle two values. Gaps are at most five minutes.
    return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
}

private fun observedWaits(history: List<Conditions>, now: Long): Map<String, List<Long>> {
    val samples = history.asSequence()
        .filter { it.time >= now - FORECAST_WINDOW_MS && it.time < now }
        .distinctBy { it.time }
        .sortedBy { it.time }
        .toList().takeLast(500)
    val waits = mutableMapOf<String, MutableList<Long>>()
    for ((before, after) in samples.zipWithNext()) {
        val gap = after.time - before.time
        if (gap !in 1_000L..300_000L || before.charging != false ||
            before.network == "UNKNOWN" || before.favorable() ||
            after.network == "OFFLINE" || after.network == "UNKNOWN" || !after.favorable()) continue
        waits.getOrPut(before.network) { mutableListOf() }.add(gap)
    }
    return waits
}

/** Replay each transition using only earlier examples for that starting network. */
fun forecastSummaries(history: List<Conditions>, now: Long): List<ForecastSummary> =
    observedWaits(history, now).map { (network, waits) ->
        val errors = waits.mapIndexedNotNull { index, observed ->
            medianWait(waits.subList(0, index))?.let { predicted -> abs(predicted - observed) }
        }
        ForecastSummary(network, waits.size, medianWait(waits), errors.size,
            errors.takeIf { it.isNotEmpty() }?.average())
    }

object Predictive : SchedulingStrategy {
    override val name = "Predictive"
    override fun plan(task: UploadTask, now: Conditions, history: List<Conditions>): Plan {
        val fallback = Rules.plan(task, now, history)
        if (now.favorable() || latestStart(task) <= now.time) return fallback
        if (now.charging == null) return fallback.copy(reason = "Unknown power state: " + fallback.reason)
        val waits = observedWaits(history, now.time)[now.network].orEmpty()
        val delay = medianWait(waits)
            ?: return fallback.copy(reason = "History ${waits.size}/$MIN_OBSERVATIONS: " + fallback.reason)
        return if (delay <= latestStart(task) - now.time)
            Plan(now.time + delay, "Predicted wait ${delay / 1000.0}s (${waits.size} observations)")
        else fallback.copy(reason = "Forecast too late: " + fallback.reason)
    }
}
