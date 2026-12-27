package com.example.energyscheduler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.energyscheduler.model.UploadTask
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** A cancellable, deterministic stand-in for a network upload. */
class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val task = runCatching {
            UploadTask(
                inputData.getInt(WorkMetadata.SIZE, -1),
                inputData.getLong(WorkMetadata.CREATED, -1),
                inputData.getLong(WorkMetadata.DEADLINE, -1)
            )
        }.getOrElse { return Result.failure() }

        val history = SchedulerHistory(applicationContext)
        val started = RunEvent(
            history.read(), "STARTED", id.toString(), inputData.getString("strategy") ?: Baseline.name,
            task.sizeMiB, task.createdAtMillis, task.deadlineAtMillis,
            inputData.getLong("planned", task.createdAtMillis), inputData.getString("reason").orEmpty(),
            inputData.getString("trial").orEmpty(), runAttemptCount + 1
        )
        history.dao.insert(listOf(started))
        return try {
            simulate(task, started.sample.time)
            val finish = history.read()
            history.dao.insert(listOf(started.copy(sample = finish, phase = "FINISHED")))
            Result.success(workDataOf(
                WorkMetadata.PROGRESS to 100,
                WorkMetadata.STARTED to started.sample.time,
                WorkMetadata.FINISHED to finish.time
            ))
        } catch (cancelled: CancellationException) {
            // Best effort only. A process kill can leave a start without a stop.
            withContext(NonCancellable) {
                history.dao.insert(listOf(started.copy(sample = history.read(), phase = "INTERRUPTED")))
            }
            throw cancelled
        } catch (error: Exception) {
            history.dao.insert(listOf(started.copy(sample = history.read(), phase = "FAILED")))
            Result.failure()
        }
    }

    private suspend fun simulate(task: UploadTask, start: Long) {
        val totalTicks = UploadSimulation.totalTicks(task.sizeMiB)
        suspend fun report(progress: Int) = setProgress(
            workDataOf(WorkMetadata.PROGRESS to progress, WorkMetadata.STARTED to start)
        )

        report(0)
        var lastProgress = 0
        for (tick in 1..totalTicks) {
            // delay() yields the thread and respects WorkManager cancellation.
            delay(UploadSimulation.TICK_MILLIS)
            val progress = UploadSimulation.progress(tick, totalTicks)
            if (progress - lastProgress >= 5 || tick == totalTicks) {
                report(progress)
                lastProgress = progress
            }
        }

    }
}
