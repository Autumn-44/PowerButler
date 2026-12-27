package com.example.energyscheduler

import java.io.Writer

data class TrialConditions(val network: String, val charging: Boolean, val metered: Boolean)

data class StrategySummary(
    val strategy: String,
    val trials: Int,
    val onTime: Int,
    val late: Int,
    val failed: Int,
    val waits: Int,
    val meanWaitMs: Double?,
    val durations: Int,
    val meanDurationMs: Double?,
    val energyReadings: Int,
    val meanEnergyDropNWh: Double?
) {
    val tasks: Int get() = onTime + late + failed
    val onTimePercent: Double get() = 100.0 * onTime / tasks
}

data class TrialComparison(
    val groups: Map<TrialConditions, List<StrategySummary>>,
    val unfinished: Int,
    val changed: Int,
    val unknown: Int
)

/**
 * A failed request matters for deadline performance. Exclude failed trials from
 * duration comparisons so that a fast failure cannot make a strategy look faster.
 */
fun compareTrials(trials: List<TrialResult>): TrialComparison {
    var unfinished = 0
    var changed = 0
    var unknown = 0
    val eligible = mutableMapOf<TrialConditions, MutableList<TrialResult>>()
    for (trial in trials) {
        when {
            trial.unfinished > 0 || trial.total == 0 -> unfinished++
            trial.conditionsChanged -> changed++
            trial.initialCharging == null || trial.initialMetered == null ||
                trial.initialNetwork in listOf("UNKNOWN", "OFFLINE") -> unknown++
            else -> {
                val key = TrialConditions(trial.initialNetwork, trial.initialCharging, trial.initialMetered)
                eligible.getOrPut(key) { mutableListOf() }.add(trial)
            }
        }
    }
    val order = listOf(Baseline.name, Rules.name, Predictive.name)
    val groups = eligible.mapValues { (conditions, runs) ->
        runs.groupBy { it.strategy }.map { (name, entries) ->
            val successful = entries.filter { it.failed == 0 && it.elapsedMs != null }
            val waits = successful.mapNotNull { it.meanQueueMs }
            val durations = successful.mapNotNull { it.elapsedMs }
            val energy = if (conditions.charging) emptyList() else successful.mapNotNull { it.energyDropNWh }
            StrategySummary(
                name, entries.size, entries.sumOf { it.onTime }, entries.sumOf { it.late },
                entries.sumOf { it.failed },
                waits.size, waits.takeIf { it.isNotEmpty() }?.average(),
                durations.size, durations.takeIf { it.isNotEmpty() }?.average(),
                energy.size, energy.takeIf { it.isNotEmpty() }?.average()
            )
        }.sortedBy { order.indexOf(it.strategy).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }
    }
    return TrialComparison(groups, unfinished, changed, unknown)
}

/** One row for each observed strategy and condition group. No placeholder results. */
fun writeComparisonCsv(comparison: TrialComparison, writer: Writer) {
    writer.write("network,charging,metered,strategy,trials,tasks,on_time,late,failed,on_time_percent," +
        "wait_trials,mean_wait_ms,duration_trials,mean_duration_ms,energy_trials,mean_device_drop_nwh\r\n")
    for ((group, strategies) in comparison.groups) {
        for (s in strategies) {
            writer.write(listOf(group.network, group.charging, group.metered, s.strategy,
                s.trials, s.tasks, s.onTime, s.late, s.failed, s.onTimePercent, s.waits,
                s.meanWaitMs, s.durations, s.meanDurationMs, s.energyReadings, s.meanEnergyDropNWh)
                .joinToString(",") { csv(it) } + "\r\n")
        }
    }
}
