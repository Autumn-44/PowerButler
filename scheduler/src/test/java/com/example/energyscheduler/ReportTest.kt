package com.example.energyscheduler

import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class ReportTest {
    // Counter values are invented test inputs and never stored in the demo.
    private val sample = Conditions(10_000, 50, false, "CELLULAR", true, chargeCounter = 600)
    private val queued = benchmarkTasks(sample.time).mapIndexed { index, task ->
        RunEvent(sample, "QUEUED", "task$index", "Predictive", task.sizeMiB,
            sample.time, task.deadlineAtMillis, trial = "test")
    }
    private val starts = queued.mapIndexed { index, row ->
        row.copy(phase = "STARTED", sample = sample.copy(time = sample.time + (index + 1) * 100))
    }
    private val finished = queued.mapIndexed { index, row ->
        row.copy(phase = "FINISHED", sample = sample.copy(
            time = sample.time + row.sizeMiB * 1000L, chargeCounter = 599 - index))
    }
    private val rows = queued + starts + finished

    @Test fun chargeDifferenceIsNeverReportedAsEnergy() {
        val trial = trialResults(rows).single()
        assertNull(trial.energyDropNWh)
        assertEquals(3, trial.chargeCounterDrop)
        assertEquals("Energy counter unavailable", trial.energyNote)
    }

    @Test fun improvementRequiresGoodConditionsAtFirstStartEvenIfAllUploadsFinishOnTime() {
        val wifi = starts.first().copy(sample = starts.first().sample.copy(
            network = "WIFI", metered = false, signal = -65))
        val plugged = starts.last().copy(sample = starts.last().sample.copy(charging = true))
        val retry = wifi.copy(taskId = starts[1].taskId, attempt = 2)
        val trial = trialResults(queued + listOf(wifi, starts[1], plugged, retry) + finished).single()
        assertEquals(3, trial.onTime)
        assertEquals(2, trial.improvedStarts)
        assertEquals("CELLULAR", trial.initialNetwork)
        assertEquals(0, trialResults(rows).single().improvedStarts)
    }

    @Test fun noImprovementScoreForMissingStartsOrAlreadyFavorableConditions() {
        assertNull(trialResults(queued + finished).single().improvedStarts)
        assertNull(trialResults(rows.map { it.copy(sample = it.sample.copy(charging = true)) })
            .single().improvedStarts)
    }

    @Test fun aRetryDoesNotDoubleCountWaitingTime() {
        val retry = starts.first().copy(attempt = 2, sample = sample.copy(time = 10_900))
        val trial = trialResults(queued + starts + retry + finished).single()
        assertEquals(200.0, trial.meanQueueMs!!, 0.0)
        assertEquals(100.0, trial.onTimePercent!!, 0.0)
    }

    @Test fun unfinishedTrialsDoNotPublishFinalRatesOrPartialWaits() {
        val trial = trialResults(queued + starts.take(2) + finished.take(2)).single()
        assertNull(trial.onTimePercent)
        assertNull(trial.meanQueueMs)
        assertNull(trial.chargeCounterDrop)
        assertEquals("Trial unfinished", trial.energyNote)
    }

    @Test fun chargeAndEnergyAreSuppressedIfChargingWasSeenMidTrial() {
        val charging = starts.first().copy(sample = sample.copy(time = 10_050, charging = true))
        val trial = trialResults((rows + charging).map { it.copy(sample = it.sample.copy(energyNWh = 100)) }).single()
        assertNull(trial.energyDropNWh)
        assertNull(trial.chargeCounterDrop)
        assertEquals("Charging detected", trial.energyNote)
    }

    @Test fun increasingCounterAndZeroChangeHaveDifferentMeanings() {
        val trial = trialResults(rows.map { row ->
            row.copy(sample = row.sample.copy(energyNWh = if (row == starts[1]) 101 else 100, chargeCounter = 600))
        }).single()
        assertNull(trial.energyDropNWh)
        assertEquals(0, trial.chargeCounterDrop)
        assertEquals("Energy counter increased", trial.energyNote)
    }

    @Test fun exportLeavesUnsupportedEnergyBlankAndIncludesOneSetOfTotals() {
        val writer = StringWriter()
        writeHistoryCsv(rows, writer)
        val lines = writer.toString().trim().lines()
        val keys = lines.first().split(',')
        val csv = lines.drop(1).map { keys.zip(it.split(',')).toMap() }
        assertTrue(csv.all { it["trial_device_drop_nwh"] == "" })
        val summary = csv.single { it["trial_charge_drop_raw"] != "" }
        assertEquals("3", summary["trial_charge_drop_raw"])
        assertEquals("200.0", summary["trial_mean_queue_ms"])
        assertEquals("100.0", summary["trial_on_time_percent"])
    }
}
