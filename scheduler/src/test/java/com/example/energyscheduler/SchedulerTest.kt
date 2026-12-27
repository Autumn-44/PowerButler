package com.example.energyscheduler

import com.example.energyscheduler.model.DeadlineStatus
import com.example.energyscheduler.model.TaskSnapshot
import com.example.energyscheduler.model.TaskStatus
import com.example.energyscheduler.model.UploadTask
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SchedulerTest {
    private val task = UploadTask.withDeadline(5, 30, nowMillis = 1_000L)

    @Test fun deadlineIsAbsolute() {
        assertEquals(31_000L, task.deadlineAtMillis)
    }

    @Test fun simultaneousUploadsHaveIndependentDeadlines() {
        val short = UploadTask.withDeadline(20, 5, nowMillis = 1_000L)
        val running = TaskSnapshot(UUID.randomUUID(), short, TaskStatus.RUNNING)
        val waiting = TaskSnapshot(UUID.randomUUID(), task, TaskStatus.QUEUED)
        assertEquals(DeadlineStatus.OVERDUE, running.deadlineStatus(6_001L))
        assertEquals(DeadlineStatus.PENDING, waiting.deadlineStatus(6_001L))
    }

    @Test fun missingFinishTimeDoesNotInventAResult() {
        val done = TaskSnapshot(UUID.randomUUID(), task, TaskStatus.SUCCEEDED)
        assertEquals(DeadlineStatus.UNKNOWN, done.deadlineStatus(50_000L))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroSize() { UploadTask.withDeadline(0, 30, 1_000L) }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroDeadline() { UploadTask.withDeadline(1, 0, 1_000L) }

    @Test fun tagsRoundTripAndMalformedTagsAreIgnored() {
        assertEquals(task, WorkMetadata.parse(setOf(WorkMetadata.QUEUE_TAG, WorkMetadata.tag(task))))
        assertNull(WorkMetadata.parse(setOf("energy-task-v1:not:a:number")))
        assertNull(WorkMetadata.parse(setOf(WorkMetadata.QUEUE_TAG)))
    }

    @Test fun queuedDeadlineTransitions() {
        val queued = TaskSnapshot(UUID.randomUUID(), task, TaskStatus.QUEUED)
        assertEquals(DeadlineStatus.PENDING, queued.deadlineStatus(30_999))
        assertEquals(DeadlineStatus.OVERDUE, queued.deadlineStatus(31_000))
    }

    @Test fun completedAtDeadlineIsOnTimeEvenWhenViewedLater() {
        val done = TaskSnapshot(UUID.randomUUID(), task, TaskStatus.SUCCEEDED, 100, 2_000, 31_000)
        assertEquals(DeadlineStatus.ON_TIME, done.deadlineStatus(50_000))
    }

    @Test fun completedAfterDeadlineIsLate() {
        val done = TaskSnapshot(UUID.randomUUID(), task, TaskStatus.SUCCEEDED, 100, 2_000, 31_001)
        assertEquals(DeadlineStatus.LATE, done.deadlineStatus(50_000))
    }

    @Test fun failureIsNotTreatedAsCompletion() {
        val failed = TaskSnapshot(UUID.randomUUID(), task, TaskStatus.FAILED)
        assertEquals(DeadlineStatus.NOT_COMPLETED, failed.deadlineStatus(50_000))
    }

    @Test fun simulationProgressScalesWithSize() {
        val ticks = UploadSimulation.totalTicks(20)
        assertEquals(80, ticks)
        assertEquals(20_000L, ticks * UploadSimulation.TICK_MILLIS)
        assertEquals(0, UploadSimulation.progress(0, ticks))
        assertEquals(50, UploadSimulation.progress(40, ticks))
        assertEquals(100, UploadSimulation.progress(80, ticks))
    }
}
