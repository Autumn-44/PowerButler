package com.example.energyscheduler

import android.os.BatteryManager
import com.example.energyscheduler.model.UploadTask
import org.junit.Assert.*
import org.junit.Test
import java.io.StringWriter

class StrategyTest {
    private val mobile = Conditions(101_000, 15, false, "CELLULAR", true)
    private val task = UploadTask.withDeadline(5, 30, mobile.time)
    private val history = listOf(10_000L, 40_000L, 70_000L).flatMap { time ->
        listOf(mobile.copy(time = time), mobile.copy(time = time + 8_000, charging = true))
    }

    @Test fun currentBatteryStatusOverridesAnOutdatedChargingFlag() {
        assertEquals(true, chargingState(BatteryManager.BATTERY_STATUS_CHARGING, false))
        assertEquals(true, chargingState(BatteryManager.BATTERY_STATUS_FULL, false))
        assertEquals(false, chargingState(BatteryManager.BATTERY_STATUS_DISCHARGING, true))
        assertEquals(false, chargingState(BatteryManager.BATTERY_STATUS_NOT_CHARGING, true))
    }

    @Test fun missingBatteryStatusUsesAvailableFallbackOnly() {
        assertEquals(true, chargingState(BatteryManager.BATTERY_STATUS_UNKNOWN, true))
        assertEquals(false, chargingState(null, false))
        assertNull(chargingState(null, null))
    }

    @Test fun baselineNeverAddsDelay() {
        assertEquals(mobile.time, Baseline.plan(task, mobile, history).startAt)
    }

    @Test fun nearbyRequestsShareAWindow() {
        assertEquals(105_000L, Rules.plan(task, mobile, emptyList()).startAt)
        assertEquals(105_000L, Rules.plan(task, mobile.copy(time = 104_000), emptyList()).startAt)
    }

    @Test fun chargingAndGoodWifiAvoidDelay() {
        val wifi = mobile.copy(network = "WIFI", batteryPercent = 50, metered = false, signal = -60)
        for (sample in listOf(mobile.copy(charging = true), wifi)) {
            assertEquals(sample.time, Rules.plan(task, sample, history).startAt)
            assertEquals(sample.time, Predictive.plan(task, sample, history).startAt)
        }
        assertTrue(Rules.plan(task, wifi.copy(signal = -90), history).startAt > wifi.time)
        assertTrue(Rules.plan(task, wifi.copy(metered = true), history).startAt > wifi.time)
        assertTrue(Rules.plan(task, wifi.copy(batteryPercent = 10), history).startAt > wifi.time)
    }

    @Test fun urgentAndExpiredWorkRunsImmediately() {
        for (policy in listOf(Rules, Predictive)) {
            val urgent = UploadTask.withDeadline(20, 5, mobile.time)
            assertEquals(mobile.time, policy.plan(urgent, mobile, history).startAt)
            val later = mobile.copy(time = task.deadlineAtMillis + 1)
            assertEquals(later.time, policy.plan(task, later, history).startAt)
        }
    }

    @Test fun predictionUsesRepeatedTransitionsButRejectsSparseOrUnrelatedHistory() {
        assertEquals(109_000L, Predictive.plan(task, mobile, history.reversed()).startAt)
        assertEquals(105_000L, Predictive.plan(task, mobile, history.drop(2)).startAt)
        assertEquals(105_000L, Predictive.plan(task, mobile.copy(network = "OFFLINE"), history).startAt)
    }

    @Test fun forecastThatWouldConsumeTheTimeReserveFallsBack() {
        val tight = UploadTask.withDeadline(5, 15, mobile.time)
        assertEquals(105_000L, Predictive.plan(tight, mobile, history).startAt)
    }

    // Synthetic counter values exist only in tests, never in the app database.
    private val queued = benchmarkTasks(mobile.time).mapIndexed { i, t ->
        RunEvent(mobile.copy(energyNWh = 1000), "QUEUED", "id$i", "Rules", t.sizeMiB,
            t.createdAtMillis, t.deadlineAtMillis, trial = "test")
    }
    private val completed = queued.mapIndexed { i, row ->
        row.copy(phase = "FINISHED", sample = mobile.copy(time = row.deadline + i, energyNWh = 900))
    }

    @Test fun oneEnergyDifferencePerTrialAndInclusiveDeadline() {
        val result = trialResults(queued + completed).single()
        assertEquals(100L, result.energyDropNWh)
        assertEquals(1, result.onTime)
        assertEquals(2, result.late)
        assertEquals(60_002L, result.elapsedMs)
    }

    @Test fun incompleteFailedAndChargingRunsDoNotClaimEnergy() {
        val partial = trialResults(queued + completed.first()).single()
        assertEquals(2, partial.unfinished)
        assertNull(partial.energyDropNWh)
        val failed = trialResults(queued + completed.take(2) + queued.last().copy(phase = "FAILED")).single()
        assertEquals(1, failed.failed)
        assertNull(failed.energyDropNWh)
        val charging = queued.first().copy(phase = "STARTED", sample = mobile.copy(charging = true))
        assertNull(trialResults(queued + charging + completed).single().energyDropNWh)
    }

    @Test fun csvEscapesQuotesAndWritesTotalsOnlyOnce() {
        val buffer = StringWriter()
        writeHistoryCsv(queued + completed + RunEvent(mobile, "SAMPLE", reason = "a,\"b\""), buffer)
        assertTrue(buffer.toString().contains("\"a,\"\"b\"\"\""))
        assertEquals(1, buffer.toString().lines().count { it.contains(",60002,100,") })
        assertEquals(0, trialResults(emptyList()).size)
    }
}
