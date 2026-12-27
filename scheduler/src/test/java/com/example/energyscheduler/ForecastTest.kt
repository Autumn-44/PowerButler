package com.example.energyscheduler

import com.example.energyscheduler.model.UploadTask
import org.junit.Assert.*
import org.junit.Test

class ForecastTest {
    private val now = Conditions(900_000_000, 73, false, "OFFLINE")
    private val task = UploadTask.withDeadline(1, 120, now.time)
    private val wifi = now.copy(network = "WIFI", metered = false, signal = -60)

    // Use fixed timestamps so the tests don't need an Android device or real delays.
    private fun cycles(vararg gaps: Long): List<Conditions> =
        gaps.flatMapIndexed { index, gap ->
            val from = now.time - (gaps.size - index) * 400_000L
            listOf(now.copy(time = from), wifi.copy(time = from + gap))
        }

    @Test fun evenSampleCountAveragesMiddleTwoGaps() {
        val history = cycles(40_000, 30_001, 20_000, 10_000)
        assertEquals(25_000L, Predictive.plan(task, now, history).startAt - now.time)
        assertEquals(25_000L, forecastSummaries(history.reversed(), now.time).single().predictedWaitMs)
    }

    @Test fun threeTransitionsEnablePlanningButCannotYetValidateIt() {
        val summary = forecastSummaries(cycles(4_000, 6_000, 8_000), now.time).single()
        assertEquals(6_000L, summary.predictedWaitMs)
        assertEquals(0, summary.replayCount)
        assertNull(summary.meanAbsoluteErrorMs)
    }

    @Test fun replayOnlyUsesTransitionsBeforeEachTarget() {
        // Previous medians for the last two observations are 6 s and 7 s.
        val history = cycles(4_000, 6_000, 8_000, 10_000, 2_000)
        val summary = forecastSummaries(history.shuffled(java.util.Random(17)), now.time).single()
        assertEquals(2, summary.replayCount)
        assertEquals(4_500.0, summary.meanAbsoluteErrorMs!!, 0.001)
    }

    @Test fun oldFutureAndRepeatedReadingsDoNotInflateTheCount() {
        val history = cycles(10_000, 8_000)
        val old = history.map { it.copy(time = it.time - FORECAST_WINDOW_MS) }
        val future = history.map { it.copy(time = it.time + 1_000_000) }
        val samples = old + history + history + future
        val summary = forecastSummaries(samples, now.time).single()
        assertEquals(2, summary.observations)
        assertNull(summary.predictedWaitMs)
        assertEquals(Rules.plan(task, now, history).startAt, Predictive.plan(task, now, samples).startAt)
    }

    @Test fun stopsAtTheLastFiveHundredObservations() {
        val history = cycles(10_000, 8_000, 7_000)
        val recent = List(500) { now.copy(time = now.time - 1_000 + it) }
        assertTrue(forecastSummaries(history + recent, now.time).isEmpty())
    }

    @Test fun unrelatedAndUnreliableTransitionsCannotCreateAPrediction() {
        val history = cycles(999, 300_001, 9_000)
        val summary = forecastSummaries(history, now.time).single()
        assertEquals(1, summary.observations)
        val weak = cycles(12_000).map { it.copy(signal = -95) }
        assertTrue(forecastSummaries(weak, now.time).isEmpty())
        assertTrue(forecastSummaries(history.map { it.copy(charging = null) }, now.time).isEmpty())
    }

    @Test fun exactTimeBudgetIsAllowedButOneMillisecondLessFallsBack() {
        val history = cycles(8_000, 8_000, 8_000)
        val exact = UploadTask.withDeadline(1, 14, now.time)
        assertEquals(now.time + 8_000, Predictive.plan(exact, now, history).startAt)
        val tighter = exact.copy(deadlineAtMillis = exact.deadlineAtMillis - 1)
        assertEquals(now.time, Predictive.plan(tighter, now, history).startAt)
    }
}
