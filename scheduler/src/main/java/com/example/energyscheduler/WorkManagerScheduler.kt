package com.example.energyscheduler

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.map
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.example.energyscheduler.model.TaskSnapshot
import com.example.energyscheduler.model.TaskStatus
import com.example.energyscheduler.model.UploadTask
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first

class WorkManagerScheduler(
    context: Context,
    private val strategy: SchedulingStrategy = Baseline
) : TaskScheduler {
    private val manager = WorkManager.getInstance(context.applicationContext)
    private val history = SchedulerHistory(context)

    override suspend fun enqueue(task: UploadTask) = submit(listOf(task), "").single()

    private suspend fun submitTrial(): Pair<String, Int> {
        val trial = UUID.randomUUID().toString()
        val ids = submit(benchmarkTasks(System.currentTimeMillis()), trial)
        return trial to ids.size
    }

    override suspend fun benchmark(): String = submitTrial().first

    /** Each strategy starts with fresh deadlines after all previous workers have stopped. */
    suspend fun benchmarkAndWait(): String {
        val (id, expected) = submitTrial()
        // A new observer can briefly see an empty list. Never treat that as completion.
        val results = manager.getWorkInfosByTagFlow("trial:$id").first { infos ->
            infos.size == expected && infos.all { it.state.isFinished }
        }
        check(results.all { it.state == WorkInfo.State.SUCCEEDED }) {
            "${strategy.name} trial stopped with failed or cancelled work. Check trial results."
        }
        return id
    }

    private suspend fun submit(tasks: List<UploadTask>, trial: String): List<UUID> {
        val past = if (strategy === Baseline || strategy === Rules) emptyList()
            else history.observations(System.currentTimeMillis())
        val now = history.read()
        val queued = mutableListOf<RunEvent>()
        val requests = tasks.map { task ->
            val plan = strategy.plan(task, now, past)
            val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInitialDelay((plan.startAt - now.time).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            // A real upload needs a connection. Simulated uploads retain that
            // constraint so that offline / online behaviour can be tested.
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setInputData(
                workDataOf(
                    "strategy" to strategy.name,
                    "trial" to trial,
                    "planned" to plan.startAt,
                    "reason" to plan.reason,
                    WorkMetadata.SIZE to task.sizeMiB,
                    WorkMetadata.CREATED to task.createdAtMillis,
                    WorkMetadata.DEADLINE to task.deadlineAtMillis
                )
            )
            .addTag(WorkMetadata.QUEUE_TAG)
            .addTag("strategy:" + strategy.name)
            .apply {
                if (trial.isNotEmpty()) {
                    addTag("benchmark")
                    addTag("trial:$trial")
                }
            }
            .addTag(WorkMetadata.tag(task))
            .build()

            queued += RunEvent(now, "QUEUED", request.id.toString(), strategy.name,
                task.sizeMiB, task.createdAtMillis, task.deadlineAtMillis, plan.startAt, plan.reason, trial)
            request
        }
        // Finish this short handoff even if the user rotates the screen.
        withContext(NonCancellable) {
            history.dao.insert(queued)
            try {
                manager.enqueue(requests).await()
            } catch (error: Exception) {
                val failed = history.read()
                history.dao.insert(queued.map { it.copy(sample = failed, phase = "ENQUEUE_FAILED") })
                throw error
            }
        }
        return requests.map { it.id }
    }

    override fun observeTasks(): LiveData<List<TaskSnapshot>> =
        manager.getWorkInfosByTagLiveData(WorkMetadata.QUEUE_TAG).map { infos ->
            infos.mapNotNull(::toSnapshot).sortedByDescending { it.task.createdAtMillis }
        }

    private fun toSnapshot(info: WorkInfo): TaskSnapshot? {
        val task = WorkMetadata.parse(info.tags) ?: return null
        val status = when (info.state) {
            WorkInfo.State.ENQUEUED -> TaskStatus.QUEUED
            WorkInfo.State.RUNNING -> TaskStatus.RUNNING
            WorkInfo.State.BLOCKED -> TaskStatus.BLOCKED
            WorkInfo.State.SUCCEEDED -> TaskStatus.SUCCEEDED
            WorkInfo.State.FAILED -> TaskStatus.FAILED
            WorkInfo.State.CANCELLED -> TaskStatus.CANCELLED
        }
        val data = if (info.state.isFinished) info.outputData else info.progress
        return TaskSnapshot(
            id = info.id,
            task = task,
            isTrial = "benchmark" in info.tags,
            strategy = info.tags.firstOrNull { it.startsWith("strategy:") }
                ?.removePrefix("strategy:") ?: Baseline.name,
            status = status,
            progressPercent = if (status == TaskStatus.SUCCEEDED) 100
                else data.getInt(WorkMetadata.PROGRESS, 0).coerceIn(0, 100),
            startedAtMillis = data.getLong(WorkMetadata.STARTED, -1L).takeIf { it > 0 },
            finishedAtMillis = data.getLong(WorkMetadata.FINISHED, -1L).takeIf { it > 0 }
        )
    }
}
