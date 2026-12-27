package com.example.energyscheduler

import com.example.energyscheduler.model.UploadTask

/** Tags survive app restarts and are visible even while a worker is queued. */
internal object WorkMetadata {
    const val QUEUE_TAG = "energy-demo-upload-v1"
    const val PREFIX = "energy-task-v1:"
    const val SIZE = "sizeMiB"
    const val CREATED = "createdAtMillis"
    const val DEADLINE = "deadlineAtMillis"
    const val PROGRESS = "progressPercent"
    const val STARTED = "startedAtMillis"
    const val FINISHED = "finishedAtMillis"

    fun tag(task: UploadTask): String =
        "$PREFIX${task.sizeMiB}:${task.createdAtMillis}:${task.deadlineAtMillis}"

    fun parse(tags: Set<String>): UploadTask? {
        val tag = tags.singleOrNull { it.startsWith(PREFIX) } ?: return null
        val fields = tag.removePrefix(PREFIX).split(":")
        if (fields.size != 3) return null
        return runCatching {
            UploadTask(fields[0].toInt(), fields[1].toLong(), fields[2].toLong())
        }.getOrNull()
    }
}
