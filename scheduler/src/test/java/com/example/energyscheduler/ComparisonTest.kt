package com.example.energyscheduler

import java.io.StringWriter
import org.junit.Assert.*
import org.junit.Test

class ComparisonTest {
    private val trial = TrialResult(
        "first", "Baseline", 3, 0, 0, 0, 21_000, 800,
        meanQueueMs = 200.0, initialNetwork = "WIFI", initialCharging = false, initialMetered = false
    )

    @Test fun combinesRepeatedRunsWithoutCombiningStrategies() {
        val other = trial.copy(id = "second", onTime = 1, late = 2, elapsedMs = 39_000,
            meanQueueMs = 600.0, energyDropNWh = null)
        val rules = trial.copy(id = "third", strategy = "Rules")
        val summaries = compareTrials(listOf(rules, other, trial)).groups.values.single()
        assertEquals(listOf("Baseline", "Rules"), summaries.map { it.strategy })
        val baseline = summaries.first()
        assertEquals(2, baseline.trials)
        assertEquals(6, baseline.tasks)
        assertEquals(100.0 * 4 / 6, baseline.onTimePercent, 0.001)
        assertEquals(400.0, baseline.meanWaitMs!!, 0.001)
        assertEquals(30_000.0, baseline.meanDurationMs!!, 0.001)
        assertEquals(1, baseline.energyReadings)
        assertEquals(800.0, baseline.meanEnergyDropNWh!!, 0.001)
    }

    @Test fun separatesNetworkMeteringAndChargingAndSkipsUnreliableTrials() {
        val report = compareTrials(listOf(
            trial,
            trial.copy(initialCharging = true),
            trial.copy(initialMetered = true),
            trial.copy(initialNetwork = "CELLULAR"),
            trial.copy(initialNetwork = "UNKNOWN"),
            trial.copy(initialCharging = null),
            trial.copy(initialMetered = null),
            trial.copy(conditionsChanged = true),
            trial.copy(unfinished = 1, onTime = 2)
        ))
        assertEquals(4, report.groups.size)
        assertEquals(1, report.changed)
        assertEquals(1, report.unfinished)
        assertEquals(3, report.unknown)
        assertNull(report.groups.entries.single { it.key.charging }.value.single().meanEnergyDropNWh)
    }

    @Test fun failuresCountAgainstDeadlinesButCannotShortenTimeAverages() {
        val failed = trial.copy(id = "rejected", failed = 3, onTime = 0, elapsedMs = 1)
        val summary = compareTrials(listOf(trial, failed)).groups.values.single().single()
        assertEquals(3, summary.failed)
        assertEquals(50.0, summary.onTimePercent, 0.0)
        assertEquals(1, summary.durations)
        assertEquals(21_000.0, summary.meanDurationMs!!, 0.0)
        assertEquals(1, summary.waits)
        assertEquals(1, summary.energyReadings)
    }

    @Test fun groupsWithNoCompletedTrialsHaveNoTimingOrEnergyReadings() {
        val summary = compareTrials(listOf(trial.copy(onTime = 0, failed = 3))).groups.values.single().single()
        assertNull(summary.meanWaitMs)
        assertNull(summary.meanDurationMs)
        assertNull(summary.meanEnergyDropNWh)
        assertTrue(compareTrials(emptyList()).groups.isEmpty())
    }

    @Test fun changedConnectionEvenBetweenMatchingEndpointsExcludesTrial() {
        val initial = Conditions(10_000, 75, false, "WIFI", false)
        val queued = benchmarkTasks(initial.time).mapIndexed { i, task ->
            RunEvent(initial, "QUEUED", "job$i", "Baseline", task.sizeMiB,
                initial.time, task.deadlineAtMillis, trial = "switch")
        }
        val start = queued.first().copy(phase = "STARTED",
            sample = initial.copy(time = 10_010, network = "CELLULAR"))
        val finished = queued.map { it.copy(phase = "FINISHED", sample = initial.copy(time = 11_000)) }
        val results = trialResults(queued + start + finished)
        assertTrue(results.single().conditionsChanged)
        assertEquals(1, compareTrials(results).changed)
        assertTrue(compareTrials(results).groups.isEmpty())
    }

    @Test fun csvPreservesZeroWhileLeavingMissingEnergyBlank() {
        val out = StringWriter()
        writeComparisonCsv(compareTrials(listOf(
            trial.copy(energyDropNWh = 0),
            trial.copy(strategy = "Rules", energyDropNWh = null)
        )), out)
        val lines = out.toString().trimEnd().lines()
        assertEquals(3, lines.size)
        assertTrue(lines[1].endsWith(",1,0.0"))
        assertTrue(lines[2].endsWith(",0,"))
        assertTrue(lines.all { it.split(',').size == 16 })
    }
}
