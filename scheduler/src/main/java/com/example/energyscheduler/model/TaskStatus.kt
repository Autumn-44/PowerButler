package com.example.energyscheduler.model

import java.util.UUID

enum class TaskStatus { QUEUED, RUNNING, BLOCKED, SUCCEEDED, FAILED, CANCELLED }
enum class DeadlineStatus { PENDING, OVERDUE, ON_TIME, LATE, NOT_COMPLETED, UNKNOWN }

data class TaskSnapshot(
    val id: UUID,
    val task: UploadTask,
    val status: TaskStatus,
    val progressPercent: Int = 0,
    val startedAtMillis: Long? = null,
    val finishedAtMillis: Long? = null,
    val strategy: String = "Baseline",
    val isTrial: Boolean = false
) {
    /** Evaluate against the current wall clock, or the actual completion time if finished. */
    fun deadlineStatus(nowMillis: Long): DeadlineStatus = when (status) {
        TaskStatus.SUCCEEDED -> when {
            finishedAtMillis == null -> DeadlineStatus.UNKNOWN
            finishedAtMillis <= task.deadlineAtMillis -> DeadlineStatus.ON_TIME
            else -> DeadlineStatus.LATE
        }
        TaskStatus.FAILED, TaskStatus.CANCELLED -> DeadlineStatus.NOT_COMPLETED
        else -> if (nowMillis >= task.deadlineAtMillis) DeadlineStatus.OVERDUE else DeadlineStatus.PENDING
    }
}
