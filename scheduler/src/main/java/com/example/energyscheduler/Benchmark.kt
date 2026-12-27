package com.example.energyscheduler

import com.example.energyscheduler.model.UploadTask
import java.io.Writer

internal fun benchmarkTasks(now: Long) = listOf(
    UploadTask.withDeadline(1, 15, now),
    UploadTask.withDeadline(5, 30, now),
    UploadTask.withDeadline(20, 60, now)
)

data class TrialResult(
    val id: String, val strategy: String, val onTime: Int, val late: Int,
    val failed: Int, val unfinished: Int, val elapsedMs: Long?, val energyDropNWh: Long?,
    val chargeCounterDrop: Int? = null, val energyNote: String? = null,
    val meanQueueMs: Double? = null,
    val initialNetwork: String = "UNKNOWN", val initialCharging: Boolean? = null,
    val improvedStarts: Int? = null,
    val initialMetered: Boolean? = null,
    val conditionsChanged: Boolean = false
) {
    val total: Int get() = onTime + late + failed + unfinished
    val onTimePercent: Double? get() =
        if (unfinished == 0 && total > 0) 100.0 * onTime / total else null
}

// Missing samples and increases make a short discharge comparison unreliable.
private fun counterDrop(samples: List<Conditions>, read: (Conditions) -> Long?): Long? {
    val values = samples.map { read(it) ?: return null }
    if (values.zipWithNext().any { (a, b) -> b > a }) return null
    return values.first() - values.last()
}

fun trialResults(events: List<RunEvent>): List<TrialResult> =
    events.asReversed().filter { it.trial.isNotEmpty() }.groupBy { it.trial }.mapNotNull { (id, newestFirst) ->
        val rows = newestFirst.asReversed()
        val queued = rows.filter { it.phase == "QUEUED" }.associateBy { it.taskId }
        val first = queued.values.firstOrNull() ?: return@mapNotNull null
        if (queued.size != benchmarkTasks(first.created).size) return@mapNotNull null
        val terminal = rows.filter { it.taskId in queued &&
            it.phase in listOf("FINISHED", "ENQUEUE_FAILED", "FAILED") }.associateBy { it.taskId }
        val finished = terminal.values.filter { it.phase == "FINISHED" }
        val onTime = finished.count { it.sample.time <= it.deadline }
        val start = first.sample
        val end = terminal.values.maxByOrNull { it.sample.time }?.sample
        val elapsed = end?.let { it.time - first.created }?.takeIf {
            it >= 0 && terminal.size == queued.size && rows.all { row -> row.sample.time >= first.created }
        }
        // Retries count once, using the first start for each original request.
        val starts = rows.filter { it.phase == "STARTED" && it.taskId in queued }
            .groupBy { it.taskId }.mapValues { (_, attempts) -> attempts.minBy { it.attempt }.sample }
        val waits = queued.values.mapNotNull { request ->
            starts[request.taskId]?.let { it.time - request.created }?.takeIf { it >= 0 }
        }
        val meanWait = waits.takeIf { it.size == queued.size }?.average()
        // Favorable conditions at the start do not prove that waiting saved energy.
        val observed = starts.values + start
        val improved = if (meanWait != null && !start.favorable() &&
            observed.none { it.network == "UNKNOWN" || it.charging == null }) {
            starts.values.count { it.favorable() && it.network != "OFFLINE" }
        } else null
        // One device-wide change for the entire trial. Never sum overlapping worker readings.
        val samples = rows.map { it.sample }.sortedBy { it.time }
        val blocked = when {
            terminal.size < queued.size -> "Trial unfinished"
            finished.size < queued.size -> "A task failed"
            elapsed == null || samples.first().time < start.time || samples.last().time != end?.time ->
                "Inconsistent timestamps"
            samples.any { it.charging == true } -> "Charging detected"
            samples.any { it.charging == null } -> "Unknown charging state"
            else -> null
        }
        val drop = if (blocked == null) counterDrop(samples) { it.energyNWh } else null
        val chargeDrop = if (blocked == null) counterDrop(samples) { it.chargeCounter?.toLong() } else null
        val note = blocked ?: when {
            samples.any { it.energyNWh == null } -> "Energy counter unavailable"
            drop == null -> "Energy counter increased"
            drop == 0L -> "No detectable change"
            else -> null
        }
        TrialResult(id, first.strategy, onTime, finished.size - onTime, terminal.size - finished.size,
            queued.size - terminal.size, elapsed, drop, chargeDrop?.toInt(), note, meanWait,
            start.network, start.charging, improved, start.metered,
            samples.any { it.network != start.network || it.charging != start.charging ||
                it.metered != start.metered })
    }

internal fun csv(value: Any?): String {
    val text = value?.toString() ?: return ""
    return if (text.any { it in ",\"\r\n" }) "\"" + text.replace("\"", "\"\"") + "\"" else text
}

fun writeHistoryCsv(events: List<RunEvent>, writer: Writer) {
    val trials = trialResults(events).associateBy { it.id }
    writer.write("time_ms,phase,task_id,strategy,size_mib,created_ms,deadline_ms,planned_ms,reason," +
        "trial_id,attempt,battery_percent,charging,network,metered,signal_raw,uid_tx_bytes,uid_rx_bytes," +
        "device_energy_nwh,deadline_result,trial_on_time,trial_late,trial_failed,trial_unfinished," +
        "trial_elapsed_ms,trial_device_drop_nwh,charge_counter_raw,trial_charge_drop_raw," +
        "trial_energy_note,trial_mean_queue_ms,trial_on_time_percent,trial_improved_starts\r\n")
    // Attach trial totals once, to the last recorded event of each trial.
    val last = events.associateBy { it.trial }
    for (event in events) with(event) {
        val totals = trials[trial]?.takeIf { last[trial] === event }
        val outcome = when {
            phase != "FINISHED" -> null
            sample.time <= deadline -> "ON_TIME"
            else -> "LATE"
        }
        writer.write(listOf(sample.time, phase, taskId, strategy, sizeMiB.takeIf { it > 0 },
            created.takeIf { it > 0 }, deadline.takeIf { it > 0 }, plannedStart.takeIf { it > 0 },
            reason, trial, attempt.takeIf { it > 0 }, sample.batteryPercent, sample.charging,
            sample.network, sample.metered, sample.signal, sample.txBytes, sample.rxBytes,
            sample.energyNWh, outcome, totals?.onTime, totals?.late, totals?.failed,
            totals?.unfinished, totals?.elapsedMs, totals?.energyDropNWh, sample.chargeCounter,
            totals?.chargeCounterDrop, totals?.energyNote, totals?.meanQueueMs, totals?.onTimePercent,
            totals?.improvedStarts)
            .joinToString(",") { csv(it) } + "\r\n")
    }
}
